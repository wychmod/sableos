package com.sableos.core.context;

/**
 * 046：系统消息规则文件（{@code AGENT.md} 正文来源文件 / {@code bootstrap} 启动文件）超过单文件字节上限。
 *
 * <p><b>失败语义</b>：抛出本异常即表示本次规则组装<b>整体停止</b>，绝不把截断后的半份规则送进模型——半份规则比没有规则更危险，
 * 模型会按缺了一半的约定执行且无从察觉。调用方（019 {@code PromptBuilder} / 018 运行协调器 / Web 入口）在组装阶段就失败， 因此本次模型调用次数恒为 0。
 *
 * <p>message 携带<b>相对路径与上限字节数</b>（例如 {@code file=AGENTS.md limit=1048576 bytes}），让用户能直接定位到越限文件。
 * 相对路径来自工作区配置或 {@code AGENT.md} frontmatter，可能含换行，因此按项目约定先做 CRLF 净化。
 *
 * <p>映射口径：018 运行终态 {@code terminalReason = CONTEXT_RULE_FILE_TOO_LARGE}（{@code RunStatus.FAILED}），
 * 同步 Web 入口经 {@code GlobalExceptionHandler} 映射为 HTTP 400。异常本身继承 {@link RuntimeException} 而非 {@code
 * IllegalArgumentException}，避免落进「原样回显调用方输入」的通用 400 分支。
 */
public final class ContextRuleFileTooLargeException extends RuntimeException {

  /** 018 运行终态的 {@code terminalReason}。 */
  public static final String ERROR_CODE = "CONTEXT_RULE_FILE_TOO_LARGE";

  private static final long serialVersionUID = 1L;

  private final String relativePath;
  private final long maxFileBytes;

  /**
   * @param relativePath 越限文件在工作区内的相对路径（用于定位）
   * @param maxFileBytes 本次生效的单文件字节上限
   */
  public ContextRuleFileTooLargeException(String relativePath, long maxFileBytes) {
    super(buildMessage(relativePath, maxFileBytes));
    this.relativePath = relativePath == null ? "" : relativePath;
    this.maxFileBytes = maxFileBytes;
  }

  private static String buildMessage(String relativePath, long maxFileBytes) {
    return "系统消息规则文件超过单文件字节上限：file="
        + safe(relativePath)
        + " limit="
        + maxFileBytes
        + " bytes（本次规则组装已停止，未向模型发送不完整规则）";
  }

  /** 越限文件在工作区内的相对路径。 */
  public String relativePath() {
    return relativePath;
  }

  /** 本次生效的单文件字节上限。 */
  public long maxFileBytes() {
    return maxFileBytes;
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? "" : value.replaceAll("[\r\n]", "_");
  }
}
