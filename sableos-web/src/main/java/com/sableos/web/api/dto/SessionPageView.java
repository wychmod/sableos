package com.sableos.web.api.dto;

import java.util.List;

/**
 * 会话搜索分页视图（026）：与既有 {@code GET /api/v1/sessions} 的数组形状并存，专用于 {@code GET /api/v1/sessions/search}。
 *
 * @param items 当前页摘要
 * @param nextCursor 仅当 {@code hasMore} 时非空
 * @param hasMore 是否存在下一页
 * @param limit 本次查询生效的单页条数
 */
public record SessionPageView(
    List<SessionSummaryView> items, String nextCursor, boolean hasMore, int limit) {

  public SessionPageView {
    items = (items == null) ? List.of() : List.copyOf(items);
  }
}
