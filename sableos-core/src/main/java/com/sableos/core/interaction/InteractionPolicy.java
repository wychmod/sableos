package com.sableos.core.interaction;

import java.time.Duration;
import java.util.Set;

/** 交互策略：需审批工具、允许审批角色与目标漂移重审开关。 */
public record InteractionPolicy(
    Set<String> approvalRequiredTools, Set<String> approverRoles, boolean repromptOnTargetDrift) {

  public InteractionPolicy {
    approvalRequiredTools =
        (approvalRequiredTools == null) ? Set.of() : Set.copyOf(approvalRequiredTools);
    approverRoles = (approverRoles == null) ? Set.of() : Set.copyOf(approverRoles);
  }

  /** 默认策略：与契约一致的工具清单、APPROVER/ADMIN 角色、目标漂移重审。 */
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

  public Duration defaultWaitTimeout() {
    return Duration.ofMinutes(15);
  }
}
