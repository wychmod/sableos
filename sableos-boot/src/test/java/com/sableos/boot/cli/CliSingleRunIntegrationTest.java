package com.sableos.boot.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 033 TC-033-01 ~ TC-033-03：真实 fat JAR、无 TTY、独立 stdout/stderr 与 SQLite 审计对账。 */
@Tag("integration")
class CliSingleRunIntegrationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration PROCESS_TIMEOUT = Duration.ofSeconds(45);
  private static final String PROVIDER = "stub";
  private static final String MODEL = "stub-model";
  private static final String SECRET = "sk-supersecret-1234567890";

  @TempDir Path temp;

  @Test
  @DisplayName("TC-033-01：JSON 成功、独立会话、审计按 runId 对账")
  void tc03301SuccessJsonAndAudit() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.SUCCESS_TOOL_THEN_TEXT)) {
      Result result =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "执行单次巡检", "--output", "json"));

      assertThat(result.exitCode).isZero();
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("COMPLETED");
      assertThat(output.get("exitCode").asInt()).isZero();
      assertThat(output.get("reply").asText()).isEqualTo("第一段第二段");
      assertThat(output.get("error").isNull()).isTrue();
      assertThat(output.get("partialOutputIncomplete").asBoolean()).isFalse();
      assertThat(output.get("runId").asText()).startsWith("run_");
      assertThat(output.get("sessionId").asText()).startsWith("cli-run:ci-runner:agent:");
      assertThat(output.get("traceId").asText()).hasSize(32);
      assertThat(output.get("usage").get("llmCallCount").asInt()).isEqualTo(2);
      assertThat(result.stderr).contains("运行终态");

      String runId = output.get("runId").asText();
      String sessionId = output.get("sessionId").asText();
      String traceId = output.get("traceId").asText();
      assertThat(count(workspace, "SELECT COUNT(*) FROM runs WHERE run_id = ?", runId))
          .isEqualTo(1);
      assertThat(
              string(
                  workspace,
                  "SELECT status || '|' || entry_point || '|' || trace_id FROM runs WHERE run_id = ?",
                  runId))
          .isEqualTo("COMPLETED|cli_run|" + traceId);
      assertThat(
              string(
                  workspace,
                  "SELECT channel || '|' || profile_name FROM sessions WHERE session_id = ?",
                  sessionId))
          .isEqualTo("cli-run|agent");
      assertThat(count(workspace, "SELECT COUNT(*) FROM llm_calls WHERE run_id = ?", runId))
          .isEqualTo(2);
      assertThat(
              count(
                  workspace,
                  "SELECT COUNT(*) FROM llm_calls WHERE run_id = ? AND trace_id = ?",
                  runId,
                  traceId))
          .isEqualTo(2);
      assertThat(count(workspace, "SELECT COUNT(*) FROM tool_invocations WHERE run_id = ?", runId))
          .isEqualTo(1);
      assertThat(
              string(
                  workspace,
                  "SELECT tool_name || '|' || trace_id FROM tool_invocations WHERE run_id = ?",
                  runId))
          .isEqualTo("save_memory|" + traceId);
    }
  }

  @Test
  @DisplayName("TC-033-02：JSONL 统一事件、连续 seq、唯一终态与三态用量")
  void tc03302JsonlAndThreeStateUsage() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.SUCCESS_TOOL_THEN_TEXT)) {
      Result jsonl =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "流式事件与缺失用量验证", "--output", "jsonl"));
      assertThat(jsonl.exitCode).isZero();
      List<JsonNode> events = jsonLines(jsonl.stdout);
      assertThat(events.size()).isGreaterThanOrEqualTo(6);
      JsonNode first = events.get(0);
      JsonNode last = events.get(events.size() - 1);
      String runId = first.get("runId").asText();
      String sessionId = first.get("sessionId").asText();
      String traceId = first.get("traceId").asText();
      assertThat(first.get("type").asText()).isEqualTo("RUN_ACCEPTED");
      assertThat(first.get("seq").asLong()).isEqualTo(1);
      long expectedSeq = 1;
      int terminalCount = 0;
      for (JsonNode event : events) {
        assertThat(event.get("runId").asText()).isEqualTo(runId);
        assertThat(event.get("sessionId").asText()).isEqualTo(sessionId);
        assertThat(event.get("traceId").asText()).isEqualTo(traceId);
        assertThat(event.get("seq").asLong()).isEqualTo(expectedSeq++);
        if ("RUN_TERMINAL".equals(event.get("type").asText())) {
          terminalCount++;
        }
      }
      assertThat(terminalCount).isEqualTo(1);
      assertThat(last.get("type").asText()).isEqualTo("RUN_TERMINAL");
      assertThat(events).anyMatch(event -> "TOOL_STARTED".equals(event.get("type").asText()));
      assertThat(events).anyMatch(event -> "TOOL_FINISHED".equals(event.get("type").asText()));
      assertThat(events.stream().filter(event -> "TEXT_DELTA".equals(event.get("type").asText())))
          .hasSize(2);
      assertUsage(last.get("payload").get("usage"));
      assertThat(last.get("payload").get("exitCode").asInt()).isZero();
      assertThat(last.get("payload").get("reply").asText()).isEqualTo("第一段第二段");

      Result json =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "流式事件与缺失用量验证", "--output", "json"));
      assertThat(json.exitCode).isZero();
      JsonNode output = json(json.stdout);
      assertUsage(output.get("usage"));
      assertThat(output.get("usage").get("promptTokens").asInt()).isEqualTo(90);
      assertThat(output.get("usage").get("totalTokens").asInt()).isEqualTo(90);
    }
  }

  @Test
  @DisplayName("TC-033-03 3B：阶段 A/B 拒绝不产生任何会话、运行或审计")
  void tc03303StageAAndStageBRejectionsLeaveZeroRows() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");

    Result empty =
        run(
            workspace,
            null,
            List.of("run", "--agent", "agent", "--message", "   ", "--output", "json"));
    assertThat(empty.exitCode).isEqualTo(2);
    JsonNode emptyJson = json(empty.stdout);
    assertThat(emptyJson.get("status").asText()).isEqualTo("REJECTED");
    assertThat(emptyJson.get("runId").isNull()).isTrue();
    assertThat(emptyJson.get("error").get("code").asText()).isEqualTo("EMPTY_INPUT");
    assertThat(Files.exists(workspace.resolve("sableos.db"))).isFalse();

    Result mutex =
        run(
            workspace,
            null,
            List.of("run", "--agent", "agent", "--message", "hi", "--stdin", "--output", "json"));
    assertThat(mutex.exitCode).isEqualTo(2);
    assertThat(json(mutex.stdout).get("error").get("code").asText()).isEqualTo("INVALID_ARGUMENT");

    Result unknown =
        run(
            workspace,
            null,
            List.of("run", "--agent", "ghost", "--message", "hi", "--output", "json"));
    assertThat(unknown.exitCode).isEqualTo(2);
    assertThat(json(unknown.stdout).get("error").get("code").asText()).isEqualTo("AGENT_NOT_FOUND");
    assertThat(count(workspace, "SELECT COUNT(*) FROM sessions")).isZero();
    assertThat(count(workspace, "SELECT COUNT(*) FROM runs")).isZero();
    assertThat(count(workspace, "SELECT COUNT(*) FROM llm_calls")).isZero();
    assertThat(count(workspace, "SELECT COUNT(*) FROM tool_invocations")).isZero();

    try (StubOpenAi stub = StubOpenAi.start(StubMode.SUCCESS_TOOL_THEN_TEXT)) {
      Result missingSession =
          run(
              workspace,
              stub,
              List.of(
                  "run",
                  "--agent",
                  "agent",
                  "--message",
                  "hi",
                  "--session",
                  "no-such-session",
                  "--output",
                  "json"));
      assertThat(missingSession.exitCode).isEqualTo(2);
      assertThat(json(missingSession.stdout).get("error").get("code").asText())
          .isEqualTo("SESSION_NOT_FOUND");
      assertThat(count(workspace, "SELECT COUNT(*) FROM runs")).isZero();
    }
  }

  @Test
  @DisplayName("TC-033-03 3C：Provider 401 → FAILED / PROVIDER_FAILURE / 脱敏")
  void tc03303ProviderFailureIsFailedAndSanitized() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.AUTH_FAILURE)) {
      Result result =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "hi", "--output", "json"));

      assertThat(result.exitCode).isEqualTo(1);
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("FAILED");
      assertThat(output.get("error").get("code").asText()).isEqualTo("PROVIDER_FAILURE");
      assertThat(output.get("error").get("message").asText()).doesNotContain(SECRET);
      String runId = output.get("runId").asText();
      assertThat(string(workspace, "SELECT status FROM runs WHERE run_id = ?", runId))
          .isEqualTo("FAILED");
      assertThat(
              count(
                  workspace,
                  "SELECT COUNT(*) FROM llm_calls WHERE run_id = ? AND success = 0",
                  runId))
          .isEqualTo(1);
    }
  }

  @Test
  @DisplayName("TC-033-03 3D①：ask_user → UNATTENDED_INTERACTION_UNSUPPORTED 且不等待")
  void tc03303AskUserFailsFast() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "ask_user");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.ASK_USER)) {
      Result result =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "问我", "--output", "json"));

      assertThat(result.exitCode).isEqualTo(1);
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("FAILED");
      assertThat(output.get("error").get("code").asText())
          .isEqualTo("UNATTENDED_INTERACTION_UNSUPPORTED");
      String runId = output.get("runId").asText();
      assertThat(string(workspace, "SELECT status FROM runs WHERE run_id = ?", runId))
          .isEqualTo("FAILED");
      assertThat(
              count(
                  workspace,
                  "SELECT COUNT(*) FROM tool_invocations WHERE run_id = ? AND success = 0",
                  runId))
          .isEqualTo(1);
      assertThat(count(workspace, "SELECT COUNT(*) FROM runs WHERE status = 'WAITING_INPUT'"))
          .isZero();
    }
  }

  @Test
  @DisplayName("TC-033-03 3D②：审批工具 → UNATTENDED_INTERACTION_UNSUPPORTED 且不等待")
  void tc03303ApprovalFailsFast() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "notify");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.APPROVAL)) {
      Result result =
          run(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "通知", "--output", "json"));

      assertThat(result.exitCode).isEqualTo(1);
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("FAILED");
      assertThat(output.get("error").get("code").asText())
          .isEqualTo("UNATTENDED_INTERACTION_UNSUPPORTED");
      String runId = output.get("runId").asText();
      assertThat(
              count(
                  workspace,
                  "SELECT COUNT(*) FROM tool_invocations WHERE run_id = ? AND success = 0",
                  runId))
          .isEqualTo(1);
      assertThat(count(workspace, "SELECT COUNT(*) FROM runs WHERE status = 'WAITING_INPUT'"))
          .isZero();
    }
  }

  @Test
  @DisplayName("TC-033-03 3E：超时 → TIMED_OUT / 124，超时后不启动新工具")
  void tc03303TimeoutReturns124AndStopsNewTools() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.SLOW_SECOND)) {
      Running running =
          start(
              workspace,
              stub,
              List.of(
                  "run",
                  "--agent",
                  "agent",
                  "--message",
                  "慢",
                  "--timeout",
                  "2",
                  "--output",
                  "json"));
      assertThat(stub.secondRequestStarted.await(15, TimeUnit.SECONDS)).isTrue();
      Result result = await(running);

      assertThat(result.exitCode)
          .as("stdout=%s stderr=%s", result.stdout, result.stderr)
          .isEqualTo(124);
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("TIMED_OUT");
      assertThat(output.get("error").get("code").asText()).isEqualTo("RUN_TIMED_OUT");
      String runId = output.get("runId").asText();
      assertThat(string(workspace, "SELECT status FROM runs WHERE run_id = ?", runId))
          .isEqualTo("TIMED_OUT");
      assertThat(count(workspace, "SELECT COUNT(*) FROM tool_invocations WHERE run_id = ?", runId))
          .isEqualTo(1);
    }
  }

  @Test
  @DisplayName("TC-033-03 3F：SIGTERM → CANCELLED / 130，取消后不启动新工具")
  void tc03303SigtermReturns130AndStopsNewTools() throws Exception {
    Path workspace = workspace();
    writeAgent(workspace, "agent", "save_memory");
    try (StubOpenAi stub = StubOpenAi.start(StubMode.SLOW_SECOND)) {
      Running running =
          start(
              workspace,
              stub,
              List.of("run", "--agent", "agent", "--message", "取消", "--output", "json"));
      assertThat(stub.secondRequestStarted.await(15, TimeUnit.SECONDS)).isTrue();
      running.process.destroy();
      Result result = await(running);

      assertThat(result.exitCode).isEqualTo(130);
      JsonNode output = json(result.stdout);
      assertThat(output.get("status").asText()).isEqualTo("CANCELLED");
      assertThat(output.get("error").get("code").asText()).isEqualTo("RUN_CANCELLED");
      String runId = output.get("runId").asText();
      assertThat(string(workspace, "SELECT status FROM runs WHERE run_id = ?", runId))
          .as("stdout=%s stderr=%s", result.stdout, result.stderr)
          .isEqualTo("CANCELLED");
      assertThat(count(workspace, "SELECT COUNT(*) FROM tool_invocations WHERE run_id = ?", runId))
          .isEqualTo(1);
    }
  }

  private void assertUsage(JsonNode usage) {
    assertThat(usage.get("promptTokens").asInt()).isEqualTo(90);
    assertThat(usage.get("completionTokens").isNull()).isTrue();
    assertThat(usage.get("totalTokens").asInt()).isEqualTo(90);
    assertThat(usage.get("cacheReadTokens").asInt()).isZero();
    assertThat(usage.get("cacheWriteTokens").isNull()).isTrue();
    assertThat(usage.get("llmCallCount").asInt()).isEqualTo(2);
    String missing = usage.get("missingFields").toString();
    assertThat(missing).contains("completionTokens");
    assertThat(missing).contains("cacheWriteTokens");
    assertThat(missing).doesNotContain("cacheReadTokens");
  }

  private Path workspace() throws IOException {
    Path workspace = temp.resolve("ws-" + System.nanoTime());
    Files.createDirectories(workspace.resolve("agents"));
    return workspace;
  }

  private static void writeAgent(Path workspace, String name, String tool) throws IOException {
    Path agent = workspace.resolve("agents").resolve(name).resolve("AGENT.md");
    Files.createDirectories(agent.getParent());
    String markdown =
        "---\n"
            + "name: "
            + name
            + "\n"
            + "description: 033 integration agent\n"
            + "provider:\n"
            + "  name: "
            + PROVIDER
            + "\n"
            + "  model: "
            + MODEL
            + "\n"
            + "tools:\n"
            + "  - "
            + tool
            + "\n"
            + "settings:\n"
            + "  max_iterations: 5\n"
            + "  max_history_turns: 20\n"
            + "---\n\n"
            + "你是 "
            + name
            + "。\n";
    Files.writeString(agent, markdown, StandardCharsets.UTF_8);
  }

  private Running start(Path workspace, StubOpenAi stub, List<String> args) throws IOException {
    List<String> command = new ArrayList<>();
    command.add(javaExecutable());
    command.add("-Duser.name=ci-runner");
    command.add("-Dsableos.root=" + workspace);
    if (stub != null) {
      command.add("-Dsableos.providers[0].name=" + PROVIDER);
      command.add("-Dsableos.providers[0].type=openai");
      command.add("-Dsableos.providers[0].api-key=" + SECRET);
      command.add("-Dsableos.providers[0].base-url=" + stub.baseUrl());
      command.add("-Dsableos.providers[0].models." + MODEL + ".supports-streaming-text=true");
      command.add("-Dsableos.providers[0].models." + MODEL + ".supports-native-tool-calling=true");
      command.add("-Dsableos.providers[0].models." + MODEL + ".supports-cache-usage=true");
      command.add("-Dsableos.providers[0].models." + MODEL + ".context-window-tokens=8192");
      command.add("-Dsableos.providers[0].models." + MODEL + ".max-output-tokens=2048");
    }
    command.add("-jar");
    command.add(fatJar().toString());
    command.addAll(args);

    Path stdout = workspace.resolve("stdout-" + System.nanoTime() + ".log");
    Path stderr = workspace.resolve("stderr-" + System.nanoTime() + ".log");
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.directory(workspace.toFile());
    builder.redirectOutput(stdout.toFile());
    builder.redirectError(stderr.toFile());
    Process process = builder.start();
    process.getOutputStream().close();
    return new Running(process, stdout, stderr);
  }

  private Result run(Path workspace, StubOpenAi stub, List<String> args) throws Exception {
    return await(start(workspace, stub, args));
  }

  private Result await(Running running) throws Exception {
    boolean finished = running.process.waitFor(PROCESS_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    if (!finished) {
      running.process.destroyForcibly();
      running.process.waitFor(5, TimeUnit.SECONDS);
    }
    String stdout = Files.readString(running.stdout, StandardCharsets.UTF_8);
    String stderr = Files.readString(running.stderr, StandardCharsets.UTF_8);
    assertThat(finished).as("subprocess should finish; stderr=%s", stderr).isTrue();
    return new Result(running.process.exitValue(), stdout, stderr);
  }

  private static JsonNode json(String stdout) throws IOException {
    return MAPPER.readTree(stdout);
  }

  private static List<JsonNode> jsonLines(String stdout) throws IOException {
    List<JsonNode> events = new ArrayList<>();
    for (String line : stdout.split("\n")) {
      if (!line.isBlank()) {
        events.add(MAPPER.readTree(line));
      }
    }
    return events;
  }

  private static String javaExecutable() {
    return Path.of(System.getProperty("java.home"), "bin", "java").toString();
  }

  private static Path fatJar() {
    Path candidate = Path.of("target");
    if (!Files.isDirectory(candidate)) {
      candidate = Path.of("..", "sableos-boot", "target");
    }
    final Path target = candidate;
    try (Stream<Path> files = Files.list(target)) {
      return files
          .filter(path -> path.getFileName().toString().startsWith("sableos-boot-"))
          .filter(path -> path.getFileName().toString().endsWith(".jar"))
          .filter(path -> !path.getFileName().toString().contains("sources"))
          .findFirst()
          .map(path -> path.toAbsolutePath().normalize())
          .orElseThrow(() -> new IllegalStateException("fat JAR not found in " + target));
    } catch (IOException failure) {
      throw new IllegalStateException("cannot locate fat JAR in " + target, failure);
    }
  }

  private static long count(Path workspace, String sql, Object... args) throws SQLException {
    try (Connection connection = connect(workspace);
        PreparedStatement statement = connection.prepareStatement(sql)) {
      bind(statement, args);
      try (ResultSet result = statement.executeQuery()) {
        result.next();
        return result.getLong(1);
      }
    }
  }

  private static String string(Path workspace, String sql, Object... args) throws SQLException {
    try (Connection connection = connect(workspace);
        PreparedStatement statement = connection.prepareStatement(sql)) {
      bind(statement, args);
      try (ResultSet result = statement.executeQuery()) {
        return result.next() ? result.getString(1) : null;
      }
    }
  }

  private static Connection connect(Path workspace) throws SQLException {
    Connection connection =
        DriverManager.getConnection("jdbc:sqlite:" + workspace.resolve("sableos.db"));
    try (Statement statement = connection.createStatement()) {
      statement.execute("PRAGMA busy_timeout = 5000");
    }
    return connection;
  }

  private static void bind(PreparedStatement statement, Object... args) throws SQLException {
    for (int index = 0; index < args.length; index++) {
      statement.setObject(index + 1, args[index]);
    }
  }

  private record Running(Process process, Path stdout, Path stderr) {}

  private record Result(int exitCode, String stdout, String stderr) {}

  private enum StubMode {
    SUCCESS_TOOL_THEN_TEXT,
    ASK_USER,
    APPROVAL,
    AUTH_FAILURE,
    SLOW_SECOND
  }

  private static final class StubOpenAi implements AutoCloseable {

    private final HttpServer server;
    private final StubMode mode;
    private final CountDownLatch secondRequestStarted = new CountDownLatch(1);
    private final CountDownLatch releaseSecond = new CountDownLatch(1);

    private StubOpenAi(StubMode mode) throws IOException {
      this.mode = mode;
      this.server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      this.server.createContext("/", this::handle);
      this.server.start();
    }

    private static StubOpenAi start(StubMode mode) throws IOException {
      return new StubOpenAi(mode);
    }

    private String baseUrl() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (mode == StubMode.AUTH_FAILURE) {
        byte[] payload =
            ("{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"bad key " + SECRET + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(401, payload.length);
        exchange.getResponseBody().write(payload);
        exchange.close();
        return;
      }
      boolean second = body.contains("\"tool_call_id\"");
      if (second) {
        secondRequestStarted.countDown();
      }
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
      exchange.sendResponseHeaders(200, 0);
      OutputStream out = exchange.getResponseBody();
      if (mode == StubMode.SLOW_SECOND && second) {
        try {
          releaseSecond.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
        exchange.close();
        return;
      }
      if (!second) {
        if (mode == StubMode.ASK_USER) {
          writeChunk(out, toolChunk("call_ask", "ask_user", "{\"question\":\"你叫什么？\"}"));
        } else if (mode == StubMode.APPROVAL) {
          writeChunk(
              out,
              toolChunk("call_notify", "notify", "{\"channel\":\"ops\",\"message\":\"hello\"}"));
        } else {
          writeChunk(
              out,
              toolChunk("call_1", "save_memory", "{\"content\":\"巡检完成\",\"scope\":\"archival\"}"));
        }
        writeChunk(out, finishChunk("tool_calls", 40));
      } else {
        writeChunk(out, textChunk("第一段"));
        writeChunk(out, textChunk("第二段"));
        writeChunk(out, finishChunk("stop", 50));
      }
      out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
      out.flush();
      exchange.close();
    }

    private static ObjectNode textChunk(String text) {
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      choice.putObject("delta").put("content", text);
      choice.putNull("finish_reason");
      return chunk;
    }

    private static ObjectNode toolChunk(String id, String name, String arguments) {
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      ObjectNode delta = choice.putObject("delta");
      ArrayNode calls = delta.putArray("tool_calls");
      ObjectNode call = calls.addObject();
      call.put("index", 0);
      call.put("id", id);
      call.put("type", "function");
      ObjectNode function = call.putObject("function");
      function.put("name", name);
      function.put("arguments", arguments);
      choice.putNull("finish_reason");
      return chunk;
    }

    private static ObjectNode finishChunk(String reason, int promptTokens) {
      ObjectNode chunk = MAPPER.createObjectNode();
      ArrayNode choices = chunk.putArray("choices");
      ObjectNode choice = choices.addObject();
      choice.putObject("delta");
      choice.put("finish_reason", reason);
      ObjectNode usage = chunk.putObject("usage");
      usage.put("prompt_tokens", promptTokens);
      usage.put("total_tokens", promptTokens);
      usage.putObject("prompt_tokens_details").put("cached_tokens", 0);
      return chunk;
    }

    private static void writeChunk(OutputStream out, ObjectNode chunk) throws IOException {
      out.write(
          ("data: " + MAPPER.writeValueAsString(chunk) + "\n\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
    }

    @Override
    public void close() {
      releaseSecond.countDown();
      server.stop(0);
    }
  }
}
