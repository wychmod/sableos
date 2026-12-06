package com.sableos.core.preflight;

import java.util.List;

/**
 * V18 扩展行里的安全明细：只存数据来源与计划渠道摘要及截断标志，不重复保存模型、工具与 Hook 审计。
 *
 * @param sources 数据来源摘要
 * @param plannedChannels 计划通知渠道摘要
 * @param stepsTruncated 步骤是否曾超过报告上限
 */
public record PreflightDetails(
    List<SourceView> sources, List<PlannedChannelView> plannedChannels, boolean stepsTruncated) {

  /** 空明细。 */
  public static final PreflightDetails EMPTY = new PreflightDetails(List.of(), List.of(), false);

  public PreflightDetails {
    sources = (sources == null) ? List.of() : List.copyOf(sources);
    plannedChannels = (plannedChannels == null) ? List.of() : List.copyOf(plannedChannels);
  }

  /** 是否没有任何可展示内容。 */
  public boolean isEmpty() {
    return sources.isEmpty() && plannedChannels.isEmpty() && !stepsTruncated;
  }
}
