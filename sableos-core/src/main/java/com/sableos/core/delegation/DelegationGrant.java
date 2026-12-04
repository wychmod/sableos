package com.sableos.core.delegation;

import java.util.Set;

/**
 * 一次委派的授权快照（FR-005）：三方交集的结果与只读硬过滤标记。
 *
 * @param parentProfileName 父 Agent 名
 * @param targetProfileName 目标 Agent 名
 * @param parentDelegatableTools 父方获准委派的工具池
 * @param targetProfileTools 目标 Profile 声明的工具池
 * @param requestedTools 本次工单显式请求的工具
 * @param effectiveTools 实际生效的交集结果（已剥离再委派能力并按只读硬过滤）
 * @param allowedDataFields 允许透传的任务数据字段（跨 Agent 时生效）
 * @param readOnlyEnforced 是否施加了 v1 只读硬过滤
 * @param interactionAllowed 子运行是否可发起 022 提问 / 审批
 * @param workspaceId 025 任务工作区（v1 只读恒为 null）
 */
public record DelegationGrant(
    String parentProfileName,
    String targetProfileName,
    Set<String> parentDelegatableTools,
    Set<String> targetProfileTools,
    Set<String> requestedTools,
    Set<String> effectiveTools,
    Set<String> allowedDataFields,
    boolean readOnlyEnforced,
    boolean interactionAllowed,
    String workspaceId) {

  public DelegationGrant {
    parentDelegatableTools =
        (parentDelegatableTools == null) ? Set.of() : Set.copyOf(parentDelegatableTools);
    targetProfileTools = (targetProfileTools == null) ? Set.of() : Set.copyOf(targetProfileTools);
    requestedTools = (requestedTools == null) ? Set.of() : Set.copyOf(requestedTools);
    effectiveTools = (effectiveTools == null) ? Set.of() : Set.copyOf(effectiveTools);
    allowedDataFields = (allowedDataFields == null) ? Set.of() : Set.copyOf(allowedDataFields);
  }
}
