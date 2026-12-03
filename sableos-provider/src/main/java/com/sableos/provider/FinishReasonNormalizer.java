package com.sableos.provider;

import com.sableos.core.provider.FinishReason;

/** 跨协议 {@code finish_reason} 归一化器（020 research D-06）。 */
public final class FinishReasonNormalizer {

  private static final String NULL_LITERAL = "null";

  private FinishReasonNormalizer() {}

  /**
   * 归一化上游终止原因。
   *
   * @param raw 上游原始字符串（可为 null / 空白）
   * @param hasToolCalls 响应是否携带工具调用
   * @return 归一化枚举，恒非 null
   */
  public static FinishReason normalize(String raw, boolean hasToolCalls) {
    FinishReason recognized = recognized(raw);
    if (recognized != null) {
      return recognized;
    }
    return hasToolCalls ? FinishReason.TOOL_CALLS : FinishReason.UNKNOWN;
  }

  /** 上游 finish_reason 是 ASCII 枚举串：逐字符小写，不走 Unicode 大小写映射（避免 IMPROPER_UNICODE）。 */
  private static String asciiLower(String value) {
    StringBuilder lowered = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      lowered.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
    }
    return lowered.toString();
  }

  private static FinishReason recognized(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = asciiLower(raw.trim());
    if (NULL_LITERAL.equals(value)) {
      return null;
    }
    return switch (value) {
      case "stop", "end_turn", "stop_sequence" -> FinishReason.STOP;
      case "tool_calls", "tool_call", "tool_use", "function_call" -> FinishReason.TOOL_CALLS;
      case "length", "max_tokens", "max_output_tokens" -> FinishReason.LENGTH;
      case "content_filter", "safety", "recitation" -> FinishReason.CONTENT_FILTER;
      case "error", "failed" -> FinishReason.ERROR;
      default -> null;
    };
  }
}
