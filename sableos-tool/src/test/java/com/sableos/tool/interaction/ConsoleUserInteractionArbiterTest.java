package com.sableos.tool.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.terminal.SequentialTerminalInputArbiter;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：{@code ask_user} 通过共享仲裁器读行，与对话循环同步。 */
class ConsoleUserInteractionArbiterTest {

  @Test
  @DisplayName("共享 arbiter 时提问提示由仲裁器输出且答案原样返回")
  void askUsesSharedArbiter() {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);
    SequentialTerminalInputArbiter arbiter =
        new SequentialTerminalInputArbiter(new BufferedReader(new StringReader("staging\n")), out);
    ConsoleUserInteraction interaction = new ConsoleUserInteraction(arbiter, out);

    String answer = interaction.ask("部署环境?");

    assertThat(answer).isEqualTo("staging");
    assertThat(buf.toString(StandardCharsets.UTF_8)).contains("[Agent 提问] 部署环境?");
  }
}
