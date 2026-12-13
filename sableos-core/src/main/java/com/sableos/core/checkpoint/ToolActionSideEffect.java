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

  /**
   * 由 021 的工具执行属性推导副作用类别。
   *
   * <p>只读 → {@link #NONE}；{@code EXTERNAL_NOTIFY} → {@link #NOTIFY}；{@code WRITE} → {@link
   * #FILE_WRITE} （文件与会话状态都算，恢复时两者都需核对）；其余（含未声明）→ {@link #UNKNOWN}。
   *
   * @param attributes 工具执行属性；null 时按 {@link #UNKNOWN}
   * @return 对应副作用类别
   */
  public static ToolActionSideEffect fromAttributes(
      com.sableos.core.tool.ToolExecutionAttributes attributes) {
    if (attributes == null) {
      return UNKNOWN;
    }
    if (attributes.readOnly()) {
      return NONE;
    }
    return switch (attributes.sideEffectClass()) {
      case EXTERNAL_NOTIFY -> NOTIFY;
      case WRITE -> FILE_WRITE;
      default -> UNKNOWN;
    };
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
