package com.sableos.core.terminal;

/** 终端渲染模式（026）：交互终端用富样式，重定向/显式纯文本模式禁止任何 ANSI 转义。 */
public enum TerminalRenderMode {
  TTY_RICH,
  PLAIN;

  private static final String ENV_NO_COLOR = "NO_COLOR";
  private static final String ENV_MODE = "SABLEOS_CLI_MODE";
  private static final String MODE_PLAIN = "plain";

  /** 根据环境推断默认模式：有 console、未设 {@code NO_COLOR} 且未显式要求纯文本时用富样式。 */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification = "只比较固定 ASCII 环境变量值 plain，不涉及自然语言大小写映射。")
  public static TerminalRenderMode detect() {
    if (System.console() == null) {
      return PLAIN;
    }
    if (System.getenv(ENV_NO_COLOR) != null) {
      return PLAIN;
    }
    String mode = System.getenv(ENV_MODE);
    if (mode != null && MODE_PLAIN.equalsIgnoreCase(mode.trim())) {
      return PLAIN;
    }
    return TTY_RICH;
  }
}
