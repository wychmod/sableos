package com.sableos.core.terminal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 基于 {@link ReentrantLock} 的单读端仲裁器（026）。
 *
 * <p>持锁期间只做阻塞读行，不做 JDBC / 网络 IO；锁必须是 {@code ReentrantLock}，避免虚拟线程被 {@code synchronized} 钉住（AGENTS
 * §5.2）。
 */
public final class SequentialTerminalInputArbiter implements TerminalInputArbiter {

  private static final String VIEW_CONTROL_PREFIX = ":view";

  private final BufferedReader in;
  private final PrintStream out;
  private final ReentrantLock lock = new ReentrantLock();
  private final AtomicReference<Consumer<String>> viewSwitchHandler = new AtomicReference<>();

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：BufferedReader/PrintStream 是构造注入的共享 IO 协作者，本类不暴露它们；" + "共享唯一读端正是消除输入争抢的设计目标。")
  public SequentialTerminalInputArbiter(BufferedReader in, PrintStream out) {
    this.in = in;
    this.out = out;
  }

  public SequentialTerminalInputArbiter(InputStream in, PrintStream out, Charset charset) {
    this(new BufferedReader(new InputStreamReader(in, charset)), out);
  }

  @Override
  public String readLine(InputRole role, String prompt) {
    lock.lock();
    try {
      while (true) {
        if (prompt != null && !prompt.isEmpty()) {
          out.print(prompt);
          out.flush();
        }
        String line = in.readLine();
        if (line == null) {
          return null;
        }
        Consumer<String> handler = viewSwitchHandler.get();
        if (handler != null && line.trim().startsWith(VIEW_CONTROL_PREFIX)) {
          // 视图切换是控制行，不是本次问题的答案：执行后继续等待真正的回答。
          handler.accept(line.trim());
          continue;
        }
        return line;
      }
    } catch (IOException failure) {
      throw new UncheckedIOException("读取终端输入失败", failure);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void setViewSwitchHandler(Consumer<String> handler) {
    viewSwitchHandler.set(handler);
  }
}
