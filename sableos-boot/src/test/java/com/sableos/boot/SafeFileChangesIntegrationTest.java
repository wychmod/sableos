package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.filechange.ContentTransformResult;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.FileCommitRequest;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileRollbackService;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.ProtectedFileCommitter;
import com.sableos.core.filechange.TaskWorkspaceService;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.VersionCheckMode;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.core.tool.SableTool;
import com.sableos.storage.filechange.JpaFileChangeStore;
import com.sableos.storage.filechange.JpaTaskWorkspaceStore;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
 * 025 / TC-025-01~05：整机装配与 HTTP 端到端验收（真 SQLite + 真 Flyway V14 + 真端口 + 真文件系统 + 018 Bearer 身份）。
 *
 * <p>覆盖：025 的两个存储端口都是 JPA 实现、文件工具注册不变、任务工作区三端点、按运行的变更清单 / 预览 / 回退闭环， 以及 401 / 403 / 404 鉴权边界。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SafeFileChangesIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempDir("sableos-025-ws-");
  private static final Path SANDBOX_DIR = tempDir("sableos-025-files-");
  private static final String LEAD_TOKEN = "tok-lead-025";
  private static final String OTHER_TOKEN = "tok-other-025";
  private static final String SESSION_ID = "web:lead-a:mock-agent";
  private static final String RUN_ID = "run-025-e2e";
  private static final String WORKSPACE_ID = "ws-025-e2e";
  private static final String V1 = "line-a\nline-b";
  private static final String V2 = "line-a\nline-b\nline-c";
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "lead-a");
    registry.add("sableos.security.tokens[0].token", () -> LEAD_TOKEN);
    registry.add("sableos.security.tokens[1].id", () -> "other-a");
    registry.add("sableos.security.tokens[1].token", () -> OTHER_TOKEN);
    registry.add("file.allowed-paths[0]", SANDBOX_DIR::toString);
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private FileChangeStore changeStore;
  @Autowired private TaskWorkspaceStore taskWorkspaceStore;
  @Autowired private TaskWorkspaceService taskWorkspaceService;
  @Autowired private FileRollbackService fileRollbackService;
  @Autowired private ProtectedFileCommitter committer;
  @Autowired private RunStore runStore;
  @Autowired private ToolRegistry toolRegistry;

  @Test
  @DisplayName("装配：025 的两个存储端口都是 JPA 实现，文件工具注册与受保护提交链路就绪")
  void wiringUsesPersistentImplementations() {
    assertThat(changeStore).isInstanceOf(JpaFileChangeStore.class);
    assertThat(taskWorkspaceStore).isInstanceOf(JpaTaskWorkspaceStore.class);
    assertThat(taskWorkspaceService).isNotNull();
    assertThat(fileRollbackService).isNotNull();
    assertThat(committer).isNotNull();

    List<String> names = toolRegistry.all().stream().map(SableTool::getName).toList();
    assertThat(names)
        .contains("read_file", "write_file", "edit_file", "multi_edit", "list_dir", "grep", "glob");
  }

  @Test
  @DisplayName("TC-025-04：任务工作区经 HTTP 创建 / 查询 / 清理，缺身份 401")
  void taskWorkspaceLifecycleOverHttp() {
    JsonNode created = postJson("/api/v1/workspaces/tasks/" + WORKSPACE_ID, LEAD_TOKEN, Map.of());
    assertThat(created.path("code").asInt()).isZero();
    assertThat(created.path("data").path("workspaceId").asText()).isEqualTo(WORKSPACE_ID);
    assertThat(created.path("data").path("type").asText()).isEqualTo("DIRECTORY");
    assertThat(created.path("data").path("status").asText()).isEqualTo("ACTIVE");
    assertThat(created.path("data").path("ownerPrincipalId").asText()).isEqualTo("lead-a");
    assertThat(Files.isDirectory(Path.of(created.path("data").path("rootPath").asText()))).isTrue();

    JsonNode fetched = get("/api/v1/workspaces/tasks/" + WORKSPACE_ID, LEAD_TOKEN);
    assertThat(fetched.path("data").path("rootPath").asText())
        .isEqualTo(created.path("data").path("rootPath").asText());

    ResponseEntity<String> cleaned =
        rest.exchange(
            "/api/v1/workspaces/tasks/" + WORKSPACE_ID,
            HttpMethod.DELETE,
            new HttpEntity<>(bearer(LEAD_TOKEN)),
            String.class);
    assertThat(cleaned.getStatusCode().value()).isEqualTo(200);
    assertThat(readJson(cleaned).path("data").path("status").asText()).isEqualTo("CLEANED");

    ResponseEntity<String> anonymous =
        rest.exchange(
            "/api/v1/workspaces/tasks/" + WORKSPACE_ID,
            HttpMethod.GET,
            HttpEntity.EMPTY,
            String.class);
    assertThat(anonymous.getStatusCode().value()).isEqualTo(401);
  }

  @Test
  @DisplayName("TC-025-03：受保护提交落库后经 HTTP 可查、可预览、可回退；越权 403、未知运行 404")
  void fileChangesPreviewAndRollbackOverHttp() throws IOException {
    runStore.insert(run(RUN_ID, "lead-a"));
    Path target = SANDBOX_DIR.resolve("e2e.txt");
    Files.writeString(target, V1);
    FileVersion pre = committer.inspect(target);
    committer.commit(
        new FileCommitRequest(
            RUN_ID,
            SESSION_ID,
            null,
            "call-e2e",
            "write_file",
            FileOperationType.WRITE,
            target,
            VersionCheckMode.REQUIRE_VERSION_MATCH,
            pre,
            null,
            false,
            before -> new ContentTransformResult(V2, "已写入")));
    assertThat(Files.readString(target)).isEqualTo(V2);

    JsonNode list = get("/api/v1/runs/" + RUN_ID + "/file-changes", LEAD_TOKEN);
    assertThat(list.path("code").asInt()).isZero();
    assertThat(list.has("timestamp")).isTrue();
    assertThat(list.has("traceId")).isTrue();
    assertThat(list.path("data").size()).isEqualTo(1);
    assertThat(list.path("data").get(0).path("toolName").asText()).isEqualTo("write_file");
    assertThat(list.path("data").get(0).path("rollbackStatus").asText()).isEqualTo("ACTIVE");

    JsonNode preview = get("/api/v1/runs/" + RUN_ID + "/file-changes/preview", LEAD_TOKEN);
    assertThat(preview.path("data").path("rollbackableCount").asInt()).isEqualTo(1);
    assertThat(
            preview
                .path("data")
                .path("confirmedChanges")
                .get(0)
                .path("rollbackEligible")
                .asBoolean())
        .isTrue();

    JsonNode report =
        postJson("/api/v1/runs/" + RUN_ID + "/file-changes/rollback", LEAD_TOKEN, Map.of());
    assertThat(report.path("data").path("restoredCount").asInt()).isEqualTo(1);
    assertThat(report.path("data").path("results").get(0).path("outcome").asText())
        .isEqualTo("ROLLED_BACK");
    assertThat(Files.readString(target)).isEqualTo(V1);

    JsonNode afterRollback = get("/api/v1/runs/" + RUN_ID + "/file-changes", LEAD_TOKEN);
    assertThat(afterRollback.path("data").get(0).path("rollbackStatus").asText())
        .isEqualTo("ROLLED_BACK");

    ResponseEntity<String> forbidden =
        rest.exchange(
            "/api/v1/runs/" + RUN_ID + "/file-changes",
            HttpMethod.GET,
            new HttpEntity<>(bearer(OTHER_TOKEN)),
            String.class);
    assertThat(forbidden.getStatusCode().value()).isEqualTo(403);

    ResponseEntity<String> missing =
        rest.exchange(
            "/api/v1/runs/run-missing-025/file-changes",
            HttpMethod.GET,
            new HttpEntity<>(bearer(LEAD_TOKEN)),
            String.class);
    assertThat(missing.getStatusCode().value()).isEqualTo(404);
  }

  @Test
  @DisplayName("TC-025-04：生产引用检查——运行仍在推进时清理 409（force 也拒），运行终态后才放行")
  void productionReferenceCheckerBlocksCleanupWhileRunIsActive() {
    String runId = "run-025-ref";
    String workspaceId = "ws-025-ref";
    runStore.insert(run(runId, "lead-a"));
    postJson(
        "/api/v1/workspaces/tasks/" + workspaceId,
        LEAD_TOKEN,
        Map.of("runId", runId, "sessionId", SESSION_ID));

    for (String force : List.of("false", "true")) {
      ResponseEntity<String> blocked =
          rest.exchange(
              "/api/v1/workspaces/tasks/" + workspaceId + "?force=" + force,
              HttpMethod.DELETE,
              new HttpEntity<>(bearer(LEAD_TOKEN)),
              String.class);
      assertThat(blocked.getStatusCode().value()).isEqualTo(409);
      JsonNode body = readJson(blocked);
      assertThat(body.path("code").asInt()).isEqualTo(409);
      assertThat(body.path("data").path("activeReferenceIds").get(0).asText()).isEqualTo(runId);
      assertThat(body.path("data").path("cleaned").asBoolean()).isFalse();
    }

    assertThat(
            runStore.transitionToTerminal(
                runId, RunStatus.COMPLETED, "COMPLETED", null, false, 0L, NOW.plusSeconds(1)))
        .isTrue();

    ResponseEntity<String> cleaned =
        rest.exchange(
            "/api/v1/workspaces/tasks/" + workspaceId,
            HttpMethod.DELETE,
            new HttpEntity<>(bearer(LEAD_TOKEN)),
            String.class);
    assertThat(cleaned.getStatusCode().value()).isEqualTo(200);
    assertThat(readJson(cleaned).path("data").path("status").asText()).isEqualTo("CLEANED");
  }

  // ---------- 辅助 ----------

  private static RunRecord run(String runId, String owner) {
    return new RunRecord(
        runId,
        SESSION_ID,
        null,
        "mock-agent",
        "web",
        RunMode.NORMAL,
        owner,
        "trace-025",
        RunStatus.RUNNING,
        null,
        null,
        false,
        0L,
        NOW,
        NOW,
        NOW.plusSeconds(600),
        null,
        NOW);
  }

  private JsonNode get(String path, String token) {
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response);
  }

  private JsonNode postJson(String path, String token, Map<String, Object> body) {
    HttpHeaders headers = bearer(token);
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> response =
        rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response);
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

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix).toRealPath();
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
