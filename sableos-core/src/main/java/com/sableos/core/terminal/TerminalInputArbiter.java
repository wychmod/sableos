package com.sableos.core.terminal;

import java.util.function.Consumer;

/**
 * 终端单读端顺序输入仲裁（026）。
 *
 * <p>CLI 对话循环、会话选择器与 {@code ask_user} 共享同一底层读端：任意时刻至多一个调用方持锁读行，避免两个 {@code BufferedReader}
 * 各自预读造成吞字或输入争抢。实现必须使用 {@link java.util.concurrent.locks.ReentrantLock}， 严禁 {@code
 * synchronized}——JDK 21 的虚拟线程在持 {@code synchronized} 阻塞读时会钉住载体线程。
 */
public interface TerminalInputArbiter {

  /**
   * 同步顺序读取一行。
   *
   * @param role 当前读端角色
   * @param prompt 非空时在持锁后、阻塞读行前打印并 flush
   * @return 一行文本；EOF 时返回 {@code null}
   */
  String readLine(InputRole role, String prompt);

  /** 注册视图切换控制钩子。等待 {@code ask_user} 回答期间，若读到以 {@code :view} 开头的控制行，应触发钩子后继续等待真正的答案。 */
  default void setViewSwitchHandler(Consumer<String> handler) {}
}
