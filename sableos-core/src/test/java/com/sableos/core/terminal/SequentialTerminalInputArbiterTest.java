package com.sableos.core.terminal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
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

  @Test
  @DisplayName("锁纪律：读端锁是 ReentrantLock，且无 synchronized 方法或同步块")
  void usesReentrantLockWithoutSynchronized() throws Exception {
    Field lock = SequentialTerminalInputArbiter.class.getDeclaredField("lock");
    assertThat(lock.getType()).isEqualTo(ReentrantLock.class);
    for (Method method : SequentialTerminalInputArbiter.class.getDeclaredMethods()) {
      assertThat(Modifier.isSynchronized(method.getModifiers()))
          .as("方法不得用 synchronized：JDK 21 虚拟线程会被钉在载体线程上（AGENTS §5.2）")
          .isFalse();
    }
    String source =
        Files.readString(
            Path.of("src/main/java/com/sableos/core/terminal/SequentialTerminalInputArbiter.java"),
            StandardCharsets.UTF_8);
    assertThat(source).doesNotContain("synchronized (").doesNotContain("synchronized(");
  }
}
