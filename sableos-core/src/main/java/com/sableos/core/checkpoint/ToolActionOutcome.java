package com.sableos.core.checkpoint;

/**
 * 单次工具调用的结果确认度（057 FR-003、FR-012）。
 *
 * <p>判据是「我们是否拿到了工具的返回值」：拿到即 {@link #CONFIRMED}，无论工具本身成功还是失败——失败同样是一个确定结论（没有再执行一次的
 * 必要，重试会让「可能已生效」变成「确定生效两次」）。只有「已经派发出去但进程没等到结果」才是 {@link #UNKNOWN}。
 */
public enum ToolActionOutcome {

  /** 已有确定结果：恢复时不重放（工具成功与失败都算确定）。 */
  CONFIRMED,

  /** 已经开始但无法确认结果：恢复前必须核对（058）。 */
  UNKNOWN;

  /**
   * 解析持久化值；未知值按 {@link #UNKNOWN} 处理（fail-safe：宁可多核对，不可少核对）。
   *
   * @param raw 数据库中读到的字符串
   * @return 匹配的枚举值或 {@link #UNKNOWN}
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：入参只与固定的枚举常量名比较，大小写折叠显式指定 Locale.ROOT，不参与任何安全判定；"
              + "库内写入的值一律是本枚举的 name()，不存在 Unicode 混淆空间。撤销条件：把该解析用于用户可控的标识符。")
  public static ToolActionOutcome fromDb(String raw) {
    if (raw == null || raw.isBlank()) {
      return UNKNOWN;
    }
    for (ToolActionOutcome value : values()) {
      if (value.name().equals(raw.trim().toUpperCase(java.util.Locale.ROOT))) {
        return value;
      }
    }
    return UNKNOWN;
  }
}
