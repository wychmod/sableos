package com.sableos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/**
 * 工具审计分页切片（审计查询 P1）。
 *
 * @param items 本页工具审计，按 {@code id} 倒序
 * @param hasMore 是否还有更早的记录
 * @param nextCursor 下一页游标；仅 {@code hasMore} 为真时非空，作为下一次请求的 {@code toolBefore}
 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "列表由调用方传入后只读展示，记录不修改其中元素。")
public record ToolAuditSliceView(
    List<ToolInvocationAuditView> items, boolean hasMore, Long nextCursor) {

  public ToolAuditSliceView {
    items = items == null ? List.of() : List.copyOf(items);
  }
}
