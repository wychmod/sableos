package com.sableos.core.preflight;

/**
 * 试跑报告正文快照。
 *
 * @param text 脱敏并截断后的正文；没有可用内容时为 null
 * @param truncated 是否发生过截断
 */
public record PreflightPreview(String text, boolean truncated) {

  /** 空正文。 */
  public static final PreflightPreview EMPTY = new PreflightPreview(null, false);
}
