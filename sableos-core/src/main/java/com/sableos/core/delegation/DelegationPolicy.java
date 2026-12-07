package com.sableos.core.delegation;

import com.sableos.core.profile.Profile;
import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolCatalog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 委派策略的纯内存求值（零 IO 依赖，便于确定性单测）：开关、深度与防环、跨 Agent 授权、异步门禁与三方权限交集。
 *
 * <p>三方交集公式（research D-04）：
 *
 * <pre>
 * effective = 父可委派池 ∩ 目标 Profile 声明 ∩ 本次工单请求 ∩ 目录可用 − {delegate_task, query_work_order}
 * </pre>
 *
 * 随后按门禁状态收敛：{@code parallel-write-enabled=false} 时施加 v1 只读硬过滤，仅保留 {@code readOnly &&
 * sideEffectClass == READ_ONLY} 的工具；{@code =true} 时额外放行 {@code sideEffectClass == WRITE}
 * 的工具，<b>但必须已有 025 任务工作区</b>（{@code workspaceId != null}），否则以 {@link
 * DelegationRejectionReason#WRITE_REQUIRES_TASK_WORKSPACE} 拒绝。 有人值守且父方允许交互时两种状态下都额外保留 {@code
 * ask_user}；外发 / 未知副作用工具一律剔除。
 */
public final class DelegationPolicy {

  /** 允许在有人值守工单中透传的交互工具（022）。 */
  public static final String ASK_USER_TOOL = "ask_user";

  private DelegationPolicy() {}

  /** 全局开关与单 Agent 显式授权都要成立，否则没有派工权。 */
  public static void requireEnabled(Profile parent, DelegationSettings settings) {
    if (settings == null || !settings.enabled()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.DELEGATION_DISABLED,
          "委派能力未启用（sableos.delegation.enabled=false）");
    }
    if (parent == null || !parent.delegation().enabled()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.DELEGATION_DISABLED, "当前 Agent 未开启 delegation.enabled，无派工权");
    }
  }

  /**
   * 沿工单链向上回溯祖先运行（不含自身）。出现回环立即拒绝，为未来多层委派预留防环防线。
   *
   * @param store 工单存储（只读回溯）
   * @param runId 当前运行
   * @param limit 最多回溯层数（取 maxDepth + 1 即可判定）
   */
  public static List<String> ancestorChain(WorkOrderStore store, String runId, int limit) {
    List<String> chain = new ArrayList<>();
    Set<String> visited = new LinkedHashSet<>();
    String current = runId;
    visited.add(current);
    for (int step = 0; step < Math.max(1, limit); step++) {
      Optional<WorkOrder> owner =
          store == null ? Optional.empty() : store.findByChildRunId(current);
      if (owner.isEmpty()) {
        return List.copyOf(chain);
      }
      String parent = owner.get().parentRunId();
      if (parent == null || parent.isBlank()) {
        return List.copyOf(chain);
      }
      if (!visited.add(parent)) {
        throw new DelegationConflictException(
            DelegationRejectionReason.CYCLE_DETECTED, "委派链出现回环，已拒绝派发");
      }
      chain.add(parent);
      current = parent;
    }
    return List.copyOf(chain);
  }

  /** v1 硬限 1 层：当前运行已是子运行（depth >= maxDepth）即拒绝再委派。 */
  public static void requireDepth(int currentDepth, DelegationSettings settings) {
    int maxDepth = settings == null ? 1 : settings.maxDepth();
    if (currentDepth >= maxDepth) {
      throw new DelegationConflictException(
          DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED, "首版只支持 " + maxDepth + " 层子工单，当前运行已是子运行");
    }
  }

  /** 异步门禁与独立预算校验。 */
  public static void requireMode(WorkOrderRequest request, DelegationSettings settings) {
    if (request.mode() != DelegationMode.ASYNC) {
      return;
    }
    if (settings == null || !settings.asyncEnabled()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.ASYNC_MODE_DISABLED,
          "异步工单未启用（sableos.delegation.async-enabled=false）");
    }
    if (request.asyncBudgetMs() == null || request.asyncBudgetMs() <= 0L) {
      throw new DelegationConflictException(
          DelegationRejectionReason.ASYNC_BUDGET_REQUIRED, "异步工单必须显式提供正数 asyncBudgetMs");
    }
  }

  /**
   * 目标 Agent 解析与跨 Agent 授权校验。
   *
   * @return 跨 Agent 时的目标规则；同 Agent 委派返回 null
   */
  public static Profile.DelegationTargetRule requireTarget(
      Profile parent, String requestedTarget, Profile target, DelegationSettings settings) {
    String targetName =
        (requestedTarget == null || requestedTarget.isBlank())
            ? parent.name()
            : requestedTarget.trim();
    if (target == null) {
      throw new DelegationConflictException(
          DelegationRejectionReason.TARGET_PROFILE_NOT_FOUND, "目标 Agent 未注册：" + targetName);
    }
    if (targetName.equals(parent.name())) {
      return null;
    }
    if (settings == null || !settings.crossAgentEnabled()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.CROSS_AGENT_DISABLED,
          "跨业务 Agent 委派未启用（sableos.delegation.cross-agent-enabled=false）");
    }
    Profile.DelegationTargetRule rule = parent.delegation().ruleFor(targetName);
    if (rule == null) {
      throw new DelegationConflictException(
          DelegationRejectionReason.TARGET_AGENT_NOT_ALLOWED, "目标 Agent 未获授权：" + targetName);
    }
    return rule;
  }

  /**
   * 三方交集 + 写入门禁收敛。
   *
   * <p>门禁语义（{@code sableos.delegation.parallel-write-enabled}）：
   *
   * <ul>
   *   <li><b>关闭</b>（默认）：施加 v1 只读硬过滤，只保留 {@code readOnly && sideEffectClass == READ_ONLY}；
   *   <li><b>开启且本次派发已有 025 任务工作区</b>：额外放行 {@code sideEffectClass == WRITE} 的工具，并令 {@code
   *       readOnlyEnforced=false}；
   *   <li><b>开启但拿不到任务工作区</b>：一旦交集里出现写工具，立即以 {@link
   *       DelegationRejectionReason#WRITE_REQUIRES_TASK_WORKSPACE} 拒绝（零子会话、零子运行）。只读请求不受影响。
   * </ul>
   *
   * <p>{@code EXTERNAL_NOTIFY} / {@code UNKNOWN} 在任何门禁状态下都剔除。
   *
   * @param workspaceAvailable 本次派发是否已具备 025 任务工作区（服务已装配且可确定属主）；false 时写工具不得进入交集
   */
  public static DelegationGrant resolveGrant(
      Profile parent,
      Profile target,
      Profile.DelegationTargetRule rule,
      WorkOrderRequest request,
      ToolCatalog catalog,
      boolean interactionAllowed,
      DelegationSettings settings,
      boolean workspaceAvailable) {
    Set<String> parentDelegatable =
        rule == null ? parent.delegation().delegatableTools() : rule.allowedTools();
    Set<String> targetDeclared = new LinkedHashSet<>(target.allDeclaredTools());
    Set<String> requested =
        request.requestedTools().isEmpty()
            ? new LinkedHashSet<>(parentDelegatable)
            : new LinkedHashSet<>(request.requestedTools());
    boolean writeGate = settings != null && settings.parallelWriteEnabled();
    boolean writesPermitted = writeGate && workspaceAvailable;
    Set<String> effective = new LinkedHashSet<>();
    boolean writeIncluded = false;
    int blockedWrites = 0;
    for (String name : requested) {
      if (Profile.TOOL_DELEGATE_TASK.equals(name) || Profile.TOOL_QUERY_WORK_ORDER.equals(name)) {
        continue;
      }
      if (!parentDelegatable.contains(name) || !targetDeclared.contains(name)) {
        continue;
      }
      SableTool tool = catalog == null ? null : catalog.find(name);
      if (tool == null || !catalog.isAvailable(name)) {
        continue;
      }
      if (interactionAllowed && ASK_USER_TOOL.equals(name)) {
        effective.add(name);
        continue;
      }
      if (tool.executionAttributes().readOnly()
          && tool.executionAttributes().sideEffectClass() == SideEffectClass.READ_ONLY) {
        effective.add(name);
        continue;
      }
      if (writeGate && tool.executionAttributes().sideEffectClass() == SideEffectClass.WRITE) {
        if (writesPermitted) {
          effective.add(name);
          writeIncluded = true;
        } else {
          blockedWrites++;
        }
      }
    }
    if (blockedWrites > 0) {
      throw new DelegationConflictException(
          DelegationRejectionReason.WRITE_REQUIRES_TASK_WORKSPACE,
          "已开启并行写入门禁（sableos.delegation.parallel-write-enabled=true），"
              + "但本次派发没有可用的 025 任务工作区（服务未装配或无法确定属主），写工具已拒绝");
    }
    if (effective.isEmpty()) {
      throw new DelegationConflictException(
          DelegationRejectionReason.NO_EFFECTIVE_TOOLS,
          "本次工单没有可用的只读工具交集（父可委派池 ∩ 目标声明 ∩ 工单请求 ∩ 目录可用）");
    }
    Set<String> allowedFields =
        rule == null ? new LinkedHashSet<>(request.taskData().keySet()) : rule.allowedDataFields();
    return new DelegationGrant(
        parent.name(),
        target.name(),
        parentDelegatable,
        targetDeclared,
        requested,
        effective,
        allowedFields,
        !writeIncluded,
        interactionAllowed,
        null);
  }

  /** 按白名单过滤任务数据：跨 Agent 时只透传命中字段，其余剔除（绝不附带父会话历史）。 */
  public static Map<String, Object> filterTaskData(
      Map<String, Object> taskData, Set<String> allowedFields) {
    Map<String, Object> filtered = new LinkedHashMap<>();
    if (taskData == null || taskData.isEmpty()) {
      return filtered;
    }
    for (Map.Entry<String, Object> entry : taskData.entrySet()) {
      if (allowedFields == null || allowedFields.contains(entry.getKey())) {
        filtered.put(entry.getKey(), entry.getValue());
      }
    }
    return filtered;
  }
}
