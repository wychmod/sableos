package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** 重启后只收敛 ACCEPTED / RUNNING，WAITING_INPUT 保持原状。 */
@Tag("integration")
class RunRestartIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Instant ACCEPTED_AT = Instant.parse("2026-12-03T00:00:00Z");
  private static final String RUNNING_ID = "run_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String WAITING_ID = "run_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

  @Test
  void restartFailsRunningRunsAndLeavesWaitingInput() throws Exception {
    Path workspace = Files.createTempDirectory("sableos-018-restart");
    Files.createDirectories(workspace.resolve("agents"));
    String previousRoot = System.getProperty("workspace.root");
    String previousMode = System.getProperty("sableos.security.mode");
    System.setProperty("workspace.root", workspace.toAbsolutePath().toString());
    System.setProperty("sableos.security.mode", "enforced");
    System.setProperty("sableos.security.tokens[0].id", "user-a");
    System.setProperty("sableos.security.tokens[0].token", "token-a-demo");
    System.setProperty("sableos.security.tokens[0].type", "USER");
    try {
      try (ConfigurableApplicationContext first = start(workspace)) {
        RunStore store = first.getBean(RunStore.class);
        store.insert(record(RUNNING_ID, RunStatus.RUNNING, 2, null, null));
        store.insert(
            record(WAITING_ID, RunStatus.WAITING_INPUT, 1, "req-waiting", waitingSnapshot()));
      }
      try (ConfigurableApplicationContext second = start(workspace)) {
        String port = second.getEnvironment().getProperty("local.server.port");
        JsonNode running = readRun(port, RUNNING_ID);
        JsonNode waiting = readRun(port, WAITING_ID);
        assertThat(running.path("data").path("status").asText()).isEqualTo("FAILED");
        assertThat(running.path("data").path("terminalReason").asText())
            .isEqualTo("RESTART_INTERRUPTED");
        assertThat(running.path("data").path("partialOutputIncomplete").asBoolean()).isTrue();
        assertThat(waiting.path("data").path("status").asText()).isEqualTo("WAITING_INPUT");
        assertThat(waiting.path("data").path("terminal").asBoolean()).isFalse();
      }
    } finally {
      restore("workspace.root", previousRoot);
      restore("sableos.security.mode", previousMode);
      System.clearProperty("sableos.security.tokens[0].id");
      System.clearProperty("sableos.security.tokens[0].token");
      System.clearProperty("sableos.security.tokens[0].type");
    }
  }

  private static void restore(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }

  private static JsonNode readRun(String port, String runId) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/runs/" + runId))
            .header("Authorization", "Bearer token-a-demo")
            .GET()
            .build();
    HttpResponse<String> response =
        HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return MAPPER.readTree(response.body());
  }

  private static ConfigurableApplicationContext start(Path workspace) {
    return new SpringApplicationBuilder(SableOsRuntime.class)
        .properties(
            "workspace.root=" + workspace.toAbsolutePath(),
            "server.port=0",
            "sableos.security.mode=enforced",
            "sableos.security.tokens[0].id=user-a",
            "sableos.security.tokens[0].token=token-a-demo",
            "sableos.security.tokens[0].type=USER",
            "sableos.providers[0].name=mock",
            "sableos.providers[0].type=mock")
        .run();
  }

  private static RunRecord record(
      String runId,
      RunStatus status,
      long lastSeq,
      String waitingRequestId,
      String suspendedStateJson) {
    return new RunRecord(
        runId,
        "web:user-a:mock-agent",
        null,
        "mock-agent",
        "web_stream",
        RunMode.NORMAL,
        "user-a",
        "4bf92f3577b34da6a3ce929d0e0e4736",
        status,
        null,
        null,
        false,
        lastSeq,
        ACCEPTED_AT,
        ACCEPTED_AT,
        ACCEPTED_AT.plusSeconds(60),
        null,
        ACCEPTED_AT,
        waitingRequestId,
        suspendedStateJson);
  }

  /** 合法挂起快照：重启对账只把缺失快照的 WAITING_INPUT 收成 RESUME_STATE_INVALID。 */
  private static String waitingSnapshot() {
    return """
        {"schemaVersion":1,"iterationIndex":1,"maxIterations":8,"pendingUserMessageAppended":true,\
        "pendingToolCalls":[],"currentToolCallIndex":0,"completedToolResults":[],\
        "waitingRequestId":"req-waiting","expectedSessionHistoryVersion":0,\
        "activeBudgetMs":60000,"activeElapsedMs":10000,"suspendedAtEpochMs":0,\
        "toolGrant":{"directTools":[],"delegatableTools":[],"discoverableCatalog":[],"revokedTools":[]}}\
        """;
  }
}
