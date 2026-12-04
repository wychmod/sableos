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
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 026：单读端顺序返回，{:view 控制行不消费问题答案，锁纪律与并发下不丢行不重复。 */
class SequentialTerminalInputArbiterTest {

  private static final Pattern SYNCHRONIZED_BLOCK = Pattern.compile("\\bsynchronized\\s*\\(");
  private static final String SOURCE_RELATIVE_PATH =
      "src/main/java/com/sableos/core/terminal/SequentialTerminalInputArbiter.java";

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

  @Test
  @DisplayName("多个虚拟线程并发读行：每行只被一个线程取走，无丢失无重复")
  void concurrentVirtualThreadsConsumeEachLineExactlyOnce() throws Exception {
    int lineCount = 200;
    StringBuilder script = new StringBuilder();
    for (int index = 0; index < lineCount; index++) {
      script.append("line-").append(index).append('\n');
    }
    SequentialTerminalInputArbiter arbiter = arbiter(script.toString());
    Set<String> consumed = ConcurrentHashMap.newKeySet();
    List<String> duplicates = Collections.synchronizedList(new ArrayList<>());

    List<Future<?>> futures = new ArrayList<>();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int worker = 0; worker < 8; worker++) {
        futures.add(
            executor.submit(
                () -> {
                  String line;
                  while ((line = arbiter.readLine(InputRole.CHAT_LOOP, "")) != null) {
                    if (!consumed.add(line)) {
                      duplicates.add(line);
                    }
                  }
                }));
      }
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(duplicates).isEmpty();
    assertThat(consumed).hasSize(lineCount);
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
    // 只扫代码行：javadoc 里就写着 synchronized 这个词，不能被注释误伤也不能靠注释蒙混过关。
    List<String> codeLines =
        Files.readAllLines(locateSource(), StandardCharsets.UTF_8).stream()
            .map(String::trim)
            .filter(
                line -> !line.startsWith("*") && !line.startsWith("//") && !line.startsWith("/*"))
            .toList();
    assertThat(codeLines).noneMatch(line -> SYNCHRONIZED_BLOCK.matcher(line).find());
  }

  /** 从当前工作目录向上找源码：IDE 单跑时工作目录未必是模块根。 */
  private static Path locateSource() {
    Path base = Path.of(System.getProperty("user.dir")).toAbsolutePath();
    for (int depth = 0; depth <= 3 && base != null; depth++) {
      Path direct = base.resolve(SOURCE_RELATIVE_PATH);
      if (Files.isRegularFile(direct)) {
        return direct;
      }
      Path inModule = base.resolve("sableos-core").resolve(SOURCE_RELATIVE_PATH);
      if (Files.isRegularFile(inModule)) {
        return inModule;
      }
      base = base.getParent();
    }
    throw new IllegalStateException("找不到 SequentialTerminalInputArbiter 源码，无法校验锁纪律");
  }

  private static SequentialTerminalInputArbiter arbiter(String script) {
    return new SequentialTerminalInputArbiter(
        new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
        StandardCharsets.UTF_8);
  }
}
