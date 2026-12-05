package com.sableos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.task.TaskConflictException;
import com.sableos.core.task.TaskDependencyException;
import com.sableos.core.task.TaskMutationResult;
import com.sableos.core.task.TaskNotFoundException;
import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskAuditEntry;
import com.sableos.core.task.TeamTaskReconcileView;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 024 / TC-024-02~04：共享任务六端点的 HTTP 契约（固定 5 字段信封、401 / 403 / 404 / 409 映射、 ETag / If-Match /
 * Idempotency-Key / X-Idempotent-Replay 协议头）。
 */
class TeamTaskApiControllerTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String SCOPE = "wo-1";

  private TeamTaskService teamTaskService;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    teamTaskService = mock(TeamTaskService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(new TeamTaskApiController(teamTaskService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  @DisplayName("创建：201 语义走 200 + ETag + 固定 5 字段信封，命令按请求体与请求头组装")
  void createTaskReturnsEnvelopeAndEtag() throws Exception {
    when(teamTaskService.createTask(any(), any()))
        .thenReturn(new TaskMutationResult(task("tsk_a", 1L), false));

    mvc.perform(
            post("/api/v1/scopes/{scopeId}/tasks", SCOPE)
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"scopeType":"WORK_ORDER","title":"检索资料","dependsOnTaskIds":["tsk_x"]}
                    """))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"1\""))
        .andExpect(header().string("X-Idempotent-Replay", "false"))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.message").value("ok"))
        .andExpect(jsonPath("$.timestamp").exists())
        .andExpect(jsonPath("$.traceId").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("\"traceId\"")))
        .andExpect(jsonPath("$.data.task.taskId").value("tsk_a"))
        .andExpect(jsonPath("$.data.idempotentReplay").value(false));

    ArgumentCaptor<TeamTaskService.CreateTeamTaskCommand> captor =
        ArgumentCaptor.forClass(TeamTaskService.CreateTeamTaskCommand.class);
    verify(teamTaskService).createTask(any(), captor.capture());
    assertThat(captor.getValue().scopeId()).isEqualTo(SCOPE);
    assertThat(captor.getValue().scopeType()).isEqualTo(TaskScopeType.WORK_ORDER);
    assertThat(captor.getValue().title()).isEqualTo("检索资料");
    assertThat(captor.getValue().dependsOnTaskIds()).containsExactly("tsk_x");
    assertThat(captor.getValue().idempotencyKey()).isEqualTo("key-1");
  }

  @Test
  @DisplayName("幂等重放：X-Idempotent-Replay 为 true，版本号不变")
  void idempotentReplayHeaderIsSet() throws Exception {
    when(teamTaskService.createTask(any(), any()))
        .thenReturn(new TaskMutationResult(task("tsk_a", 1L), true));

    mvc.perform(
            post("/api/v1/scopes/{scopeId}/tasks", SCOPE)
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeType\":\"TEAM\",\"title\":\"检索资料\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Idempotent-Replay", "true"))
        .andExpect(jsonPath("$.data.idempotentReplay").value(true));
  }

  @Test
  @DisplayName("列出：200 + 范围、条数与任务列表")
  void listScopeTasks() throws Exception {
    when(teamTaskService.listScopeTasks(any(), eq(SCOPE)))
        .thenReturn(List.of(task("tsk_a", 1L), task("tsk_b", 3L)));

    mvc.perform(get("/api/v1/scopes/{scopeId}/tasks", SCOPE))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.scopeId").value(SCOPE))
        .andExpect(jsonPath("$.data.total").value(2))
        .andExpect(jsonPath("$.data.items[1].version").value(3));
  }

  @Test
  @DisplayName("单任务详情：200 + ETag")
  void getTaskReturnsEtag() throws Exception {
    when(teamTaskService.getTask(any(), eq("tsk_a"))).thenReturn(task("tsk_a", 4L));

    mvc.perform(get("/api/v1/tasks/tsk_a"))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"4\""))
        .andExpect(jsonPath("$.data.version").value(4));
  }

  @Test
  @DisplayName("更新：If-Match 头解析为期望版本号，带引号与弱标记都接受")
  void updateAcceptsIfMatchHeader() throws Exception {
    when(teamTaskService.updateTask(any(), any()))
        .thenReturn(new TaskMutationResult(task("tsk_a", 5L), false));

    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .header("If-Match", "\"4\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"BLOCKED\",\"blockedReason\":\"等数据\"}"))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"5\""))
        .andExpect(jsonPath("$.data.task.version").value(5));

    ArgumentCaptor<TeamTaskService.UpdateTeamTaskCommand> captor =
        ArgumentCaptor.forClass(TeamTaskService.UpdateTeamTaskCommand.class);
    verify(teamTaskService).updateTask(any(), captor.capture());
    assertThat(captor.getValue().expectedVersion()).isEqualTo(4L);
    assertThat(captor.getValue().status()).isEqualTo(TeamTaskStatus.BLOCKED);
  }

  @Test
  @DisplayName("更新：If-Match 与请求体 expectedVersion 不一致 → 400")
  void mismatchedExpectedVersionReturns400() throws Exception {
    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .header("If-Match", "\"4\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"expectedVersion\":7,\"status\":\"BLOCKED\",\"blockedReason\":\"等数据\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("更新：既无 If-Match 也无 expectedVersion → 400")
  void missingExpectedVersionReturns400() throws Exception {
    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"BLOCKED\",\"blockedReason\":\"等数据\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("领取：请求体 expectedVersion 生效，startImmediately 缺省为 false")
  void claimUsesBodyExpectedVersion() throws Exception {
    when(teamTaskService.claimTask(any(), any()))
        .thenReturn(new TaskMutationResult(task("tsk_a", 3L), false));

    mvc.perform(
            post("/api/v1/tasks/tsk_a/claim")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":2}"))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"3\""));

    ArgumentCaptor<TeamTaskService.ClaimTeamTaskCommand> captor =
        ArgumentCaptor.forClass(TeamTaskService.ClaimTeamTaskCommand.class);
    verify(teamTaskService).claimTask(any(), captor.capture());
    assertThat(captor.getValue().expectedVersion()).isEqualTo(2L);
    assertThat(captor.getValue().startImmediately()).isFalse();
  }

  @Test
  @DisplayName("对账：200 + 逐任务进度、阻塞原因、未满足前置、审计操作者与时间")
  void reconcileScope() throws Exception {
    TeamTask blockedTask = task("tsk_b", 2L);
    TeamTaskReconcileView.UnmetDependency unmet =
        new TeamTaskReconcileView.UnmetDependency("tsk_a", "检索资料", TeamTaskStatus.PENDING, null);
    TeamTaskAuditEntry auditEntry =
        new TeamTaskAuditEntry(
            7L,
            "tsk_b",
            SCOPE,
            "CLAIMED",
            "member-a",
            TeamTaskStatus.PENDING,
            TeamTaskStatus.CLAIMED,
            1L,
            2L,
            Map.of("targetStatus", "CLAIMED"),
            null,
            null,
            "trace-1",
            NOW);
    TeamTaskReconcileView.ReconciledTaskItem item =
        new TeamTaskReconcileView.ReconciledTaskItem(
            blockedTask,
            true,
            List.of(unmet),
            List.of("前置任务尚未完成：tsk_a（PENDING）"),
            new TeamTaskReconcileView.ChildRunSummary(
                "run-child", "SUCCEEDED", "COMPLETED", "sess-child", NOW),
            List.of(auditEntry));
    when(teamTaskService.reconcileScope(any(), eq(SCOPE)))
        .thenReturn(
            new TeamTaskReconcileView(
                SCOPE,
                TaskScopeType.WORK_ORDER,
                new TeamTaskReconcileView.WorkOrderSummary(
                    "wo-1", "RUNNING", "run-parent", "sess-child", "run-child"),
                List.of(item),
                List.of(auditEntry),
                NOW));

    mvc.perform(get("/api/v1/scopes/{scopeId}/tasks/reconcile", SCOPE))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.scopeType").value("WORK_ORDER"))
        .andExpect(jsonPath("$.data.workOrder.workOrderId").value("wo-1"))
        .andExpect(jsonPath("$.data.tasks[0].effectiveBlocked").value(true))
        .andExpect(jsonPath("$.data.tasks[0].unmetDependencies[0].taskId").value("tsk_a"))
        .andExpect(jsonPath("$.data.tasks[0].blockingReasons[0]").exists())
        .andExpect(jsonPath("$.data.tasks[0].childRun.runId").value("run-child"))
        .andExpect(jsonPath("$.data.tasks[0].auditEntries[0].actorPrincipalId").value("member-a"))
        .andExpect(jsonPath("$.data.tasks[0].auditEntries[0].createdAt").value(NOW.toString()))
        .andExpect(jsonPath("$.data.recentAudit[0].action").value("CLAIMED"));
  }

  @Test
  @DisplayName("未认证 / 越权 / 不存在：401 / 403 / 404，错误体不回显任务内容")
  void authAndNotFoundMapping() throws Exception {
    when(teamTaskService.getTask(any(), eq("tsk_x")))
        .thenThrow(new UnauthenticatedException("Authentication required"));
    mvc.perform(get("/api/v1/tasks/tsk_x"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value(401));

    when(teamTaskService.getTask(any(), eq("tsk_y")))
        .thenThrow(new ForbiddenException("Access denied"));
    mvc.perform(get("/api/v1/tasks/tsk_y"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.data").doesNotExist());

    when(teamTaskService.getTask(any(), eq("tsk_z"))).thenThrow(new TaskNotFoundException("tsk_z"));
    mvc.perform(get("/api/v1/tasks/tsk_z"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(
            result ->
                assertThat(result.getResponse().getContentAsString()).doesNotContain("tsk_z"));
  }

  @Test
  @DisplayName("版本冲突：409 + 最新 ETag，调用方可直接重试")
  void versionConflictReturns409WithLatestEtag() throws Exception {
    when(teamTaskService.updateTask(any(), any()))
        .thenThrow(TaskConflictException.versionConflict("tsk_a", 1L, 2L));

    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"改名\"}"))
        .andExpect(status().isConflict())
        .andExpect(header().string("ETag", "\"2\""))
        .andExpect(jsonPath("$.code").value(409))
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("版本冲突")));
  }

  @Test
  @DisplayName("幂等键冲突：409，无 ETag")
  void idempotencyKeyConflictReturns409WithoutEtag() throws Exception {
    when(teamTaskService.createTask(any(), any()))
        .thenThrow(TaskConflictException.idempotencyKeyConflict("tsk_a"));

    mvc.perform(
            post("/api/v1/scopes/{scopeId}/tasks", SCOPE)
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeType\":\"TEAM\",\"title\":\"标题\"}"))
        .andExpect(status().isConflict())
        .andExpect(header().doesNotExist("ETag"))
        .andExpect(jsonPath("$.code").value(409));
  }

  @Test
  @DisplayName("依赖成环 / 未满足前置 / 非法流转：409")
  void dependencyViolationsReturn409() throws Exception {
    when(teamTaskService.updateTask(any(), any()))
        .thenThrow(TaskDependencyException.cycle("tsk_a", "tsk_a -> tsk_b -> tsk_a"));
    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"dependsOnTaskIds\":[\"tsk_b\"]}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("成环")));

    when(teamTaskService.claimTask(any(), any()))
        .thenThrow(
            TaskDependencyException.unmet("tsk_a", List.of("tsk_b（PENDING）"), List.of("tsk_b")));
    mvc.perform(
            post("/api/v1/tasks/tsk_a/claim")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":1,\"startImmediately\":true}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("tsk_b")));
  }

  @Test
  @DisplayName("非法枚举：400")
  void invalidEnumsReturn400() throws Exception {
    mvc.perform(
            post("/api/v1/scopes/{scopeId}/tasks", SCOPE)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeType\":\"NOT_A_SCOPE\",\"title\":\"标题\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    mvc.perform(
            patch("/api/v1/tasks/tsk_a")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"NOT_A_STATUS\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("Idempotency-Key 请求头与请求体不一致 → 400")
  void mismatchedIdempotencyKeyReturns400() throws Exception {
    mvc.perform(
            post("/api/v1/scopes/{scopeId}/tasks", SCOPE)
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scopeType\":\"TEAM\",\"title\":\"标题\",\"idempotencyKey\":\"key-2\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  @Test
  @DisplayName("空请求体也能被服务层拒绝（不 400 空指针）")
  void emptyBodyIsAcceptedAndValidatedByService() throws Exception {
    when(teamTaskService.createTask(any(), any()))
        .thenThrow(new IllegalArgumentException("scopeType 不能为空"));

    mvc.perform(post("/api/v1/scopes/{scopeId}/tasks", SCOPE))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));
  }

  private static TeamTask task(String taskId, long version) {
    return new TeamTask(
        taskId,
        SCOPE,
        TaskScopeType.WORK_ORDER,
        SCOPE,
        "run-child",
        "sess-child",
        "检索资料",
        null,
        TeamTaskStatus.CLAIMED,
        "member-a",
        "lead-a",
        null,
        version,
        List.of(),
        NOW,
        NOW,
        null);
  }

  /** 路径变量 taskId 原样透传给服务层。 */
  @Test
  @DisplayName("路径变量 taskId 原样透传给服务层")
  void pathVariableIsForwarded() throws Exception {
    when(teamTaskService.getTask(any(), anyString())).thenReturn(task("tsk_a", 1L));

    mvc.perform(get("/api/v1/tasks/tsk_a")).andExpect(status().isOk());

    verify(teamTaskService).getTask(any(), eq("tsk_a"));
  }
}
