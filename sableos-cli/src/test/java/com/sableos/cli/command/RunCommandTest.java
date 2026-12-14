package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.interaction.SessionBusyException;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunExitCode;
import com.sableos.core.run.SingleRunIncompleteCode;
import com.sableos.core.run.SingleRunIncompleteReason;
import com.sableos.core.run.SingleRunOutcome;
import com.sableos.core.run.SingleRunOutcomeDetail;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import com.sableos.core.run.SingleRunSubtaskState;
import com.sableos.core.run.SingleRunTaskSource;
import com.sableos.core.run.SingleRunUsage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RunCommandTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);
  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final InputStream originalIn = System.in;
  private final String originalLogTarget = System.getProperty("SABLEOS_LOG_TARGET");
  private final String originalUnattended = System.getProperty("sableos.interaction.unattended");

  @AfterEach
  void restore() {
    System.setOut(originalOut);
    System.setErr(originalErr);
    System.setIn(originalIn);
    restoreProperty("SABLEOS_LOG_TARGET", originalLogTarget);
    restoreProperty("sableos.interaction.unattended", originalUnattended);
  }

  @Test
  void missingAgentIsRejectedWithoutReadingStdin() {
    InputStream bomb =
        new InputStream() {
          @Override
          public int read() {
            throw new AssertionError("must not read stdin");
          }
        };

    RunCommand.StageA stage =
        RunCommand.validateStageA(null, "hi", false, null, "json", bomb, DEFAULT, MAX);

    assertThat(stage.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  void messageAndStdinAreMutuallyExclusiveWithoutReadingStdin() {
    InputStream bomb =
        new InputStream() {
          @Override
          public int read() {
            throw new AssertionError("must not read stdin");
          }
        };

    RunCommand.StageA stage =
        RunCommand.validateStageA("agent", "hi", true, null, "json", bomb, DEFAULT, MAX);

    assertThat(stage.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  void neitherMessageNorStdinIsRejected() {
    RunCommand.StageA stage =
        RunCommand.validateStageA(
            "agent", null, false, null, "json", InputStream.nullInputStream(), DEFAULT, MAX);

    assertThat(stage.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  void blankAndTooLargeMessagesAreRejected() {
    assertThat(
            RunCommand.validateStageA(
                    "agent",
                    "   ",
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.EMPTY_INPUT);
    assertThat(
            RunCommand.validateStageA(
                    "agent",
                    "x".repeat(32769),
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.INPUT_TOO_LARGE);
  }

  @Test
  void stdinDoesNotDrainHugeStreamAfterLimit() throws Exception {
    byte[] payload = "x".repeat(100_000).getBytes(StandardCharsets.UTF_8);
    CountingInputStream input = new CountingInputStream(payload);

    RunCommand.StageA stage =
        RunCommand.validateStageA("agent", null, true, null, "json", input, DEFAULT, MAX);

    assertThat(stage.error().code()).isEqualTo(SingleRunError.INPUT_TOO_LARGE);
    assertThat(input.readChars).isLessThan(payload.length);
  }

  @Test
  void validStdinBecomesMessage() {
    RunCommand.StageA stage =
        RunCommand.validateStageA(
            "agent",
            null,
            true,
            null,
            "json",
            new ByteArrayInputStream("hello\n".getBytes(StandardCharsets.UTF_8)),
            DEFAULT,
            MAX);

    assertThat(stage.error()).isNull();
    assertThat(stage.message()).isEqualTo("hello\n");
    assertThat(stage.format()).isEqualTo(SingleRunOutputFormat.JSON);
  }

  @Test
  void invalidOutputAndTimeoutAreRejected() {
    assertThat(
            RunCommand.validateStageA(
                    "agent", "hi", false, null, "xml", InputStream.nullInputStream(), DEFAULT, MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(
            RunCommand.validateStageA(
                    "agent", "hi", false, null, "  ", InputStream.nullInputStream(), DEFAULT, MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(
            RunCommand.validateStageA(
                    "agent", "hi", false, 0, "json", InputStream.nullInputStream(), DEFAULT, MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(
            RunCommand.validateStageA(
                    "agent", "hi", false, 3601, "json", InputStream.nullInputStream(), DEFAULT, MAX)
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  void callWritesOnlyMachineJsonToStdoutAndRedirectsNoiseToStderr() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              System.out.println("third-party noise");
              return successOutput();
            },
            code -> {});

    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    int code = command.call();

    assertThat(code).isZero();
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("third-party noise");
    assertThat(stdout.toString(StandardCharsets.UTF_8)).doesNotContain("third-party noise");
    assertThat(System.getProperty("SABLEOS_LOG_TARGET")).isEqualTo(originalLogTarget);
  }

  @Test
  @DisplayName("035：撞满轮数只追加 stderr 诊断，stdout 的 12 字段契约不变、退出码仍为 0")
  void maxIterationsWarnsOnStderrWithoutBreakingStdoutContract() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) ->
                new SingleRunOutput(
                    "COMPLETED",
                    0,
                    "agent",
                    "run",
                    "session",
                    "trace",
                    "达到最大轮数，已停止",
                    null,
                    null,
                    1L,
                    false,
                    Instant.parse("2026-12-03T00:00:00Z"),
                    "MAX_ITERATIONS"),
            code -> {});

    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    int code = command.call();

    assertThat(code).isZero();
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    // 035 US2 起 --output json 为 13 字段（新增 summary）；终态原因仍只走 stderr，不进 stdout 契约。
    assertThat(json.size()).isEqualTo(13);
    assertThat(json.has("terminalReason")).isFalse();
    assertThat(json.has("summary")).isTrue();
    assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
    assertThat(stderr.toString(StandardCharsets.UTF_8))
        .contains("MAX_ITERATIONS")
        .contains("达到最大轮数");
  }

  @Test
  @DisplayName("035：自然答完不产生额外诊断噪音")
  void naturalCompletionKeepsStderrQuiet() {
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> successOutput(),
            code -> {});
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    assertThat(command.call()).isZero();
    assertThat(stderr.toString(StandardCharsets.UTF_8)).doesNotContain("MAX_ITERATIONS");
  }

  @Test
  void callReturnsEachDeterministicExitCode() {
    assertExit(0, 0);
    assertExit(1, 1);
    assertExit(2, 2);
    assertExit(124, 124);
    assertExit(130, 130);
  }

  @Test
  void runtimeFailureWritesFailedJsonAndReturnsExitOne() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              throw new IllegalStateException("boom");
            },
            code -> {});
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    int code = command.call();

    assertThat(code).isEqualTo(1);
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("FAILED");
    assertThat(json.get("exitCode").asInt()).isEqualTo(1);
    assertThat(json.get("error").get("code").asText()).isEqualTo(SingleRunError.EXECUTION_FAILED);
  }

  @Test
  void sessionBusyIsRejectedWithExitTwo() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              throw new SessionBusyException("session", "run", "request");
            },
            code -> {});
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";
    command.sessionId = "session";

    int code = command.call();

    assertThat(code).isEqualTo(2);
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("REJECTED");
    assertThat(json.get("exitCode").asInt()).isEqualTo(2);
    assertThat(json.get("runId").isNull()).isTrue();
    assertThat(json.get("error").get("code").asText()).isEqualTo(SingleRunError.SESSION_BUSY);
  }

  @Test
  @DisplayName("056：json2 stdout 是旧 13 字段 + outcome，且不再出现 stderr 的 MAX_ITERATIONS 诊断之外的内容")
  void jsonV2WritesFourteenFields() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command =
        command((request, token, events) -> partialOutput(SingleRunExitCode.COMPLETED.code()));

    command.agent = "agent";
    command.message = "hello";
    command.output = "json2";

    assertThat(command.call()).isZero();
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.size()).isEqualTo(14);
    assertThat(json.get("outcome").get("outcome").asText()).isEqualTo("PARTIAL");
    assertThat(json.get("outcome").get("stopReason").asText()).isEqualTo("MAX_ITERATIONS");
    assertThat(json.get("outcome").get("completed").asBoolean()).isFalse();
    // 旧诊断行仍在 stderr（035 契约不变）。
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("MAX_ITERATIONS");
  }

  @Test
  @DisplayName("056：--exit-on-partial + json2 返回 3，JSON 的 exitCode 与进程退出码一致")
  void exitOnPartialReturnsThree() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand command =
        command((request, token, events) -> partialOutput(SingleRunExitCode.PARTIAL.code()));

    command.agent = "agent";
    command.message = "hello";
    command.output = "json2";
    command.exitOnPartial = true;

    assertThat(command.call()).isEqualTo(3);
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("exitCode").asInt()).isEqualTo(3);
    assertThat(json.get("outcome").get("outcome").asText()).isEqualTo("PARTIAL");
  }

  @Test
  @DisplayName("056：--exit-on-partial 与旧格式同用在阶段 A 被拒绝（退出码 2，零运行）")
  void exitOnPartialWithLegacyFormatIsRejected() throws Exception {
    boolean[] executed = {false};
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              executed[0] = true;
              return successOutput();
            },
            code -> {});
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";
    command.exitOnPartial = true;

    assertThat(command.call()).isEqualTo(2);
    assertThat(executed[0]).isFalse();
    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("REJECTED");
    assertThat(json.get("exitCode").asInt()).isEqualTo(2);
  }

  @Test
  @DisplayName("056：PARTIAL 永远不占用输入错误码 2；旧格式 + --exit-on-partial 在阶段 A 拒绝")
  void partialNeverUsesInputErrorCode() {
    assertThat(SingleRunExitCode.INPUT_ERROR.code()).isEqualTo(2);
    assertThat(SingleRunExitCode.PARTIAL.code()).isEqualTo(3);

    for (String legacy : List.of("text", "json", "jsonl")) {
      RunCommand.StageA stage =
          RunCommand.validateStageA(
              "agent",
              "hi",
              false,
              null,
              null,
              true,
              null,
              legacy,
              InputStream.nullInputStream(),
              DEFAULT,
              MAX,
              List.of());
      assertThat(stage.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
    }
    for (String v2 : List.of("json2", "jsonl2")) {
      RunCommand.StageA stage =
          RunCommand.validateStageA(
              "agent",
              "hi",
              false,
              null,
              null,
              true,
              null,
              v2,
              InputStream.nullInputStream(),
              DEFAULT,
              MAX,
              List.of());
      assertThat(stage.error()).isNull();
    }
  }

  @Test
  @DisplayName("056：json2 输出格式字面量大小写不敏感，且 text 分支不受 v2 影响")
  void jsonV2LiteralsParse() {
    assertThat(SingleRunOutputFormat.fromCli("JSON2")).isEqualTo(SingleRunOutputFormat.JSON_V2);
    assertThat(SingleRunOutputFormat.fromCli("jsonl2")).isEqualTo(SingleRunOutputFormat.JSONL_V2);
    assertThat(SingleRunOutputFormat.JSONL_V2.isJsonLines()).isTrue();
    assertThat(SingleRunOutputFormat.JSON_V2.isJsonLines()).isFalse();
    assertThat(SingleRunOutputFormat.JSON_V2.isJsonDocument()).isTrue();
  }

  private static RunCommand command(RunCommand.SingleRunExecutor executor) {
    return new RunCommand(DEFAULT, MAX, Duration.ofSeconds(1), executor, code -> {});
  }

  private static SingleRunOutput partialOutput(int exitCode) {
    SingleRunOutcomeDetail outcome =
        new SingleRunOutcomeDetail(
            SingleRunOutcome.PARTIAL,
            "MAX_ITERATIONS",
            false,
            SingleRunTaskSource.SESSION_TODOS,
            SingleRunSubtaskState.NOT_APPLICABLE,
            List.of(
                new SingleRunIncompleteReason(
                    SingleRunIncompleteCode.MAX_ITERATIONS, "达到最大轮数，运行被提前停止", List.of())),
            false);
    return new SingleRunOutput(
        "COMPLETED",
        exitCode,
        "agent",
        "run",
        "session",
        "trace",
        "达到最大轮数，已停止",
        null,
        new SingleRunUsage(1, 1, 2, null, null, 1, List.of("cacheReadTokens", "cacheWriteTokens")),
        1L,
        false,
        Instant.parse("2026-12-03T00:00:00Z"),
        "MAX_ITERATIONS",
        null,
        null,
        outcome);
  }

  private void assertExit(int statusCode, int expected) {
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) ->
                new SingleRunOutput(
                    statusCode == 0 ? "COMPLETED" : "FAILED",
                    statusCode,
                    "agent",
                    statusCode == 2 ? null : "run",
                    statusCode == 2 ? null : "session",
                    statusCode == 2 ? null : "trace",
                    statusCode == 0 ? "ok" : null,
                    statusCode == 0 ? null : new SingleRunError("CODE", "message"),
                    statusCode == 2
                        ? null
                        : new SingleRunUsage(
                            1, 1, 2, null, null, 1, List.of("cacheReadTokens", "cacheWriteTokens")),
                    1L,
                    false,
                    Instant.parse("2026-12-03T00:00:00Z")),
            code -> {});
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";
    command.sessionId = null;

    assertThat(command.call()).isEqualTo(expected);
  }

  private static SingleRunOutput successOutput() {
    return new SingleRunOutput(
        "COMPLETED",
        0,
        "agent",
        "run",
        "session",
        "trace",
        "ok",
        null,
        new SingleRunUsage(1, 1, 2, null, null, 1, List.of("cacheReadTokens", "cacheWriteTokens")),
        1L,
        false,
        Instant.parse("2026-12-03T00:00:00Z"));
  }

  private static void restoreProperty(String name, String previous) {
    if (previous == null) {
      System.clearProperty(name);
    } else {
      System.setProperty(name, previous);
    }
  }

  private static final class CountingInputStream extends InputStream {
    private final byte[] payload;
    private int index;
    private int readChars;

    private CountingInputStream(byte[] payload) {
      this.payload = payload;
    }

    @Override
    public int read() {
      if (index >= payload.length) {
        return -1;
      }
      readChars++;
      return payload[index++];
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      if (index >= payload.length) {
        return -1;
      }
      int count = Math.min(length, payload.length - index);
      System.arraycopy(payload, index, buffer, offset, count);
      index += count;
      readChars += count;
      return count;
    }
  }
}
