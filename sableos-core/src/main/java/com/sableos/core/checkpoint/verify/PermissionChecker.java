package com.sableos.core.checkpoint.verify;

import com.sableos.core.checkpoint.CheckpointPayload;
import com.sableos.core.checkpoint.ToolActionOutcome;
import com.sableos.core.checkpoint.ToolActionSideEffect;
import com.sableos.core.checkpoint.ToolActionState;
import com.sableos.core.profile.Profile;
import com.sableos.core.tool.ToolAuthorizationService;
import com.sableos.core.tool.ToolGrant;

/**
 * 当前权限是否仍允许原任务的工具（058 检查 2）。
 *
 * <p>逐个比对快照里出现过的工具：当前 Profile 是否还声明、运行授权是否还包含、工具是否仍可用，以及写 / 通知 / 命令类目标的
 * 沙箱白名单是否仍然覆盖。撤权属于最常见的中断后现场变化——放过去会让恢复在第一步就撞上 {@code [DENIED:...]}，白跑一轮预算。
 */
public final class PermissionChecker implements VerificationChecker {

  private final ToolAuthorizationService authorizationService;
  private final ResumeTargetGuard targetGuard;

  public PermissionChecker(
      ToolAuthorizationService authorizationService, ResumeTargetGuard targetGuard) {
    this.authorizationService = authorizationService;
    this.targetGuard = targetGuard == null ? ResumeTargetGuard.ALLOW_ALL : targetGuard;
  }

  @Override
  public String name() {
    return "权限与工具可用性";
  }

  @Override
  public CheckOutcome check(VerificationFacts facts) {
    if (authorizationService == null) {
      return CheckOutcome.skipped("本次装配没有工具授权服务，无法核对执行权");
    }
    Profile profile = facts.profile();
    if (profile == null) {
      return CheckOutcome.blocked(
          ResumeReasonCodes.PERMISSION_REVOKED,
          "当前找不到原任务使用的 Agent，无法确认执行权",
          "恢复无法继续，原任务的工具可能已不可用",
          "确认 Agent 仍在注册表中；如已删除，请在原会话发起新一轮对话");
    }
    CheckpointPayload payload = facts.resume() == null ? null : facts.resume().payload();
    if (payload == null) {
      // 载荷不可解析已由快照完整性检查拦下；这里无事可做。
      return CheckOutcome.ok();
    }
    ToolGrant grant = facts.grant() == null ? ToolGrant.fromProfile(profile) : facts.grant();
    boolean requiresGrant = requiresExecutionGrant(payload);
    if (requiresGrant) {
      CheckOutcome grantOutcome = checkGrant(profile, grant, payload);
      if (!grantOutcome.passed()) {
        return grantOutcome;
      }
      if (!targetsStillAllowed(payload)) {
        return CheckOutcome.blocked(
            ResumeReasonCodes.PERMISSION_REVOKED,
            "原任务的目标已不在沙箱白名单内",
            "恢复后对同一路径 / 命令 / 地址的调用会被拒绝",
            "核对沙箱白名单是否仍覆盖原任务的目标；确认后重新发起恢复");
      }
    }
    return CheckOutcome.ok();
  }

  /**
   * 是否还需要执行权。
   *
   * <p>纯只读且已确认的调用恢复时不会重放，不需要授权；只有在结果未知（恢复后模型可能重试）或仍待执行时才核对。
   */
  private static boolean requiresExecutionGrant(CheckpointPayload payload) {
    for (ToolActionState action : payload.toolActions()) {
      if (action.toolName() == null) {
        continue;
      }
      boolean pending =
          payload.pendingToolCalls().stream()
              .anyMatch(call -> action.toolName().equals(call.toolName()));
      if (action.outcome() == ToolActionOutcome.UNKNOWN || pending) {
        return true;
      }
    }
    return false;
  }

  private CheckOutcome checkGrant(Profile profile, ToolGrant grant, CheckpointPayload payload) {
    for (ToolActionState action : payload.toolActions()) {
      String toolName = action.toolName();
      if (toolName == null) {
        continue;
      }
      boolean pending =
          payload.pendingToolCalls().stream().anyMatch(call -> toolName.equals(call.toolName()));
      if (action.outcome() != ToolActionOutcome.UNKNOWN && !pending) {
        continue;
      }
      if (!authorizationService.authorizeExecution(profile, grant, toolName).allowed()) {
        return CheckOutcome.blocked(
            ResumeReasonCodes.PERMISSION_REVOKED,
            "当前权限已不允许原任务的工具：" + safe(toolName),
            "恢复后该工具的调用会被拒绝，原任务无法按原计划继续",
            "确认该工具仍在 Agent 声明与本次运行授权内，且依赖服务可用；恢复前请不要重试该调用");
      }
    }
    return CheckOutcome.ok();
  }

  /** 写 / 通知 / 命令类待执行调用的目标是否仍在沙箱白名单内。 */
  private boolean targetsStillAllowed(CheckpointPayload payload) {
    for (CheckpointPayload.PendingToolCall pending : payload.pendingToolCalls()) {
      String summary = pending.argumentsSummary();
      ToolActionSideEffect effect = effectOf(payload, pending.toolCallId(), pending.toolName());
      if (effect == ToolActionSideEffect.FILE_WRITE) {
        String path = MinimizedArgs.path(summary);
        if (path != null && !targetGuard.allowsFileWrite(path)) {
          return false;
        }
        continue;
      }
      if (effect == ToolActionSideEffect.SHELL) {
        if (!targetGuard.allowsShell(
            MinimizedArgs.executable(summary), MinimizedArgs.arguments(summary))) {
          return false;
        }
        continue;
      }
      if (effect == ToolActionSideEffect.NOTIFY) {
        String url = MinimizedArgs.url(summary);
        if (url != null && !targetGuard.allowsHttp(url)) {
          return false;
        }
      }
    }
    return true;
  }

  private static ToolActionSideEffect effectOf(
      CheckpointPayload payload, String toolCallId, String toolName) {
    for (ToolActionState action : payload.toolActions()) {
      if (toolCallId != null && toolCallId.equals(action.toolCallId())) {
        return action.sideEffect();
      }
    }
    return ToolActionSideEffect.of(toolName, null);
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
