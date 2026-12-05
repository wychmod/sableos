package com.sableos.web.api.dto;

import java.util.List;

/**
 * 会话任务清单视图（024）。
 *
 * @param sessionId 会话标识
 * @param items 清单条目（与 {@code todo_write} 的条目结构一致）；从未写入或已清空时为空数组
 */
public record SessionTodoView(String sessionId, List<TodoItemView> items) {

  public SessionTodoView {
    items = (items == null) ? List.of() : List.copyOf(items);
  }

  /**
   * 单条待办。
   *
   * @param content 任务描述
   * @param status {@code pending} | {@code in_progress} | {@code completed}
   * @param activeForm 进行中时的展示文案，可空
   */
  public record TodoItemView(String content, String status, String activeForm) {}
}
