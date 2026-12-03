package com.sableos.core.session;

import java.util.List;

/**
 * 会话搜索分页结果（026）。
 *
 * @param items 当前页摘要，按 {@code (lastActiveAt DESC, id DESC)} 严格有序
 * @param nextCursor 仅当 {@code hasMore} 为真时非空
 * @param hasMore 是否存在下一页
 * @param limit 本次查询生效的单页条数
 */
public record SessionPage(
    List<SessionListItem> items, String nextCursor, boolean hasMore, int limit) {

  public SessionPage {
    items = (items == null) ? List.of() : List.copyOf(items);
  }
}
