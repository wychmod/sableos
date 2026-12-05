package com.sableos.web.api.dto;

import java.util.List;

/**
 * 按运行聚合的变更预览响应（025）。只读：零磁盘修改、零状态变更。
 *
 * @param runId 运行标识
 * @param sessionId 会话标识
 * @param confirmedChanges 已确认归属的变更
 * @param uncoveredNotices 未确认归属的 Shell / 外部变更提示
 * @param rollbackableCount 可安全回退条数
 * @param conflictedCount 磁盘已被外部修改的条数
 * @param uncoveredCount 未覆盖提示条数
 */
public record FileChangePreviewView(
    String runId,
    String sessionId,
    List<FileChangePreviewItemView> confirmedChanges,
    List<UncoveredChangeNoticeView> uncoveredNotices,
    int rollbackableCount,
    int conflictedCount,
    int uncoveredCount) {

  public FileChangePreviewView {
    confirmedChanges = List.copyOf(confirmedChanges);
    uncoveredNotices = List.copyOf(uncoveredNotices);
  }
}
