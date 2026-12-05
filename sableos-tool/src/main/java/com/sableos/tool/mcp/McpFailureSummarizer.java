package com.sableos.tool.mcp;

import com.sableos.core.mcp.McpServerStatus;
import com.sableos.core.security.SensitiveDataSanitizer;

/**
 * MCP 连接失败的归类与净化（028）。
 *
 * <p>只产出「可诊断但零泄露」的摘要：先按异常链归类为固定话术，再过 {@link SensitiveDataSanitizer} 脱敏， 最后压成单行并截断到 240 字符。原始异常消息
 * <b>绝不</b>直接进入返回值（远端 401 响应体常回显 Authorization 头）。
 */
public final class McpFailureSummarizer {

  private static final int MAX_SUMMARY_LENGTH = 240;

  private final SensitiveDataSanitizer sanitizer;

  public McpFailureSummarizer(SensitiveDataSanitizer sanitizer) {
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
  }

  /**
   * 归类一次连接 / 调用失败。
   *
   * @param error 原始异常
   * @return 净化截断后的摘要
   */
  public String summarize(Throwable error) {
    String category = categorize(error);
    return sanitize(category);
  }

  /** 依据异常链与消息里的状态码给出固定话术。 */
  static String categorize(Throwable error) {
    Throwable current = error;
    int guard = 0;
    while (current != null && guard++ < MAX_DEPTH) {
      String message = current.getMessage() == null ? "" : current.getMessage();
      String lower = message.toLowerCase(java.util.Locale.ROOT);
      String simple = current.getClass().getSimpleName();
      if (lower.contains("401") || lower.contains("unauthorized")) {
        return "远端 MCP 认证失败（HTTP 401）";
      }
      if (lower.contains("403") || lower.contains("forbidden")) {
        return "远端 MCP 拒绝访问（HTTP 403）";
      }
      if (lower.contains("timed out") || lower.contains("timeout")) {
        return "远端 MCP 连接超时";
      }
      if (lower.contains("certificate") || lower.contains("ssl") || lower.contains("tls")) {
        return "远端 MCP TLS 证书校验失败";
      }
      if (simple.contains("UnknownHost")) {
        return "远端 MCP 域名解析失败";
      }
      if (simple.contains("Connect")) {
        return "远端 MCP 连接被拒";
      }
      if (lower.contains("sandbox") || lower.contains("白名单") || lower.contains("not allowed")) {
        return "远端 MCP 域名不在允许连接范围";
      }
      current = current.getCause();
    }
    return "远端 MCP 连接或协议错误";
  }

  private String sanitize(String summary) {
    String text = sanitizer.sanitize(summary).text();
    text = text.replaceAll("[\r\n]", "_").strip();
    return text.length() > MAX_SUMMARY_LENGTH ? text.substring(0, MAX_SUMMARY_LENGTH) : text;
  }

  /** 异常链遍历深度上限（防异常成环）。 */
  private static final int MAX_DEPTH = 8;

  /** 便捷：给出状态枚举（失败一律 UNREACHABLE）。 */
  static McpServerStatus statusOfFailure() {
    return McpServerStatus.UNREACHABLE;
  }
}
