package com.sableos.core.filechange;

import java.util.List;

/**
 * 按运行聚合的变更预览与回退覆盖范围（025）。只读：零磁盘修改、零状态变更。
 *
 * @param runId 运行标识
 * @param sessionId 会话标识
 * @param confirmedChanges 已确认归属的变更（按 {@code changeSeq} 升序）
 * @param uncoveredNotices 未确认归属的 Shell / 外部变更提示
 * @param rollbackableCount 可安全回退条数
 * @param conflictedCount 磁盘已被外部修改、只能保留冲突的条数
 * @param uncoveredCount 未覆盖提示条数
 */
public record FileChangePreview(
    String runId,
    String sessionId,
    List<FileChangePreviewItem> confirmedChanges,
    List<UncoveredChangeNotice> uncoveredNotices,
    int rollbackableCount,
    int conflictedCount,
    int uncoveredCount) {

  public FileChangePreview {
    confirmedChanges = List.copyOf(confirmedChanges);
    uncoveredNotices = List.copyOf(uncoveredNotices);
  }
}
