package com.sableos.web.api.dto;

import java.util.List;

/**
 * 回退请求体（025）。{@code changeIds} 为空表示该运行下全部 {@code CONFIRMED} 变更。
 *
 * @param changeIds 要回退的变更 ID 列表；为空 / 缺省表示全部
 */
public record RollbackRequest(List<String> changeIds) {

  public RollbackRequest {
    changeIds = changeIds == null ? List.of() : List.copyOf(changeIds);
  }
}
