package com.sableos.core.terminal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：单读端顺序返回，{:view 控制行不消费问题答案。 */
class SequentialTerminalInputArbiterTest {

  @Test
  @DisplayName("连续读行按输入顺序返回，EOF 返回 null")
  void readsLinesInOrder() {
    SequentialTerminalInputArbiter arbiter = arbiter("第一行\n第二行\n");

    assertThat(arbiter.readLine(InputRole.CHAT_LOOP, "> ")).isEqualTo("第一行");
    assertThat(arbiter.readLine(InputRole.ASK_USER, "? ")).isEqualTo("第二行");
    assertThat(arbiter.readLine(InputRole.CHAT_LOOP, "> ")).isNull();
  }

  @Test
  @DisplayName("等待答案时的 :view 控制行触发回调后继续等待真正答案")
  void viewControlLineDoesNotConsumeAnswer() {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    SequentialTerminalInputArbiter arbiter =
        new SequentialTerminalInputArbiter(
            new BufferedReader(new java.io.StringReader(":view detail\nstaging\n")),
            new PrintStream(output, true, StandardCharsets.UTF_8));
    List<String> controls = new ArrayList<>();
    arbiter.setViewSwitchHandler(controls::add);

    String answer = arbiter.readLine(InputRole.ASK_USER, "? ");

    assertThat(answer).isEqualTo("staging");
    assertThat(controls).containsExactly(":view detail");
  }

  private static SequentialTerminalInputArbiter arbiter(String script) {
    return new SequentialTerminalInputArbiter(
        new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
        StandardCharsets.UTF_8);
  }
}
