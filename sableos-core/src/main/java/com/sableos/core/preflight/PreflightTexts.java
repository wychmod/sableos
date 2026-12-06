package com.sableos.core.preflight;

import java.nio.charset.StandardCharsets;

/** 试跑报告正文的容量与净化工具（{@code contracts/preflight-api.md} §2：按 UTF-8 至多 32 KiB，按字符边界截断）。 */
public final class PreflightTexts {

  /** 报告正文上限：32 KiB。 */
  public static final int PREVIEW_MAX_BYTES = 32 * 1024;

  /** 单条步骤摘要上限。 */
  public static final int STEP_SUMMARY_MAX_CHARS = 240;

  private PreflightTexts() {}

  /**
   * 按 UTF-8 字节上限截断，绝不切裂字符。
   *
   * @param text 原文
   * @param maxBytes 字节上限
   * @return 截断结果；{@code truncated} 表示是否真的截断过
   */
  public static Truncated truncateUtf8(String text, int maxBytes) {
    if (text == null || text.isEmpty()) {
      return new Truncated(null, false);
    }
    if (maxBytes <= 0 || text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
      return new Truncated(text, false);
    }
    int length = text.length();
    int bytes = 0;
    int index = 0;
    while (index < length) {
      int codePoint = text.codePointAt(index);
      int size = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
      if (bytes + size > maxBytes) {
        break;
      }
      bytes += size;
      index += Character.charCount(codePoint);
    }
    return new Truncated(text.substring(0, index), true);
  }

  /** 压到单条摘要字符上限。 */
  public static String truncateSummary(String text) {
    if (text == null) {
      return null;
    }
    return text.length() <= STEP_SUMMARY_MAX_CHARS
        ? text
        : text.substring(0, STEP_SUMMARY_MAX_CHARS);
  }

  /** 截断结果。 */
  public record Truncated(String text, boolean truncated) {}
}
