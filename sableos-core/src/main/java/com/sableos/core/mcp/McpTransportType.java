package com.sableos.core.mcp;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Locale;

/** MCP 传输类型（028）。 */
public enum McpTransportType {
  STDIO,
  STREAMABLE_HTTP;

  private static final String STDIO_VALUE = "stdio";
  private static final String STREAMABLE_HTTP_VALUE = "streamable_http";
  private static final String STREAMABLE_HTTP_DASH_VALUE = "streamable-http";

  /** 配置文件 / API 中的小写写法。 */
  public String configValue() {
    return this == STDIO ? STDIO_VALUE : STREAMABLE_HTTP_VALUE;
  }

  /**
   * 宽松解析：兼容 {@code stdio} / {@code streamable_http} / {@code streamable-http} / 大写。
   *
   * <p>{@code toLowerCase(Locale.ROOT)} 只用于匹配两个 ASCII 常量，不承担安全判定。SpotBugs {@code IMPROPER_UNICODE}
   * 属误判。
   */
  @SuppressFBWarnings(
      value = "IMPROPER_UNICODE",
      justification =
          "确认误报：仅把输入小写后与 stdio / streamable_http 两个 ASCII 字面量比较，不用于权限或路径判定；"
              + "未知输入直接抛 IllegalArgumentException。撤销条件：改用归一化结果做权限比较。")
  public static McpTransportType parse(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("MCP transport 不能为空");
    }
    String normalized = raw.trim().toLowerCase(Locale.ROOT);
    if (STDIO_VALUE.equals(normalized)) {
      return STDIO;
    }
    if (STREAMABLE_HTTP_VALUE.equals(normalized) || STREAMABLE_HTTP_DASH_VALUE.equals(normalized)) {
      return STREAMABLE_HTTP;
    }
    throw new IllegalArgumentException("不支持的 MCP transport: " + raw);
  }
}
