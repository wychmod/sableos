package com.sableos.core.filechange;

import java.util.List;

/**
 * 任务工作区清理核查与处置结果（025）。
 *
 * @param workspaceId 工作区标识
 * @param status 处置后的状态
 * @param cleaned 是否已物理清理
 * @param activeReferenceIds 仍绑定该工作区的其他活动运行 / 工单 ID
 * @param uncommittedFiles 未提交改动清单（{@code git status --porcelain} 行）
 * @param unmergedCommitCount 未合入提交数
 * @param detail 可追溯说明码（如 {@code ACTIVE_REFERENCES_EXIST} / {@code UNCOMMITTED_CHANGES_EXIST}）
 */
public record WorkspaceCleanupResult(
    String workspaceId,
    TaskWorkspaceStatus status,
    boolean cleaned,
    List<String> activeReferenceIds,
    List<String> uncommittedFiles,
    int unmergedCommitCount,
    String detail) {

  public WorkspaceCleanupResult {
    activeReferenceIds = List.copyOf(activeReferenceIds);
    uncommittedFiles = List.copyOf(uncommittedFiles);
  }
}
