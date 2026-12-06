package com.sableos.core.hook;

import java.util.List;

/**
 * {@code PRE_TOOL} 聚合裁决结果。
 *
 * @param allowed 是否允许继续（只有全部命中规则明确 ALLOW 才为真）
 * @param denialReason 拒绝原因（允许时为 null）
 * @param blockedByHookId 触发阻断的规则 ID（允许时为 null）
 * @param blockStatus 触发阻断的状态（允许时为 null）
 * @param executions 已执行规则的结果（按执行顺序）
 */
public record PreToolHookOutcome(
    boolean allowed,
    String denialReason,
    String blockedByHookId,
    HookExecutionStatus blockStatus,
    List<HookExecutionResult> executions) {

  public PreToolHookOutcome {
    executions = (executions == null) ? List.of() : List.copyOf(executions);
  }

  /** 允许继续。 */
  public static PreToolHookOutcome allow(List<HookExecutionResult> executions) {
    return new PreToolHookOutcome(true, null, null, null, executions);
  }

  /** 拒绝执行。 */
  public static PreToolHookOutcome deny(
      String hookId,
      HookExecutionStatus status,
      String reason,
      List<HookExecutionResult> executions) {
    return new PreToolHookOutcome(false, reason, hookId, status, executions);
  }
}
