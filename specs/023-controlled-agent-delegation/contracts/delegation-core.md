# Core & Tool Contracts: `com.sableos.core.delegation` 与内置委派工具

> 本契约定义 `sableos-core` 的受控委派核心接口/值对象、`Profile.DelegationConfig` 扩展，以及 `sableos-tool` 中的 `delegate_task` / `query_work_order` 内置工具。
> 全部类型严格遵守 `ArchitectureTest` 红线（`sableos-core` 零反向依赖其他 `sableos-*` 模块）与 PMD 6.55 `targetJdk=17` 语法边界。

---

## 1. `Profile` 扩展契约（`com.sableos.core.profile`）

在 `Profile` record 尾部追加 `DelegationConfig delegation`，同时**保留原 10 参构造重载**以实现零破坏向后兼容：

```java
package com.sableos.core.profile;

import java.util.List;
import java.util.Set;

// Profile 新增构造重载（保留既有 10 参调用方零改动）：
public Profile(
    String name,
    String description,
    Identity identity,
    ProviderRef provider,
    List<String> tools,
    List<String> mcpServers,
    List<String> channels,
    List<ScheduleConfig> schedules,
    List<String> bootstrap,
    Settings settings) {
  this(
      name,
      description,
      identity,
      provider,
      tools,
      mcpServers,
      channels,
      schedules,
      bootstrap,
      settings,
      DelegationConfig.DISABLED);
}

public record DelegationConfig(
    boolean enabled,
    Integer maxWorkOrders,
    boolean allowInteraction,
    Set<String> delegatableTools,
    List<DelegationTargetRule> allowedTargets) {

  public static final DelegationConfig DISABLED =
      new DelegationConfig(false, null, false, Set.of(), List.of());

  public DelegationConfig {
    // 内联不可变拷贝以满足 SpotBugs EI_EXPOSE_REP 检查
    delegatableTools = (delegatableTools == null) ? Set.of() : Set.copyOf(delegatableTools);
    allowedTargets = (allowedTargets == null) ? List.of() : List.copyOf(allowedTargets);
  }
}

public record DelegationTargetRule(
    String targetProfileName,
    Set<String> allowedTools,
    Set<String> allowedDataFields) {

  public DelegationTargetRule {
    allowedTools = (allowedTools == null) ? Set.of() : Set.copyOf(allowedTools);
    allowedDataFields = (allowedDataFields == null) ? Set.of() : Set.copyOf(allowedDataFields);
  }
}
```

---

## 2. `SessionManager` 单点扩展（`com.sableos.core.session`）

严守 H4④ 唯一拼接点不变量，在 `SessionManager` 新增静态便捷方法（内部**唯一调用**既有 4 参 `sessionId`）：

```java
/** 子工单会话标识：复用到唯一拼接点 sessionId(...)，不碰三段式粘性/定时/管理台固定会话。 */
static String childSessionId(
    String channel, String userId, String targetProfileName, String workOrderId) {
  if (workOrderId == null || workOrderId.isBlank()) {
    throw new IllegalArgumentException("workOrderId 不能为空");
  }
  return sessionId(channel, userId, targetProfileName, "wo-" + workOrderId);
}
```

并新增 `default` 会话创建方法供 `DelegationService` 创建带明确 `workOrderId` 实例段且继承父权限的子会话：

```java
default Session createChildSession(
    String channel,
    String userId,
    String targetProfileName,
    String workOrderId,
    String ownerPrincipalId,
    SessionVisibility visibility) {
  throw new UnsupportedOperationException("当前实现不支持创建受控子会话");
}
```

- `JpaSessionManager` 实现该方法：调用 `SessionManager.childSessionId(...)` 生成 ID，写入 `owner_principal_id` 与 `visibility`（沿用 018 列，保证子会话与父会话同级别保护），绝不改动任何已有会话行。

---

## 3. 核心委派领域模型与端口（`com.sableos.core.delegation`）

### 3.1 枚举与授权快照

```java
package com.sableos.core.delegation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public enum DelegationMode {
  SYNC,
  ASYNC
}

public enum WorkOrderStatus {
  CREATED,
  RUNNING,
  WAITING_INPUT,
  COMPLETED,
  FAILED,
  TIMED_OUT,
  CANCELLED;

  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == TIMED_OUT || this == CANCELLED;
  }
}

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
    targetProfileTools =
        (targetProfileTools == null) ? Set.of() : Set.copyOf(targetProfileTools);
    requestedTools = (requestedTools == null) ? Set.of() : Set.copyOf(requestedTools);
    effectiveTools = (effectiveTools == null) ? Set.of() : Set.copyOf(effectiveTools);
    allowedDataFields = (allowedDataFields == null) ? Set.of() : Set.copyOf(allowedDataFields);
  }
}
```

### 3.2 `WorkOrder`、`WorkOrderRequest`、`WorkOrderOutcome` 与 `WorkOrderAuditView`

```java
public record WorkOrder(
    String workOrderId,
    String parentRunId,
    String parentSessionId,
    String childRunId,
    String childSessionId,
    String idempotencyKey,
    String requestFingerprint,
    String parentProfileName,
    String targetProfileName,
    DelegationMode mode,
    int depth,
    String ownerPrincipalId,
    String traceId,
    String taskTitle,
    String taskInputJson,
    List<String> grantedTools,
    String workspaceId,
    Long budgetMs,
    WorkOrderStatus status,
    String resultSummary,
    String errorMessage,
    long activeDurationMs,
    Integer promptTokens,
    Integer completionTokens,
    Integer totalTokens,
    Instant createdAt,
    Instant startedAt,
    Instant finishedAt,
    Instant updatedAt) {

  public WorkOrder {
    grantedTools = (grantedTools == null) ? List.of() : List.copyOf(grantedTools);
  }
}

public record WorkOrderRequest(
    String idempotencyKey,
    String targetProfileName,
    DelegationMode mode,
    String taskTitle,
    String taskPrompt,
    Map<String, Object> taskData,
    Set<String> requestedTools,
    Long asyncBudgetMs) {

  public WorkOrderRequest {
    mode = (mode == null) ? DelegationMode.SYNC : mode;
    taskData = (taskData == null) ? Map.of() : Map.copyOf(taskData);
    requestedTools = (requestedTools == null) ? Set.of() : Set.copyOf(requestedTools);
  }
}

public record WorkOrderOutcome(
    WorkOrder workOrder,
    boolean deduplicated,
    String summaryForParent) {}

public record WorkOrderAuditView(
    WorkOrder workOrder,
    RunRecord childRun,
    RunAuditReader.RunAuditSnapshot auditSnapshot) {}
```

### 3.3 持久化端口 `WorkOrderStore`（依赖倒置，JPA 实现落 `sableos-storage`）

```java
public interface WorkOrderStore {

  record CreateResult(WorkOrder workOrder, boolean created) {}

  /**
   * 原子幂等创建：基于 DB 唯一约束 UNIQUE(parent_run_id, idempotency_key)。
   *
   * <p>若命中既有行且 requestFingerprint 相同，返回 CreateResult(existing, false)；
   * 若命中既有行但 requestFingerprint 不同，抛出 DelegationConflictException(IDEMPOTENCY_KEY_CONFLICT)。
   */
  CreateResult createOrGetExisting(WorkOrder candidate);

  Optional<WorkOrder> findById(String workOrderId);

  Optional<WorkOrder> findByChildRunId(String childRunId);

  List<WorkOrder> findByParentRunId(String parentRunId);

  int countByParentRunId(String parentRunId);

  boolean markRunning(String workOrderId, Instant startedAt, Instant updatedAt);

  boolean markWaitingInput(String workOrderId, long activeDurationMs, Instant updatedAt);

  boolean resumeRunning(String workOrderId, Instant updatedAt);

  /**
   * 单终态条件 CAS：仅当 status IN ('CREATED','RUNNING','WAITING_INPUT') 时生效并返回 true。
   */
  boolean transitionToTerminal(
      String workOrderId,
      WorkOrderStatus terminalStatus,
      String resultSummary,
      String errorMessage,
      long activeDurationMs,
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      Instant finishedAt);
}
```

### 3.4 策略、配额与核心编排接口

```java
public enum DelegationRejectionReason {
  DELEGATION_DISABLED,
  DEPTH_LIMIT_EXCEEDED,
  CYCLE_DETECTED,
  CROSS_AGENT_DISABLED,
  TARGET_AGENT_NOT_ALLOWED,
  TARGET_PROFILE_NOT_FOUND,
  ASYNC_MODE_DISABLED,
  ASYNC_BUDGET_REQUIRED,
  WRITE_REQUIRES_TASK_WORKSPACE,
  NO_EFFECTIVE_TOOLS,
  UNAUTHORIZED_DATA_FIELDS,
  IDEMPOTENCY_KEY_CONFLICT,
  QUOTA_EXCEEDED,
  CONCURRENCY_LIMIT_EXCEEDED,
  PARENT_RUN_CANCELLED,
  BUDGET_EXHAUSTED
}

public final class DelegationConflictException extends RuntimeException {
  private final DelegationRejectionReason reason;
  // getter + constructor
}

public interface DelegationService {

  /**
   * 在当前父 RunContext / ProfileContext / PrincipalContext 内派发受控工单。
   *
   * <p>顺序：校验父运行未取消与深度/防环 → 校验目标与三方权限交集 → 幂等落单（去重重放不扣配额）→
   * 申请并发槽位 → 创建独立子会话与子运行（含父取消级联与 RuntimeContextSnapshot 传播）→
   * 同步共享预算执行或异步提交 → 返回仅含引用/状态/摘要的 WorkOrderOutcome。
   */
  WorkOrderOutcome dispatch(WorkOrderRequest request);

  /** 查询单张工单（含 018 鉴权校验）。 */
  WorkOrder getWorkOrder(Principal principal, String workOrderId);

  /** 按父运行 ID 列出全部子工单（含 018 鉴权校验）。 */
  List<WorkOrder> listByParentRun(Principal principal, String parentRunId);

  /** 下钻读取该工单对应子运行的真实 RunRecord 与 llm_calls / tool_invocations 审计明细（零串账）。 */
  WorkOrderAuditView readAudit(Principal principal, String workOrderId);

  /** 幂等取消单张工单及其控制的子运行。 */
  WorkOrder cancelWorkOrder(Principal principal, String workOrderId);

  /** 父运行取消时由 RunCoordinator 回调：立即停止新派发并向所有仍受控制的活跃子运行传播取消。 */
  int cancelControlledChildren(String parentRunId, CancellationToken.Cause cause);
}
```

### 3.5 `ChildInteractionRouter`（与 022 互动服务衔接端口）

```java
public interface ChildInteractionRouter {

  /**
   * 判断当前子运行是否具备可验证的交互人（源自父运行入口类型及 Profile.delegation.allowInteraction）。
   * 定时任务 / 无交互同步 HTTP 恒返回 false（触发 022 立即快速失败，不写等待行）。
   */
  boolean isInteractiveSupported(String childRunId);

  /**
   * 当同步子运行触发 022 WAITING_INPUT 时调用：
   * 1) 将 WorkOrder 置为 WAITING_INPUT 并冻结共享活跃预算；
   * 2) 使父运行同步进入关联 WAITING_INPUT（释放同步阻塞与会话写锁），在父运行事件流发布含 workOrderId/childRunId 的 RUN_WAITING。
   */
  void onChildWaiting(String childRunId, String interactionRequestId);

  /**
   * 当授权主体在 022 完成对 childRunId 对应 requestId 的合法答复/审批后回调：
   * 恢复 WorkOrder -> RUNNING，恢复共享预算计时（不重置），并驱动子运行继续执行。
   */
  void onChildResumed(String childRunId, String interactionRequestId);
}
```

---

## 4. 内置委派工具（`sableos-tool` / `com.sableos.tool.builtin.DelegationTools`）

### 4.1 方法签名与 `@ToolAttributes`

```java
package com.sableos.tool.builtin;

import com.sableos.core.delegation.DelegationService;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class DelegationTools {

  private final DelegationService delegationService;

  @Tool(
      name = "delegate_task",
      description =
          "将受控子任务派发给独立子会话与子运行，返回工单标识、子会话引用、状态与结果摘要（不回灌子会话原始历史）")
  @ToolAttributes(
      readOnly = false,
      parallelizable = false,
      sideEffectClass = SideEffectClass.WRITE)
  public String delegateTask(
      @ToolParam(required = true, description = "工单简短标题（不超过 255 字符）") String taskTitle,
      @ToolParam(required = true, description = "交给子运行的明确任务指令") String taskPrompt,
      @ToolParam(required = false, description = "父运行内幂等键，相同键重放返回既有工单不重复执行")
          String idempotencyKey,
      @ToolParam(required = false, description = "目标 Agent 名称；缺省为当前 Agent（跨 Agent 需显式授权与开关）")
          String targetAgent,
      @ToolParam(required = false, description = "本次工单请求的允许工具名列表（最终与父委派授权、目标 Profile 取交集）")
          List<String> requestedTools,
      @ToolParam(required = false, description = "最小结构化任务数据键值对（跨 Agent 时按白名单字段过滤）")
          Map<String, Object> taskData,
      @ToolParam(required = false, description = "执行模式：SYNC（默认）或 ASYNC（需开启异步门禁并提供预算）")
          String mode,
      @ToolParam(required = false, description = "异步工单独立预算（毫秒，仅 ASYNC 模式使用）")
          Long asyncBudgetMs) { ... }

  @Tool(
      name = "query_work_order",
      description = "按工单标识查询已派发子工单的当前状态、子运行引用、耗时用量与结果摘要（只读，不触发新执行）")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String queryWorkOrder(
      @ToolParam(required = true, description = "要查询的工单标识 workOrderId") String workOrderId) { ... }
}
```

> **为什么 `delegate_task` 标注 `SideEffectClass.WRITE` / `parallelizable = false`**：尽管 v1 派发的子工单本身只允许调用只读工具，但 `delegate_task` 自身会持久化 `work_orders`、`sessions`、`runs` 并占用父运行配额/共享预算；标注为串行非只读确保 021 `ParallelToolDispatcher` 对同一轮多个工具调用维持确定性顺序并受控于 `DelegationQuotaManager`（且自动阻止子运行在只读过滤下获得 `delegate_task`）。

### 4.2 返回给父会话的摘要载荷格式

`delegate_task` 与 `query_work_order` 均返回脱敏后的紧凑 JSON 字符串（供模型阅读并落入父会话 `messages_json` 的单个 `TOOL` 条目，**绝不**包含子会话 `messages_json` 全文）：

```json
{
  "workOrderId": "wo_0193c8a4f2b19a01c3d4e5f6",
  "childRunId": "run_0193c8a4f2b19a01c3d4e5f7",
  "childSessionId": "web:user-a:researcher:wo-wo_0193c8a4f2b19a01c3d4e5f6",
  "targetProfile": "researcher",
  "status": "COMPLETED",
  "deduplicated": false,
  "grantedTools": ["read_file", "grep_search"],
  "activeDurationMs": 842,
  "usage": {
    "promptTokens": 310,
    "completionTokens": 95,
    "totalTokens": 405
  },
  "summary": "已检索两份设计文档并整理核心结论……",
  "errorMessage": null
}
```

### 4.3 `ToolSandboxWiringTest` 精确豁免条目

在 `sableos-tool/src/test/java/com/sableos/tool/sandbox/ToolSandboxWiringTest.java` 的 `EXEMPTIONS` 中新增精确两条（由 `exemptions_must_reference_existing_tool_methods()` 自动钉住方法签名防腐化）：

```java
"com.sableos.tool.builtin.DelegationTools.delegateTask(java.lang.String, java.lang.String, java.lang.String, java.lang.String, java.util.List, java.util.Map, java.lang.String, java.lang.Long)",
"内部受控子运行编排工具，自身不直接执行文件、进程或网络动作；子运行内所有涉外工具调用仍逐次经 ToolAuthorizationService 与首行 sandbox.enforce(...) 校验",
"com.sableos.tool.builtin.DelegationTools.queryWorkOrder(java.lang.String)",
"只读查询本地持久化的工单状态与摘要，不产生文件、进程或网络动作，没有涉外目标可供校验"
```

---

## 5. 新增配置属性（`application.yaml` / `DelegationProperties`）

```yaml
sableos:
  delegation:
    enabled: true                     # 全局委派总开关（仍需单 Agent frontmatter delegation.enabled=true 才可派工）
    max-depth: 1                      # v1 硬限 1 层（子运行禁止再委派）
    max-work-orders-per-run: 8        # 单父运行最大工单数量配额（幂等重放不重复计）
    max-concurrent-per-parent: 2      # 单父运行同时活跃子工单并发槽位（测试可覆写为 1）
    max-concurrent-global: 16         # 实例级全局并发子工单上限
    summary-max-chars: 1024           # 回传主会话的结果摘要截断上限
    cross-agent-enabled: false        # 条件门禁：跨业务 Agent 委派开关（v1 默认关闭）
    async-enabled: false              # 条件门禁：异步工单开关（v1 默认关闭）
    default-async-budget: 60s         # 异步工单允许的最大默认独立预算上限校验基准
    parallel-write-enabled: false     # 条件门禁：并行写入开关（默认关闭；必须 025 TaskWorkspace 装配就绪才可生效）
```
