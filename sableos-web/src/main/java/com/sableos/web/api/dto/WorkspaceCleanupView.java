package com.sableos.web.api.dto;

import java.util.List;

/**
 * 任务工作区清理结果 / 阻断明细（025）。
 *
 * @param workspaceId 工作区标识
 * @param status 处置后的状态
 * @param cleaned 是否已物理清理
 * @param activeReferenceIds 仍绑定该工作区的其他活动运行 / 工单 ID
 * @param uncommittedFiles 未提交改动清单
 * @param unmergedCommitCount 未合入提交数
 * @param detail 说明码
 */
public record WorkspaceCleanupView(
    String workspaceId,
    String status,
    boolean cleaned,
    List<String> activeReferenceIds,
    List<String> uncommittedFiles,
    int unmergedCommitCount,
    String detail) {

  public WorkspaceCleanupView {
    activeReferenceIds = List.copyOf(activeReferenceIds);
    uncommittedFiles = List.copyOf(uncommittedFiles);
  }
}
