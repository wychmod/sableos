package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.task.TaskMutationResult;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskReconcileView;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.core.trace.TraceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 024 / TC-024-03：{@code team_task_*} 工具与 {@code todo_write} 严格隔离，且缺可信主体直接拒绝（绝不回退匿名）。 */
class TeamTaskToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");

  private final RecordingTeamTaskService service = new RecordingTeamTaskService();
  private final TeamTaskTools tools = new TeamTaskTools(service);

  @AfterEach
  void clearPrincipal() {
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("缺可信主体：四个工具一律拒绝，绝不回退匿名")
  void missingPrincipalIsRejected() {
    assertThatThrownBy(() -> tools.teamTaskList("wo-1"))
        .isInstanceOf(UnauthenticatedException.class);
    assertThatThrownBy(
            () -> tools.teamTaskCreate("wo-1", "WORK_ORDER", "标题", null, null, null, null, null))
        .isInstanceOf(UnauthenticatedException.class);
    assertThatThrownBy(() -> tools.teamTaskClaim("tsk_1", 1L, Boolean.FALSE, null))
        .isInstanceOf(UnauthenticatedException.class);
    assertThatThrownBy(() -> tools.teamTaskUpdate("tsk_1", 1L, "BLOCKED", "原因", null, null, null))
        .isInstanceOf(UnauthenticatedException.class);
    assertThat(service.calls).isEmpty();
  }

  @Test
  @DisplayName("匿名主体同样被拒（isAuthenticated 为 false）")
  void anonymousPrincipalIsRejected() {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(Principal.ANONYMOUS)) {
      assertThatThrownBy(() -> tools.teamTaskList("wo-1"))
          .isInstanceOf(UnauthenticatedException.class);
    }
  }

  @Test
  @DisplayName("列出：只读命令并回传结构化 JSON（范围、条数与任务字段）")
  void listReturnsStructuredJson() throws Exception {
    service.tasks.add(task("tsk_a", "检索资料"));
    service.tasks.add(task("tsk_b", "汇总结果"));

    String json;
    try (PrincipalContext.Scope ignored = PrincipalContext.open(lead())) {
      json = tools.teamTaskList("wo-1");
    }

    JsonNode root = MAPPER.readTree(json);
    assertThat(root.get("scopeId").asText()).isEqualTo("wo-1");
    assertThat(root.get("total").asInt()).isEqualTo(2);
    assertThat(root.get("tasks").get(0).get("taskId").asText()).isEqualTo("tsk_a");
    assertThat(root.get("tasks").get(0).get("status").asText()).isEqualTo("PENDING");
    assertThat(root.get("tasks").get(0).get("version").asLong()).isEqualTo(1L);
  }

  @Test
  @DisplayName("创建：命令原样透传给编排服务（含范围类型、依赖与幂等键），并回传 idempotentReplay")
  void createForwardsCommandAndReportsReplay() throws Exception {
    service.replayNext = true;

    String json;
    try (PrincipalContext.Scope ignored = PrincipalContext.open(lead())) {
      json =
          tools.teamTaskCreate(
              "wo-1", "work_order", "汇总结果", "说明", "member-a", List.of("tsk_a"), "wo-1", "key-9");
    }

    assertThat(service.lastCreate.scopeType()).isEqualTo(TaskScopeType.WORK_ORDER);
    assertThat(service.lastCreate.title()).isEqualTo("汇总结果");
    assertThat(service.lastCreate.dependsOnTaskIds()).containsExactly("tsk_a");
    assertThat(service.lastCreate.idempotencyKey()).isEqualTo("key-9");
    assertThat(MAPPER.readTree(json).get("idempotentReplay").asBoolean()).isTrue();
  }

  @Test
  @DisplayName("领取与更新：非法枚举给出可读原因，合法值透传")
  void claimAndUpdateForwardAndValidateEnums() {
    try (PrincipalContext.Scope ignored = PrincipalContext.open(lead())) {
      tools.teamTaskClaim("tsk_1", 3L, Boolean.TRUE, "key-1");
      assertThat(service.lastClaim.expectedVersion()).isEqualTo(3L);
      assertThat(service.lastClaim.startImmediately()).isTrue();

      tools.teamTaskUpdate("tsk_1", 4L, "blocked", "等数据", null, null, null);
      assertThat(service.lastUpdate.status()).isEqualTo(TeamTaskStatus.BLOCKED);
      assertThat(service.lastUpdate.blockedReason()).isEqualTo("等数据");
      assertThat(service.lastUpdate.expectedVersion()).isEqualTo(4L);

      assertThatThrownBy(
              () -> tools.teamTaskUpdate("tsk_1", 4L, "NOT_A_STATUS", null, null, null, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("status 非法");
      assertThatThrownBy(
              () -> tools.teamTaskCreate("wo-1", "NOT_A_SCOPE", "标题", null, null, null, null, null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("scopeType 非法");
    }
  }

  @Test
  @DisplayName("TC-024-03：todo_write 全量覆盖与清空对共享任务零副作用（反向同理）")
  void sessionTodoAndTeamTasksAreStrictlyIsolated() {
    RecordingSessionTodoStore sessionTodos = new RecordingSessionTodoStore();
    TodoTools todoTools = new TodoTools(sessionTodos);
    Profile profile =
        new Profile(
            "ops", null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), null);
    ProfileContext.set(profile);
    try (PrincipalContext.Scope ignored = PrincipalContext.open(lead());
        TraceContext.Scope trace =
            TraceContext.attachBusiness("sess-a", profile.name(), TraceContext.CHANNEL_CLI)) {
      todoTools.todoWrite(
          List.of(new TodoItem("会话任务一", com.sableos.core.task.SessionTodoItem.PENDING, null)));
      assertThat(sessionTodos.replaceCalls).isEqualTo(1);
      assertThat(service.calls).isEmpty();

      tools.teamTaskUpdate("tsk_1", 1L, "BLOCKED", "等数据", null, null, null);
      assertThat(sessionTodos.replaceCalls).isEqualTo(1);

      todoTools.todoWrite(List.of());
      assertThat(sessionTodos.lastItems).isEmpty();
    } finally {
      ProfileContext.clear();
      TraceContext.clear();
    }
    assertThat(service.tasks).hasSize(1);
    assertThat(service.tasks.get(0).taskId()).isEqualTo("tsk_1");
  }

  // ---------- 夹具 ----------

  private static Principal lead() {
    return new Principal("lead-a", PrincipalType.USER, Set.of(), Set.of());
  }

  private static TeamTask task(String taskId, String title) {
    return new TeamTask(
        taskId,
        "wo-1",
        TaskScopeType.WORK_ORDER,
        "wo-1",
        null,
        null,
        title,
        null,
        TeamTaskStatus.PENDING,
        null,
        "lead-a",
        null,
        1L,
        List.of(),
        NOW,
        NOW,
        null);
  }

  /** 记录命令的桩服务：不落库，只回传固定快照。 */
  private static final class RecordingTeamTaskService implements TeamTaskService {

    private final List<String> calls = new ArrayList<>();
    private final List<TeamTask> tasks = new ArrayList<>();
    private boolean replayNext;
    private CreateTeamTaskCommand lastCreate;
    private ClaimTeamTaskCommand lastClaim;
    private UpdateTeamTaskCommand lastUpdate;

    @Override
    public TaskMutationResult createTask(Principal principal, CreateTeamTaskCommand command) {
      calls.add("create");
      lastCreate = command;
      TeamTask task = task("tsk_new", command.title());
      tasks.add(task);
      return new TaskMutationResult(task, replayNext);
    }

    @Override
    public TeamTask getTask(Principal principal, String taskId) {
      calls.add("get");
      return tasks.stream()
          .filter(item -> item.taskId().equals(taskId))
          .findFirst()
          .orElseThrow(() -> new IllegalStateException("未准备该任务"));
    }

    @Override
    public List<TeamTask> listScopeTasks(Principal principal, String scopeId) {
      calls.add("list");
      return List.copyOf(tasks);
    }

    @Override
    public TaskMutationResult claimTask(Principal principal, ClaimTeamTaskCommand command) {
      calls.add("claim");
      lastClaim = command;
      TeamTask task = task(command.taskId(), "领取");
      tasks.add(task);
      return new TaskMutationResult(task, replayNext);
    }

    @Override
    public TaskMutationResult updateTask(Principal principal, UpdateTeamTaskCommand command) {
      calls.add("update");
      lastUpdate = command;
      TeamTask task = task(command.taskId(), "更新");
      tasks.add(task);
      return new TaskMutationResult(task, replayNext);
    }

    @Override
    public TeamTaskReconcileView reconcileScope(Principal principal, String scopeId) {
      calls.add("reconcile");
      return new TeamTaskReconcileView(
          scopeId, TaskScopeType.WORK_ORDER, null, List.of(), List.of(), NOW);
    }
  }

  /** 记录写入次数的会话清单桩。 */
  private static final class RecordingSessionTodoStore
      implements com.sableos.core.task.SessionTodoStore {

    private final Map<String, List<com.sableos.core.task.SessionTodoItem>> buckets =
        new LinkedHashMap<>();
    private int replaceCalls;
    private List<com.sableos.core.task.SessionTodoItem> lastItems = List.of();

    @Override
    public void replace(String sessionId, List<com.sableos.core.task.SessionTodoItem> todos) {
      replaceCalls++;
      lastItems = List.copyOf(todos);
      buckets.put(sessionId, lastItems);
    }

    @Override
    public List<com.sableos.core.task.SessionTodoItem> get(String sessionId) {
      return buckets.getOrDefault(sessionId, List.of());
    }
  }
}
