package com.sableos.core.filechange;

import java.util.List;

/**
 * 409 — 任务工作区存在其他活动引用或未提交改动，拒绝无确认清理（025 / FR-006）。
 *
 * <p>message 固定话术；明细清单随响应 {@code data} 返回，零删除。
 */
public class WorkspaceCleanupBlockedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 其他运行 / 工单仍绑定该工作区。 */
  public static final String ACTIVE_REFERENCES_EXIST = "ACTIVE_REFERENCES_EXIST";

  /** 存在未提交改动或未合入提交，且未显式传 {@code force=true}。 */
  public static final String UNCOMMITTED_CHANGES_EXIST = "UNCOMMITTED_CHANGES_EXIST";

  private final String workspaceId;
  private final String reasonCode;
  private final transient WorkspaceCleanupResult result;

  public WorkspaceCleanupBlockedException(
      String workspaceId, String reasonCode, WorkspaceCleanupResult result) {
    super("任务工作区存在活动引用或未提交改动，已阻止清理");
    this.workspaceId = workspaceId;
    this.reasonCode = reasonCode;
    this.result = result;
  }

  public String workspaceId() {
    return workspaceId;
  }

  public String reasonCode() {
    return reasonCode;
  }

  /** 阻断明细（引用 ID / 脏文件清单 / 未合入提交数）。 */
  public WorkspaceCleanupResult result() {
    return result;
  }

  /** 阻断原因码集合。 */
  public static List<String> reasonCodes() {
    return List.of(ACTIVE_REFERENCES_EXIST, UNCOMMITTED_CHANGES_EXIST);
  }
}
