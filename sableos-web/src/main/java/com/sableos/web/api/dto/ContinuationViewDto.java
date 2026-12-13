package com.sableos.web.api.dto;

import com.sableos.core.delegation.DelegationContinuationIndex;
import java.time.Instant;

/**
 * 054：可续派子会话的只读视图。只含引用、状态与脱敏摘要，不含子会话原始历史。
 *
 * @param workOrderId 最近一张可续派工单编号（续派时作为来源工单）
 * @param childSessionId 原子子会话标识
 * @param status 工单状态
 * @param finishedAt 完成时间（ISO-8601）
 * @param summary 脱敏摘要的截断副本
 * @param continuationCount 该子会话已累计的工单数（含首次）
 */
public record ContinuationViewDto(
    String workOrderId,
    String childSessionId,
    String status,
    String finishedAt,
    String summary,
    int continuationCount) {

  public static ContinuationViewDto from(DelegationContinuationIndex.ContinuationView view) {
    return new ContinuationViewDto(
        view.workOrderId(),
        view.childSessionId(),
        view.status(),
        text(view.finishedAt()),
        view.summary(),
        view.continuationCount());
  }

  private static String text(Instant instant) {
    return instant == null ? null : instant.toString();
  }
}
