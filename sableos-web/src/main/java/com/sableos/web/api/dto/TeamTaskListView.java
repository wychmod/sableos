package com.sableos.web.api.dto;

import java.util.List;

/**
 * 范围内共享任务列表视图（024）。
 *
 * @param scopeId 范围标识
 * @param total 条数
 * @param items 任务列表
 */
public record TeamTaskListView(String scopeId, int total, List<TeamTaskView> items) {

  public TeamTaskListView {
    items = (items == null) ? List.of() : List.copyOf(items);
  }
}
