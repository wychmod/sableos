package com.sableos.core.preflight;

/**
 * 报告中的数据来源视图。
 *
 * @param toolCallId 取得数据的工具调用标识
 * @param source 来源名称（配置标签或安全摘要，不含真实地址）
 * @param status 读取状态
 */
public record SourceView(String toolCallId, String source, SourceStatus status) {

  public SourceView {
    status = status == null ? SourceStatus.FAILED : status;
  }
}
