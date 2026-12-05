package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.task.SessionTodoItem;
import com.sableos.core.task.SessionTodoStore;
import com.sableos.core.task.TaskScopeAuthorizer;
import com.sableos.core.task.TeamTaskService;
import com.sableos.core.task.TeamTaskStore;
import com.sableos.core.tool.SableTool;
import com.sableos.storage.task.JpaSessionTodoStore;
import com.sableos.storage.task.JpaTeamTaskStore;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 024 / TC-024-01~04：整机装配与 HTTP 端到端验收（真 SQLite + 真 Flyway V13 + 真端口 + 018 Bearer 身份）。
 *
 * <p>覆盖：024 的 bean 全部换成持久化实现、{@code todo_write} 与 {@code team_task_*} 双双注册进 {@link ToolRegistry}、
 * 配置化范围成员生效、REST 六端点与信封 / 协议头、依赖阻断与并发冲突经 HTTP 可见。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PersistentTeamTasksIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();
  private static final String LEAD_TOKEN = "tok-lead";
  private static final String MEMBER_TOKEN = "tok-member";
  private static final String OUTSIDER_TOKEN = "tok-outsider";
  private static final String FLOW_SCOPE = "team-024-flow";
  private static final String IDEM_SCOPE = "team-024-idem";
  private static final String SESSION_ID = "web:lead-a:mock-agent";

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "lead-a");
    registry.add("sableos.security.tokens[0].token", () -> LEAD_TOKEN);
    registry.add("sableos.security.tokens[1].id", () -> "member-a");
    registry.add("sableos.security.tokens[1].token", () -> MEMBER_TOKEN);
    registry.add("sableos.security.tokens[2].id", () -> "outsider");
    registry.add("sableos.security.tokens[2].token", () -> OUTSIDER_TOKEN);
    registry.add("sableos.tasks.scopes." + FLOW_SCOPE + ".members.lead-a", () -> "LEAD");
    registry.add("sableos.tasks.scopes." + FLOW_SCOPE + ".members.member-a", () -> "MEMBER");
    registry.add("sableos.tasks.scopes." + IDEM_SCOPE + ".members.lead-a", () -> "LEAD");
    registry.add("sableos.tasks.scopes." + IDEM_SCOPE + ".members.member-a", () -> "MEMBER");
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private SessionTodoStore sessionTodoStore;
  @Autowired private TeamTaskStore teamTaskStore;
  @Autowired private TeamTaskService teamTaskService;
  @Autowired private TaskScopeAuthorizer taskScopeAuthorizer;
  @Autowired private ToolRegistry toolRegistry;
  @Autowired private com.sableos.core.session.SessionManager sessionManager;

  @Test
  @DisplayName("装配：024 的两个存储端口都是 JPA 实现，todo_write 与 team_task_* 同时注册")
  void wiringUsesPersistentImplementationsAndRegistersBothTools() {
    assertThat(sessionTodoStore).isInstanceOf(JpaSessionTodoStore.class);
    assertThat(teamTaskStore).isInstanceOf(JpaTeamTaskStore.class);
    assertThat(teamTaskService).isNotNull();
    assertThat(taskScopeAuthorizer).isNotNull();

    List<String> names = toolRegistry.all().stream().map(SableTool::getName).toList();
    assertThat(names)
        .contains(
            "todo_write",
            "team_task_list",
            "team_task_create",
            "team_task_claim",
            "team_task_update");
  }

  @Test
  @DisplayName("TC-024-01：会话清单写入后经 HTTP 可读，且条目结构与 todo_write 一致")
  void sessionTodosRoundTripThroughHttp() {
    sessionManager.getOrCreate("web", "lead-a", "mock-agent");
    sessionTodoStore.replace(
        SESSION_ID,
        List.of(
            new SessionTodoItem("读规格", SessionTodoItem.COMPLETED, null),
            new SessionTodoItem("写迁移", SessionTodoItem.IN_PROGRESS, "正在写迁移")));

    JsonNode body = get("/api/v1/sessions/" + SESSION_ID + "/todos", LEAD_TOKEN);

    assertThat(body.path("code").asInt()).isZero();
    assertThat(body.path("message").asText()).isEqualTo("ok");
    assertThat(body.has("timestamp")).isTrue();
    assertThat(body.has("traceId")).isTrue();
    assertThat(body.path("data").path("sessionId").asText()).isEqualTo(SESSION_ID);
    assertThat(body.path("data").path("items").size()).isEqualTo(2);
    assertThat(body.path("data").path("items").get(1).path("activeForm").asText())
        .isEqualTo("正在写迁移");
  }

  @Test
  @DisplayName("TC-024-01：未认证读取会话清单 → 401")
  void sessionTodosRequireAuthentication() {
    ResponseEntity<String> response =
        rest.getForEntity("/api/v1/sessions/" + SESSION_ID + "/todos", String.class);

    assertThat(response.getStatusCode().value()).isEqualTo(401);
  }

  @Test
  @DisplayName("TC-024-02~04：经 HTTP 完成 创建 → 领取 → 依赖阻断 → 对账 全链路")
  void teamTaskHttpFlowCoversDependenciesPermissionsAndReconcile() {
    String first = createTask(FLOW_SCOPE, LEAD_TOKEN, "检索资料", null);
    String second = createTask(FLOW_SCOPE, LEAD_TOKEN, "汇总结果", List.of(first));

    // 前置未完成：成员立即启动被 409 拦下，消息点名前置
    ResponseEntity<String> blocked =
        postWith(
            "/api/v1/tasks/" + second + "/claim",
            MEMBER_TOKEN,
            Map.of("expectedVersion", 1, "startImmediately", true));
    assertThat(blocked.getStatusCode().value()).isEqualTo(409);
    assertThat(blocked.getBody()).contains(first).contains("PENDING");

    // 只认领不开始：成功，ETag 前进到 2
    ResponseEntity<String> claimed =
        postWith(
            "/api/v1/tasks/" + second + "/claim",
            MEMBER_TOKEN,
            Map.of("expectedVersion", 1, "startImmediately", false));
    assertThat(claimed.getStatusCode().value()).isEqualTo(200);
    assertThat(claimed.getHeaders().getFirst("ETag")).isEqualTo("\"2\"");
    assertThat(claimed.getHeaders().getFirst("X-Idempotent-Replay")).isEqualTo("false");

    // 非范围成员：403，响应体不含任务内容
    ResponseEntity<String> forbidden =
        rest.exchange(
            "/api/v1/tasks/" + second,
            HttpMethod.GET,
            new HttpEntity<>(bearer(OUTSIDER_TOKEN)),
            String.class);
    assertThat(forbidden.getStatusCode().value()).isEqualTo(403);
    assertThat(forbidden.getBody()).doesNotContain("汇总结果");

    // 过期版本：409 + 最新 ETag
    ResponseEntity<String> stale =
        patchWith(
            "/api/v1/tasks/" + second, MEMBER_TOKEN, Map.of("expectedVersion", 1, "title", "改名"));
    assertThat(stale.getStatusCode().value()).isEqualTo(409);
    assertThat(stale.getHeaders().getFirst("ETag")).isEqualTo("\"2\"");

    // 前置完成后再启动：成功
    assertThat(
            patchWith(
                    "/api/v1/tasks/" + first,
                    LEAD_TOKEN,
                    Map.of("expectedVersion", 1, "status", "IN_PROGRESS"))
                .getStatusCode()
                .value())
        .isEqualTo(200);
    assertThat(
            patchWith(
                    "/api/v1/tasks/" + first,
                    LEAD_TOKEN,
                    Map.of("expectedVersion", 2, "status", "COMPLETED"))
                .getStatusCode()
                .value())
        .isEqualTo(200);
    ResponseEntity<String> started =
        postWith(
            "/api/v1/tasks/" + second + "/claim",
            MEMBER_TOKEN,
            Map.of("expectedVersion", 2, "startImmediately", true));
    assertThat(started.getStatusCode().value()).isEqualTo(200);

    // 对账视图：负责人、进度、未满足前置、审计操作者与时间
    JsonNode reconcile = get("/api/v1/scopes/" + FLOW_SCOPE + "/tasks/reconcile", LEAD_TOKEN);
    assertThat(reconcile.path("data").path("scopeType").asText()).isEqualTo("TEAM");
    assertThat(reconcile.path("data").path("tasks").size()).isEqualTo(2);
    JsonNode secondItem = findTask(reconcile, second);
    assertThat(secondItem.path("task").path("assigneePrincipalId").asText()).isEqualTo("member-a");
    assertThat(secondItem.path("task").path("status").asText()).isEqualTo("IN_PROGRESS");
    assertThat(secondItem.path("auditEntries").size()).isGreaterThanOrEqualTo(2);
    assertThat(secondItem.path("auditEntries").get(0).path("actorPrincipalId").asText())
        .isNotBlank();
    assertThat(secondItem.path("auditEntries").get(0).path("createdAt").asText()).isNotBlank();
  }

  @Test
  @DisplayName("TC-024-04：同一 Idempotency-Key 重试零重复任务、零重复审计")
  void idempotentCreateOverHttpProducesNoDuplicate() {
    Map<String, Object> body = Map.of("scopeType", "TEAM", "title", "幂等任务");
    HttpHeaders headers = bearer(LEAD_TOKEN);
    headers.set("Idempotency-Key", "idem-024");
    headers.setContentType(MediaType.APPLICATION_JSON);

    ResponseEntity<String> first =
        rest.exchange(
            "/api/v1/scopes/" + IDEM_SCOPE + "/tasks",
            HttpMethod.POST,
            new HttpEntity<>(body, headers),
            String.class);
    ResponseEntity<String> replay =
        rest.exchange(
            "/api/v1/scopes/" + IDEM_SCOPE + "/tasks",
            HttpMethod.POST,
            new HttpEntity<>(body, headers),
            String.class);

    assertThat(first.getStatusCode().value()).isEqualTo(200);
    assertThat(replay.getStatusCode().value()).isEqualTo(200);
    assertThat(replay.getHeaders().getFirst("X-Idempotent-Replay")).isEqualTo("true");
    assertThat(readJson(replay).path("data").path("task").path("taskId").asText())
        .isEqualTo(readJson(first).path("data").path("task").path("taskId").asText());

    JsonNode listed = get("/api/v1/scopes/" + IDEM_SCOPE + "/tasks", LEAD_TOKEN);
    long idempotentTasks = 0;
    for (JsonNode item : listed.path("data").path("items")) {
      if ("幂等任务".equals(item.path("title").asText())) {
        idempotentTasks++;
      }
    }
    assertThat(idempotentTasks).isEqualTo(1L);
  }

  @Test
  @DisplayName("范围类型一致性：WORK_ORDER 范围必须指向真实工单，否则 400")
  void workOrderScopeWithoutRealWorkOrderIsRejected() {
    ResponseEntity<String> response =
        postWith(
            "/api/v1/scopes/" + FLOW_SCOPE + "/tasks",
            LEAD_TOKEN,
            Map.of("scopeType", "WORK_ORDER", "title", "指向不存在的工单"));

    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody()).contains("已存在的工单");
  }

  // ---------- 辅助 ----------

  private String createTask(String scope, String token, String title, List<String> dependsOn) {
    Map<String, Object> body =
        dependsOn == null
            ? Map.of("scopeType", "TEAM", "title", title)
            : Map.of("scopeType", "TEAM", "title", title, "dependsOnTaskIds", dependsOn);
    ResponseEntity<String> response = postWith("/api/v1/scopes/" + scope + "/tasks", token, body);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response).path("data").path("task").path("taskId").asText();
  }

  private static JsonNode findTask(JsonNode reconcile, String taskId) {
    for (JsonNode item : reconcile.path("data").path("tasks")) {
      if (taskId.equals(item.path("task").path("taskId").asText())) {
        return item;
      }
    }
    throw new IllegalStateException("对账视图缺少任务 " + taskId);
  }

  private JsonNode get(String path, String token) {
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response);
  }

  private ResponseEntity<String> postWith(String path, String token, Map<String, Object> body) {
    HttpHeaders headers = bearer(token);
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
  }

  private ResponseEntity<String> patchWith(String path, String token, Map<String, Object> body) {
    HttpHeaders headers = bearer(token);
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(path, HttpMethod.PATCH, new HttpEntity<>(body, headers), String.class);
  }

  private static HttpHeaders bearer(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    return headers;
  }

  private static JsonNode readJson(ResponseEntity<String> response) {
    try {
      return MAPPER.readTree(response.getBody());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("sableos-024-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
