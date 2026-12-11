package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.interaction.CompositeTargetVersionResolver;
import com.sableos.core.interaction.InteractionPolicy;
import com.sableos.core.interaction.RunSuspendException;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.trace.TraceContext;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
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
 * 048：整机「三处一致」验收——假 token 在**审批摘要**、**数据库审计**、**查询响应**三处都不得出现原值。
 *
 * <p>用生产装配的 {@link ToolExecutor}（真审批目标解析器 + 真沙箱 + 真审计落库）跑一条 {@code write_file} 与一条 {@code
 * edit_file}，再从三个维度核对：
 *
 * <ol>
 *   <li><b>挂起时</b>：{@link com.sableos.core.interaction.ResolvedTarget#paramsSummary} 与挂起载荷都不含假
 *       token；
 *   <li><b>落库后</b>：{@code tool_invocations.input_json} 不含正文 / 替换文本 / token，仍含路径与 {@code
 *       paramsHash}；
 *   <li><b>查询时</b>：{@code /api/v1/sessions/{id}/audit} 与 {@code /api/v1/audit/traces/{traceId}}
 *       不含原值， 且工具项带 {@code inputMinimized=true}。
 * </ol>
 *
 * <p>不打 {@code @Tag("integration")}：本类不需要外部 key，随默认构建执行。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditArgumentMinimizationIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempWorkspace();
  private static final Path SANDBOX = tempDir("sableos-048-files-");
  private static final String TOKEN = "tok-048-lead";
  private static final String SECRET = "sk-test-SECRET-123";
  private static final String PROFILE = "mock-agent";

  static {
    writeAgent(WORKSPACE.resolve("agents").resolve(PROFILE).resolve("AGENT.md"));
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "lead-048");
    registry.add("sableos.security.tokens[0].token", () -> TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "USER");
    registry.add("file.allowed-paths[0]", SANDBOX::toString);
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private ToolExecutor toolExecutor;
  @Autowired private ToolInvocationRepository toolInvocations;

  // ---------------------------------------------------------------- US1 + US2 + US3

  @Test
  @DisplayName("write_file：审批摘要 / DB 审计 / 查询响应三处都不含假 token，仍可按 runId 与 toolCallId 查回")
  void writeFileSecretNeverLeaksAnywhere() throws Exception {
    Path target = SANDBOX.resolve("notes-048.txt");
    Files.deleteIfExists(target);
    String arguments =
        MAPPER.writeValueAsString(
            Map.of(
                "path", target.toString(), "content", "line-1\napi_key=" + SECRET + "\nline-3\n"));

    assertThreeWayConsistent(
        "write_file", "call-048-write", arguments, target, "api_key=" + SECRET);
  }

  @Test
  @DisplayName("edit_file：oldString / newString 里的假 token 同样三处都不出现")
  void editFileSecretNeverLeaksAnywhere() throws Exception {
    Path target = SANDBOX.resolve("config-048.properties");
    Files.writeString(target, "token = placeholder\nmode = on\n", StandardCharsets.UTF_8);
    String arguments =
        MAPPER.writeValueAsString(
            Map.of(
                "path",
                target.toString(),
                "oldString",
                "token = placeholder",
                "newString",
                "token = " + SECRET));

    assertThreeWayConsistent("edit_file", "call-048-edit", arguments, target, "token = " + SECRET);
  }

  // ---------------------------------------------------------------- 核心断言

  private void assertThreeWayConsistent(
      String toolName, String toolCallId, String arguments, Path target, String forbidden)
      throws Exception {
    String sessionId = createSession();
    String runId = "run-048-" + toolName;

    // ① 审批一侧：真解析器 + 默认策略 ⇒ write_file / edit_file 都在 approval-required-tools 里
    assertThat(InteractionPolicy.defaults().requiresApproval(toolName))
        .as("%s 应进入审批清单", toolName)
        .isTrue();

    RunSuspendException signal = suspend(toolName, toolCallId, arguments, sessionId, runId);
    assertThat(signal.resolvedTarget()).as("%s 应解析出审批目标", toolName).isNotNull();
    // 审批摘要与挂起载荷（含 diff 预览）都不含原值
    assertThat(signal.resolvedTarget().paramsSummary()).doesNotContain(SECRET);
    assertThat(signal.promptPayloadJson()).doesNotContain(SECRET).doesNotContain(forbidden);
    // 指纹与 022 的同一实现同值
    assertThat(signal.resolvedTarget().paramsHash())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash(toolName, arguments));

    // ② 真实写入路径：生产 ToolExecutor → 生产 JpaToolInvocationAuditor（含最小化）落库
    String traceId;
    try (TraceContext.Scope ignored = TraceContext.openRoot(TraceContext.CHANNEL_WEB)) {
      traceId = TraceContext.traceId();
    }
    try (RunContext.Scope run = RunContext.open(runContext(runId, sessionId));
        TraceContext.Scope trace = TraceContext.openRoot(TraceContext.CHANNEL_WEB)) {
      traceId = TraceContext.traceId();
      toolExecutor.execute(sessionId, new ToolCallRequest(toolCallId, toolName, arguments));
    }

    ToolInvocation auditRow = latestOf(runId, toolCallId);
    String stored = auditRow.getInputJson();
    assertThat(stored).doesNotContain(SECRET).doesNotContain(forbidden);
    JsonNode minimized = MAPPER.readTree(stored);
    assertThat(minimized.path("path").asText()).isEqualTo(target.toString());
    assertThat(minimized.path("minimized").asBoolean()).isTrue();
    assertThat(minimized.path("paramsHash").asText())
        .isEqualTo(CompositeTargetVersionResolver.paramsHash(toolName, arguments));

    // 对账：两条关联维度都查得回同一行
    assertThat(toolInvocations.findByRunIdOrderByIdAsc(runId)).hasSize(1);
    assertThat(toolInvocations.findByRunIdAndToolCallId(runId, toolCallId)).hasSize(1);

    // ③ 查询响应：真实 HTTP 端点，且工具项带「已最小化」标记
    JsonNode sessionAudit = get("/api/v1/sessions/" + sessionId + "/audit", TOKEN);
    assertThat(sessionAudit.toString()).doesNotContain(SECRET);
    JsonNode toolItem =
        findTool(sessionAudit.path("data").path("toolInvocations").path("items"), toolCallId);
    assertThat(toolItem).isNotNull();
    assertThat(toolItem.path("inputMinimized").asBoolean()).isTrue();
    assertThat(toolItem.path("inputSummary").asText()).doesNotContain(SECRET);

    JsonNode traceAudit = get("/api/v1/audit/traces/" + traceId, TOKEN);
    assertThat(traceAudit.toString()).doesNotContain(SECRET);
  }

  private RunSuspendException suspend(
      String toolName, String toolCallId, String arguments, String sessionId, String runId) {
    try (RunContext.Scope ignored = RunContext.open(interactiveContext(runId, sessionId))) {
      toolExecutor.executeInteractive(
          sessionId, new ToolCallRequest(toolCallId, toolName, arguments));
    } catch (RunSuspendException suspended) {
      return suspended;
    }
    throw new AssertionError(toolName + " 应挂起等待审批，但直接执行了");
  }

  private static RunContext interactiveContext(String runId, String sessionId) {
    RunContext context = runContext(runId, sessionId);
    context.interactiveEnabled(true);
    context.interactionPolicy(InteractionPolicy.defaults());
    return context;
  }

  private static RunContext runContext(String runId, String sessionId) {
    return new RunContext(runId, null, sessionId, "web", RunMode.NORMAL, null, null, null);
  }

  private ToolInvocation latestOf(String runId, String toolCallId) {
    List<ToolInvocation> rows = toolInvocations.findByRunIdAndToolCallId(runId, toolCallId);
    assertThat(rows).as("按 runId=%s toolCallId=%s 应查到审计行", runId, toolCallId).isNotEmpty();
    return rows.get(rows.size() - 1);
  }

  private static JsonNode findTool(JsonNode items, String toolCallId) {
    for (JsonNode item : items) {
      if (toolCallId.equals(item.path("toolCallId").asText())) {
        return item;
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- HTTP 辅助

  private String createSession() throws Exception {
    ResponseEntity<String> created =
        rest.exchange(
            "/api/v1/sessions",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("profile", PROFILE, "newConversation", true), headers(TOKEN)),
            String.class);
    assertThat(created.getStatusCode().value()).isEqualTo(200);
    return MAPPER.readTree(created.getBody()).path("data").path("id").asText();
  }

  private JsonNode get(String path, String token) throws Exception {
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers(token)), String.class);
    assertThat(response.getStatusCode().value())
        .as("GET %s 应 200，实际 %s，body=%s", path, response.getStatusCode(), response.getBody())
        .isEqualTo(200);
    return MAPPER.readTree(response.getBody());
  }

  private static HttpHeaders headers(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.setAccept(List.of(MediaType.APPLICATION_JSON));
    headers.setBearerAuth(token);
    return headers;
  }

  // ---------------------------------------------------------------- 夹具

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("sableos-048-ws-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void writeAgent(Path agentFile) {
    try {
      Files.createDirectories(agentFile.getParent());
      Files.writeString(
          agentFile,
          """
          ---
          name: mock-agent
          description: 048
          provider:
            name: mock
            model: mock-model
          tools:
            - save_memory
            - read_file
            - write_file
            - edit_file
          settings:
            max_iterations: 4
          ---
          你是 mock-agent。
          """,
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
