package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** {@code sableos chat} 把新开和指定会话交给 {@link com.sableos.channel.cli.CliChannel}，这里只验收选项能被解析。 */
class ChatCommandTest {

  @Test
  @DisplayName("chat选项_能解析新开和指定会话")
  void chatFlags_parseNewAndSession() {
    ChatCommand command = new ChatCommand();
    new CommandLine(command).parseArgs("--profile", "demo", "--new", "--session", "cli:u:demo");

    assertThat(command.profileName).isEqualTo("demo");
    assertThat(command.startNew).isTrue();
    assertThat(command.sessionId).isEqualTo("cli:u:demo");
  }
}
