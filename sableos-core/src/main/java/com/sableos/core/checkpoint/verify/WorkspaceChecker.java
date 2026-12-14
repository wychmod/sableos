package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceStatus;

/**
 * 任务工作区现场（058 检查 4）。
 *
 * <p>快照记录了 {@code workspaceId} 时，工作区必须仍存在且处于 {@code ACTIVE}：工作区被清理后再接着跑，文件会落到错误的目录，
 * 或者直接因为边界校验失败而中断。归属（owner / runId）必须一致——不能拿别人的工作区继续写。
 *
 * <p>快照没有记录工作区（025 未启用或本次运行未绑定）时无事可做，按通过处理。
 */
public final class WorkspaceChecker implements VerificationChecker {

  @Override
  public String name() {
    return "任务工作区";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    CheckpointPayload payload = facts.resume() == null ? null : facts.resume().payload();
    String workspaceId = payload == null ? null : payload.workspaceId();
    if (workspaceId == null || workspaceId.isBlank()) {
      return CheckOutcome.ok();
    }
    if (!facts.workspaceResolved()) {
      return CheckOutcome.skipped("本次装配没有工作区读取口，未核对任务工作区");
    }
    TaskWorkspace workspace = facts.workspace();
    if (workspace == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKSPACE_MISSING,
          "快照绑定的任务工作区已不存在",
          "恢复后文件会落到错误的目录，或直接因边界校验失败中断",
          "确认工作区是否已被清理；如已清理，请重新分配任务工作区后发起新一轮对话");
    }
    if (workspace.status() != TaskWorkspaceStatus.ACTIVE) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKSPACE_MISSING,
          "快照绑定的任务工作区已不再活动",
          "恢复后文件写入会被工作区边界拒绝",
          "确认工作区状态；如已清理，请重新分配任务工作区后发起新一轮对话");
    }
    String expectedOwner = ownerOf(facts);
    if (expectedOwner != null
        && workspace.ownerPrincipalId() != null
        && !expectedOwner.equals(workspace.ownerPrincipalId())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKSPACE_MISSING,
          "任务工作区的归属与原运行不一致",
          "恢复会把文件写到另一个主体拥有的目录",
          "确认工作区归属；如归属已变更，请重新分配任务工作区");
    }
    String expectedRunId = facts.runId();
    if (expectedRunId != null
        && workspace.runId() != null
        && !expectedRunId.equals(workspace.runId())) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.WORKSPACE_MISSING,
          "任务工作区绑定的运行与原运行不一致",
          "恢复会把文件写到另一次运行的目录",
          "确认工作区绑定关系；如已变更，请重新分配任务工作区");
    }
    return CheckOutcome.ok();
  }

  private static String ownerOf(VerificationFacts facts) {
    return facts.record() == null ? null : facts.record().ownerPrincipalId();
  }
}
