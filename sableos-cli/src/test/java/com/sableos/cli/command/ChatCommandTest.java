package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** {@code sableos chat} 把新开和指定会话交给 {@link com.sableos.channel.cli.CliChannel}，这里只验收选项能被解析。 */
class ChatCommandTest {

  @Test
  @DisplayName("chat选项_--select 与 --new 或 --session 冲突时直接拒绝，不启动运行时")
  void selectConflictIsRejectedBeforeRuntimeStarts() {
    assertThat(rejectionMessageOf("--select", "--new"))
        .contains("--select 不能与 --new 或 --session 同时使用");
    assertThat(rejectionMessageOf("--select", "--session", "cli:u:demo"))
        .contains("--select 不能与 --new 或 --session 同时使用");
  }

  private static String rejectionMessageOf(String... args) {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs(args);
    PrintStream originalErr = System.err;
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    try {
      System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
      command.run();
    } finally {
      System.setErr(originalErr);
    }
    return err.toString(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("chat选项_能解析新开和指定会话")
  void chatFlags_parseNewAndSession() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs("--profile", "demo", "--new", "--session", "cli:u:demo");

    assertThat(command.profileName).isEqualTo("demo");
    assertThat(command.startNew).isTrue();
    assertThat(command.sessionId).isEqualTo("cli:u:demo");
  }

  @Test
  @DisplayName("chat选项_能解析会话选择筛选与纯文本模式")
  void chatFlags_parseSelectFiltersAndPlain() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command)
        .parseArgs(
            "--select",
            "--filter-agent",
            "agent-alpha",
            "--filter-status",
            "archived",
            "--filter-keyword",
            "进度",
            "--plain");

    assertThat(command.select).isTrue();
    assertThat(command.filterAgent).isEqualTo("agent-alpha");
    assertThat(command.filterStatus).isEqualTo("archived");
    assertThat(command.filterKeyword).isEqualTo("进度");
    assertThat(command.plain).isTrue();
  }
}
