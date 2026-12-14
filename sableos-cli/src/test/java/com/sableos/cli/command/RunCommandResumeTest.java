package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunOutputFormat;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 057：{@code sableos run --resume <runId>} 的阶段 A 校验与请求构造（零 Spring）。 */
class RunCommandResumeTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);
  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final String originalLogTarget = System.getProperty("SABLEOS_LOG_TARGET");
  private final String originalUnattended = System.getProperty("sableos.interaction.unattended");

  @AfterEach
  void restore() {
    System.setOut(originalOut);
    System.setErr(originalErr);
    if (originalLogTarget == null) {
      System.clearProperty("SABLEOS_LOG_TARGET");
    } else {
      System.setProperty("SABLEOS_LOG_TARGET", originalLogTarget);
    }
    if (originalUnattended == null) {
      System.clearProperty("sableos.interaction.unattended");
    } else {
      System.setProperty("sableos.interaction.unattended", originalUnattended);
    }
  }

  @Test
  @DisplayName("--resume 不要求 --agent，也不读取标准输入")
  void resumeAcceptsMissingAgentAndDoesNotReadStdin() {
    InputStream bomb =
        new InputStream() {
          @Override
          public int read() {
            throw new AssertionError("must not read stdin");
          }
        };

    RunCommand.StageA stage =
        RunCommand.validateStageA(
            null,
            null,
            false,
            "run_abc",
            null,
            false,
            null,
            "json",
            bomb,
            DEFAULT,
            MAX,
            java.util.List.of());

    assertThat(stage.error()).isNull();
    assertThat(stage.resume()).isTrue();
    assertThat(stage.resumeRunId()).isEqualTo("run_abc");
    assertThat(stage.message()).isNull();
  }

  @Test
  @DisplayName("--resume 与 --message / --stdin 互斥")
  void resumeIsMutuallyExclusiveWithInput() {
    assertThat(
            RunCommand.validateStageA(
                    null,
                    "继续",
                    false,
                    "run_abc",
                    null,
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX,
                    java.util.List.of())
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);

    assertThat(
            RunCommand.validateStageA(
                    null,
                    null,
                    true,
                    "run_abc",
                    null,
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX,
                    java.util.List.of())
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  @DisplayName("--resume 与 --session 互斥（恢复目标已包含会话）")
  void resumeIsMutuallyExclusiveWithSession() {
    assertThat(
            RunCommand.validateStageA(
                    null,
                    null,
                    false,
                    "run_abc",
                    "sess-1",
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX,
                    java.util.List.of())
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  @DisplayName("空白 --resume 被拒绝，不退化成新任务")
  void blankResumeIdIsRejected() {
    assertThat(
            RunCommand.validateStageA(
                    null,
                    null,
                    false,
                    "   ",
                    null,
                    false,
                    null,
                    "json",
                    InputStream.nullInputStream(),
                    DEFAULT,
                    MAX,
                    java.util.List.of())
                .error()
                .code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  @DisplayName("恢复请求以 resume=true 及原运行标识下发，且不携带新消息")
  void resumeRequestCarriesNoMessage() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand[] seen = new RunCommand[1];
    var captured = new Object[1];
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              captured[0] = request;
              return new SingleRunOutput(
                  "COMPLETED",
                  0,
                  "agent",
                  "run_new",
                  "sess-1",
                  "trace",
                  "已恢复",
                  null,
                  null,
                  1L,
                  false,
                  Instant.parse("2026-12-13T00:00:00Z"),
                  "NATURAL");
            },
            code -> {});
    seen[0] = command;
    command.resumeRunId = "run_old";
    command.output = "json";

    int code = command.call();

    assertThat(code).isZero();
    com.sableos.core.run.SingleRunRequest request =
        (com.sableos.core.run.SingleRunRequest) captured[0];
    assertThat(request.resume()).isTrue();
    assertThat(request.resumeRunId()).isEqualTo("run_old");
    assertThat(request.message()).isNull();
    assertThat(request.outputFormat()).isEqualTo(SingleRunOutputFormat.JSON);

    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("没有快照时退出码为 2（输入/前置错误），不是执行失败")
  void missingCheckpointExitsTwo() {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) ->
                SingleRunOutput.rejected(
                    "agent",
                    new SingleRunError(SingleRunError.RESUME_BLOCKED, "RESUME_NO_CHECKPOINT 找不到快照"),
                    Instant.parse("2026-12-13T00:00:00Z")),
            code -> {});
    command.resumeRunId = "run_missing";
    command.output = "json";

    int code = command.call();

    assertThat(code).isEqualTo(2);
    JsonNode json;
    try {
      json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    } catch (Exception failure) {
      throw new AssertionError("stdout 必须是可解析的 JSON", failure);
    }
    assertThat(json.get("status").asText()).isEqualTo("REJECTED");
    assertThat(json.get("error").get("code").asText()).isEqualTo(SingleRunError.RESUME_BLOCKED);
  }
}
