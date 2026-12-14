package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.cost.RunCostLine;
import com.sableos.core.cost.RunCostReport;
import com.sableos.core.cost.RunCostTotal;
import com.sableos.core.run.SingleRunOutput;
import com.sableos.core.run.SingleRunUsage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 055：{@code sableos run --cost} 的费用只在 stderr，stdout 契约零改动。
 *
 * <p>三条硬约束：{@code --output json} 仍 13 字段；{@code --cost} 未给时不产生任何费用输出；开关透传到 {@code
 * SingleRunRequest.cost}。
 */
class RunCommandCostTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);
  private static final Instant FINISHED = Instant.parse("2026-12-13T00:00:00Z");

  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final String originalLogTarget = System.getProperty("SABLEOS_LOG_TARGET");
  private final String originalUnattended = System.getProperty("sableos.interaction.unattended");

  @AfterEach
  void restore() {
    System.setOut(originalOut);
    System.setErr(originalErr);
    restoreProperty("SABLEOS_LOG_TARGET", originalLogTarget);
    restoreProperty("sableos.interaction.unattended", originalUnattended);
  }

  @Test
  @DisplayName("显式 --cost：stdout 仍是 13 字段，费用只在 stderr")
  void costGoesToStderrOnly() throws Exception {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command = command((request, token, events) -> withCost(successOutput()));

    command.agent = "agent";
    command.message = "hello";
    command.output = "json";
    command.cost = Boolean.TRUE;

    assertThat(command.call()).isZero();

    JsonNode json = MAPPER.readTree(stdout.toString(StandardCharsets.UTF_8));
    assertThat(json.size()).isEqualTo(13);
    assertThat(json.has("cost")).isFalse();
    assertThat(stderr.toString(StandardCharsets.UTF_8))
        .contains("[费用估算] 0.0021 CNY（计价版本 v1）")
        .contains("范围：");
  }

  @Test
  @DisplayName("未给 --cost：stderr 零费用输出，与 055 之前一致")
  void noCostKeepsStderrClean() {
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command = command((request, token, events) -> successOutput());

    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    assertThat(command.call()).isZero();
    assertThat(stderr.toString(StandardCharsets.UTF_8)).doesNotContain("[费用估算]");
  }

  @Test
  @DisplayName("--cost 透传到 SingleRunRequest；--no-cost 同样透传")
  void flagIsPropagatedToRequest() {
    List<Boolean> seen = new ArrayList<>();
    RunCommand command =
        command(
            (request, token, events) -> {
              seen.add(request.cost());
              return successOutput();
            });
    command.agent = "agent";
    command.message = "hello";
    command.output = "json";

    System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    command.cost = Boolean.TRUE;
    command.call();
    command.cost = Boolean.FALSE;
    command.call();
    command.cost = null;
    command.call();

    assertThat(seen).containsExactly(Boolean.TRUE, Boolean.FALSE, null);
  }

  @Test
  @DisplayName("TEXT 模式：stdout 仍只有正文，费用在 stderr")
  void textModeKeepsStdoutToReply() {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    RunCommand command = command((request, token, events) -> withCost(successOutput()));

    command.agent = "agent";
    command.message = "hello";
    command.output = "text";
    command.cost = Boolean.TRUE;

    assertThat(command.call()).isZero();
    assertThat(stdout.toString(StandardCharsets.UTF_8)).isEqualTo("ok\n");
    assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("[费用估算]");
  }

  private static RunCommand command(RunCommand.SingleRunExecutor executor) {
    return new RunCommand(DEFAULT, MAX, Duration.ofSeconds(1), executor, code -> {});
  }

  private static SingleRunOutput withCost(SingleRunOutput base) {
    return new SingleRunOutput(
        base.status(),
        base.exitCode(),
        base.agent(),
        base.runId(),
        base.sessionId(),
        base.traceId(),
        base.reply(),
        base.error(),
        base.usage(),
        base.durationMs(),
        base.partialOutputIncomplete(),
        base.finishedAt(),
        base.terminalReason(),
        base.summary(),
        report());
  }

  private static RunCostReport report() {
    return new RunCostReport(
        "run",
        List.of(new RunCostTotal("CNY", new BigDecimal("0.0021"), 1, 1)),
        List.of(
            new RunCostLine(
                "openai", "gpt-x", "CNY", "v1", 1, 800L, 200L, 0L, 100L, new BigDecimal("0.0021"))),
        List.of(),
        List.of("v1"),
        "估算基于已落库的 llm_calls 用量与配置单价（计价版本 v1），不含未记录的调用",
        List.of("缓存用量与输入用量均按上游原值计价，未做任何按零退化"),
        false,
        false,
        0);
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
        FINISHED);
  }

  private static void restoreProperty(String name, String previous) {
    if (previous == null) {
      System.clearProperty(name);
    } else {
      System.setProperty(name, previous);
    }
  }
}
