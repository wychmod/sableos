package com.sableos.core.checkpoint;

/**
 * 工具调用的副作用类别（057 FR-003）。
 *
 * <p>与 021 的 {@link com.sableos.core.tool.SideEffectClass} 不同：后者回答「能否并发」，本枚举回答「恢复时这个调用会不会已经改过东西」。
 * 只读类工具不需要核对，写 / 外发 / 脚本类在结果未确认时必须被拦下。因此这里刻意收敛为五个值，不与 021 的类别混用。
 */
public enum ToolActionSideEffect {

  /** 无副作用（只读），恢复时可以直接重放。 */
  NONE,

  /** 修改本地文件。 */
  FILE_WRITE,

  /** 对外发送消息 / 告警 / Webhook。 */
  NOTIFY,

  /** 执行脚本 / 子进程。 */
  SHELL,

  /** 未声明或未知来源的工具：保守按「可能改过东西」处理。 */
  UNKNOWN;

  /** 内置命令工具名（057 起与 {@code ShellTools} 的注册名一致）。 */
  static final String SHELL_TOOL_NAME = "shell";

  /** 内置通知工具名。 */
  static final String NOTIFY_TOOL_NAME = "notify";

  /**
   * 由工具名与执行属性推导副作用类别。
   *
   * <p><b>为什么必须看工具名</b>：021 的 {@code SideEffectClass} 只有 READ_ONLY / WRITE / EXTERNAL_NOTIFY /
   * UNKNOWN 四值， 内置 {@code shell} 声明的是 {@code WRITE}——只看属性会把「跑了脚本」误记成「改了文件」，恢复时按错误的核对方法去比文件内容。
   * 工具名是本规格能拿到的唯一区分依据，因此先按名识别再回落属性。
   *
   * <p>只读 → {@link #NONE}；{@code shell} → {@link #SHELL}；{@code notify} 或 {@code EXTERNAL_NOTIFY} →
   * {@link #NOTIFY}；{@code WRITE} → {@link #FILE_WRITE}（文件与会话状态都算，恢复时两者都需核对）；其余（含未声明） → {@link
   * #UNKNOWN}。
   *
   * @param toolName 工具名（可为 null）
   * @param attributes 工具执行属性；null 时按 {@link #UNKNOWN}
   * @return 对应副作用类别
   */
  public static ToolActionSideEffect of(
      String toolName, com.sableos.core.tool.ToolExecutionAttributes attributes) {
    if (attributes == null) {
      return UNKNOWN;
    }
    if (attributes.readOnly()) {
      return NONE;
    }
    if (SHELL_TOOL_NAME.equals(toolName)) {
      return SHELL;
    }
    if (NOTIFY_TOOL_NAME.equals(toolName)) {
      return NOTIFY;
    }
    return switch (attributes.sideEffectClass()) {
      case EXTERNAL_NOTIFY -> NOTIFY;
      case WRITE -> FILE_WRITE;
      default -> UNKNOWN;
    };
  }

  /**
   * 由 021 的工具执行属性推导副作用类别（不看工具名）。
   *
   * <p>保留它是为了兼容只看属性的调用方；**恢复核对必须用 {@link #of(String,
   * com.sableos.core.tool.ToolExecutionAttributes)}**，否则 {@code shell} 会被误判成 {@link #FILE_WRITE}。
   *
   * @param attributes 工具执行属性；null 时按 {@link #UNKNOWN}
   * @return 对应副作用类别
   */
  public static ToolActionSideEffect fromAttributes(
      com.sableos.core.tool.ToolExecutionAttributes attributes) {
    return of(null, attributes);
  }

  /**
   * 解析持久化值；未知值返回 {@link #UNKNOWN}。
   *
   * @param raw 数据库中读到的字符串
   * @return 匹配的枚举值或 {@link #UNKNOWN}
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：入参只与固定的枚举常量名比较，大小写折叠显式指定 Locale.ROOT，不参与任何安全判定；"
              + "库内写入的值一律是本枚举的 name()，不存在 Unicode 混淆空间。撤销条件：把该解析用于用户可控的标识符。")
  public static ToolActionSideEffect fromDb(String raw) {
    if (raw == null || raw.isBlank()) {
      return UNKNOWN;
    }
    for (ToolActionSideEffect value : values()) {
      if (value.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
        return value;
      }
    }
    return UNKNOWN;
  }
}
