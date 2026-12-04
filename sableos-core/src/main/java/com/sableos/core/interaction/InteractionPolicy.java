package com.sableos.core.interaction;

import java.time.Duration;
import java.util.Set;

/** 交互策略：需审批工具、允许审批角色、目标漂移重审，以及等待期限上下限。 */
public record InteractionPolicy(
    Set<String> approvalRequiredTools,
    Set<String> approverRoles,
    boolean repromptOnTargetDrift,
    Duration defaultWaitTimeout,
    Duration maxWaitTimeout) {

  private static final Duration DEFAULT_WAIT = Duration.ofMinutes(15);
  private static final Duration DEFAULT_MAX_WAIT = Duration.ofHours(24);

  /**
   * 兼容既有三参构造：等待期限用契约默认值（15 分钟 / 24 小时）。
   *
   * @param approvalRequiredTools 需审批才执行的工具名
   * @param approverRoles 允许审批的角色
   * @param repromptOnTargetDrift 目标漂移时是否重发审批
   */
  public InteractionPolicy(
      Set<String> approvalRequiredTools, Set<String> approverRoles, boolean repromptOnTargetDrift) {
    this(
        approvalRequiredTools,
        approverRoles,
        repromptOnTargetDrift,
        DEFAULT_WAIT,
        DEFAULT_MAX_WAIT);
  }

  public InteractionPolicy {
    approvalRequiredTools =
        (approvalRequiredTools == null) ? Set.of() : Set.copyOf(approvalRequiredTools);
    approverRoles = (approverRoles == null) ? Set.of() : Set.copyOf(approverRoles);
    if (defaultWaitTimeout == null
        || defaultWaitTimeout.isZero()
        || defaultWaitTimeout.isNegative()) {
      defaultWaitTimeout = DEFAULT_WAIT;
    }
    if (maxWaitTimeout == null || maxWaitTimeout.isZero() || maxWaitTimeout.isNegative()) {
      maxWaitTimeout = DEFAULT_MAX_WAIT;
    }
    if (defaultWaitTimeout.compareTo(maxWaitTimeout) > 0) {
      defaultWaitTimeout = maxWaitTimeout;
    }
  }

  /** 默认策略：与契约一致的工具清单、APPROVER/ADMIN 角色、目标漂移重审、15 分钟等待。 */
  public static InteractionPolicy defaults() {
    return new InteractionPolicy(
        Set.of(
            "notify", "shell", "shell_exec", "write_file", "edit_file", "multi_edit", "http_post"),
        Set.of("APPROVER", "ADMIN"),
        true);
  }

  public boolean requiresApproval(String toolName) {
    return toolName != null && approvalRequiredTools.contains(toolName);
  }
}
