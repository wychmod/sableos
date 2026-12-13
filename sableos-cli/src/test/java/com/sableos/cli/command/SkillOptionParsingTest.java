package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.run.SingleRunError;
import com.sableos.core.run.SingleRunOutputFormat;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * 051：`--skill` 的 Picocli 解析与阶段 A 口径。
 *
 * <p>只覆盖参数层：真正启动运行时（Spring / 模型）不在单测范围，绑定校验由 `DefaultSingleRunServiceSkillTest` 与
 * `CliChannelSkillSelectionTest` 负责。
 */
class SkillOptionParsingTest {

  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);

  private static RunCommand.StageA validate(List<String> skills) {
    return RunCommand.validateStageA(
        "agent",
        "hi",
        false,
        null,
        null,
        false,
        null,
        "json",
        InputStream.nullInputStream(),
        DEFAULT,
        MAX,
        skills);
  }

  @Test
  @DisplayName("run：--skill 可重复，重复名去重保序")
  void runParsesRepeatedSkill() {
    RunCommand command = new RunCommand();
    new CommandLine(command)
        .parseArgs(
            "--agent", "a", "--message", "hi", "--skill", "report-format", "--skill", "other");

    assertThat(command.skills).containsExactly("report-format", "other");
  }

  @Test
  @DisplayName("run：--skill 支持逗号分隔，与重复写法等价")
  void runParsesCommaSeparatedSkills() {
    RunCommand command = new RunCommand();
    new CommandLine(command)
        .parseArgs("--agent", "a", "--message", "hi", "--skill", "a,b", "--skill", "b,c");

    RunCommand.StageA stage =
        RunCommand.validateStageA(
            command.agent,
            command.message,
            command.stdin,
            null,
            null,
            false,
            command.timeoutSeconds,
            command.output,
            InputStream.nullInputStream(),
            DEFAULT,
            MAX,
            command.skills);
    assertThat(stage.error()).isNull();
    assertThat(stage.skills()).containsExactly("a", "b", "c");
  }

  @Test
  @DisplayName("run：不传 --skill 时为空，stage A 通过")
  void runWithoutSkillKeepsEmpty() {
    RunCommand command = new RunCommand();
    new CommandLine(command).parseArgs("--agent", "a", "--message", "hi");

    assertThat(command.skills).isEmpty();
    assertThat(validate(command.skills).error()).isNull();
    assertThat(validate(command.skills).skills()).isEmpty();
  }

  @Test
  @DisplayName("run：--skill 与 --session 可以组合（绑定校验交给运行期）")
  void runAllowsSkillWithSession() {
    RunCommand command = new RunCommand();
    new CommandLine(command)
        .parseArgs(
            "--agent", "a", "--message", "hi", "--session", "s-1", "--skill", "report-format");

    assertThat(command.skills).containsExactly("report-format");
    assertThat(command.sessionId).isEqualTo("s-1");
  }

  @Test
  @DisplayName("run：非法名 / 空 token / 9 个名字在 stage A 被拒")
  void runRejectsInvalidSkillsAtStageA() {
    assertThat(validate(List.of("../escape")).error().code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(validate(List.of("a", " ")).error().code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(
            validate(List.of("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9")).error().code())
        .isEqualTo(SingleRunError.INVALID_ARGUMENT);
  }

  @Test
  @DisplayName("run：超长名字被拒（64 字符上限）")
  void runRejectsOversizedSkillName() {
    RunCommand.StageA stage = validate(List.of("x".repeat(65)));

    assertThat(stage.error().code()).isEqualTo(SingleRunError.INVALID_ARGUMENT);
    assertThat(stage.error().message()).contains("非法的 Skill 名");
  }

  @Test
  @DisplayName("run：阶段 A 不读盘也不改变输出模式与超时口径")
  void runStageAKeepsFormatAndTimeout() {
    RunCommand.StageA stage =
        RunCommand.validateStageA(
            "agent",
            "hi",
            false,
            null,
            null,
            false,
            30,
            "jsonl",
            new ByteArrayInputStream(new byte[0]),
            DEFAULT,
            MAX,
            List.of("report-format"));

    assertThat(stage.error()).isNull();
    assertThat(stage.format()).isEqualTo(SingleRunOutputFormat.JSONL);
    assertThat(stage.timeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(stage.skills()).containsExactly("report-format");
  }

  @Test
  @DisplayName("chat：--skill 可重复并保留原始顺序")
  void chatParsesSkills() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs("--profile", "demo", "--skill", "a,b", "--skill", "c");

    assertThat(command.skills).containsExactly("a", "b", "c");
  }

  @Test
  @DisplayName("chat：--select 与 --skill 组合被拒，不进运行时")
  void chatRejectsSkillWithSelect() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs("--select", "--skill", "report-format");

    PrintStream originalErr = System.err;
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    try {
      System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
      command.run();
    } finally {
      System.setErr(originalErr);
    }

    assertThat(err.toString(StandardCharsets.UTF_8)).contains("--skill 不能与 --select 同时使用");
  }

  @Test
  @DisplayName("chat：不传 --skill 时为空")
  void chatWithoutSkillKeepsEmpty() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs("--profile", "demo");

    assertThat(command.skills).isEmpty();
  }
}
