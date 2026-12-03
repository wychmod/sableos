# Core Contract: 生命周期 Hook 内核（`com.sableos.core.hook`）

> 本契约定义 `sableos-core` 中生命周期 Hook 引擎的全部值对象、存储与审计依赖倒置接口、外发通知边界、输入净化投影与工具/运行集成协议。所有类型严格遵守 `ArchitectureTest` 红线（零反向依赖 `provider`/`storage`/`memory`/`tool`/`web`/`cli`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

---

## 1. 核心枚举与值对象（`com.sableos.core.hook`）

### 1.1 `HookPoint`、`HookActionType`、`HookDecision`、`HookExecutionStatus`、`HookExecutionMode`

```java
package com.sableos.core.hook;

public enum HookPoint {
  PRE_TOOL,
  POST_TOOL,
  RUN_END
}

public enum HookActionType {
  RULE_VALIDATE,
  AUDIT_LOG,
  NOTIFY_CHANNEL
}

public enum HookDecision {
  ALLOW,
  DENY
}

public enum HookExecutionStatus {
  RUNNING,
  SUCCEEDED,
  DENIED,
  FAILED,
  TIMEOUT,
  INVALID_DECISION,
  SANDBOX_DENIED,
  SIMULATED,
  SKIPPED
}

public enum HookExecutionMode {
  REAL,
  SIMULATED,
  SKIPPED
}
```

### 1.2 `HookScope` 与 `HookRule`

```java
package com.sableos.core.hook;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record HookScope(
    List<String> profileNames,
    List<String> toolNames) {

  public static final HookScope ALL = new HookScope(List.of(), List.of());

  public HookScope {
    profileNames = (profileNames == null) ? List.of() : List.copyOf(profileNames);
    toolNames = (toolNames == null) ? List.of() : List.copyOf(toolNames);
  }

  public boolean matches(HookPoint point, String profileName, String toolName) {
    if (!profileNames.isEmpty() && (profileName == null || !profileNames.contains(profileName))) {
      return false;
    }
    if (point != HookPoint.RUN_END && !toolNames.isEmpty()) {
      return toolName != null && toolNames.contains(toolName);
    }
    return true;
  }
}

public record HookRule(
    String id,
    String name,
    String description,
    HookPoint hookPoint,
    int priority,
    boolean enabled,
    HookScope scope,
    List<String> allowedInputFields,
    HookActionType actionType,
    Map<String, Object> actionConfig,
    boolean allowExternalSideEffect,
    int timeoutMs,
    String createdBy,
    String updatedBy,
    Instant createdAt,
    Instant updatedAt) {

  /** 确定性全序比较器：priority ASC → createdAt ASC → id ASC。 */
  public static final Comparator<HookRule> DETERMINISTIC_ORDER =
      Comparator.comparingInt(HookRule::priority)
          .thenComparing(HookRule::createdAt)
          .thenComparing(HookRule::id);

  public HookRule {
    Objects.requireNonNull(id, "id 不能为空");
    Objects.requireNonNull(name, "name 不能为空");
    Objects.requireNonNull(hookPoint, "hookPoint 不能为空");
    Objects.requireNonNull(actionType, "actionType 不能为空");
    Objects.requireNonNull(createdAt, "createdAt 不能为空");
    Objects.requireNonNull(updatedAt, "updatedAt 不能为空");
    scope = (scope == null) ? HookScope.ALL : scope;
    allowedInputFields = (allowedInputFields == null) ? List.of() : List.copyOf(allowedInputFields);
    actionConfig = (actionConfig == null) ? Map.of() : Map.copyOf(actionConfig);
  }
}
```

### 1.3 `HookContext`（经白名单投影与净化后的只读摘要 DTO）

```java
package com.sableos.core.hook;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 传递给 Hook 处理器的唯一输入载体（FR-006）。
 *
 * <p>只包含经白名单投影与 SensitiveDataSanitizer 脱敏/CRLF 净化后的安全摘要和必要标识；
 * 严禁携带原始 Session、原始 Profile 凭据、原始未筛选工具入参或原始工具输出。
 */
public record HookContext(
    String eventId,
    HookPoint hookPoint,
    String runId,
    String sessionId,
    String traceId,
    String profileName,
    RunMode runMode,
    Instant timestamp,
    // 工具节点公共标识（RUN_END 时为 null）
    String toolCallId,
    String toolName,
    SideEffectClass sideEffectClass,
    // PRE_TOOL 投影字段（POST_TOOL / RUN_END 时为空集合或 null）
    List<String> argumentKeys,
    Map<String, String> projectedArguments,
    String argumentPreview,
    boolean inputRedacted,
    // POST_TOOL 结果摘要（非 POST_TOOL 时为 null）
    Boolean toolSuccess,
    Long toolDurationMs,
    ToolExecutionMode toolExecutionMode,
    String resultSummary,
    Boolean resultTruncated,
    Boolean resultRedacted,
    // RUN_END 终态摘要（非 RUN_END 时为 null）
    RunStatus terminalStatus,
    String terminalReason,
    Boolean partialOutputIncomplete,
    Instant finishedAt,
    // 通用脱敏错误摘要
    String errorSummary) {

  public HookContext {
    Objects.requireNonNull(eventId, "eventId 不能为空");
    Objects.requireNonNull(hookPoint, "hookPoint 不能为空");
    Objects.requireNonNull(sessionId, "sessionId 不能为空");
    Objects.requireNonNull(profileName, "profileName 不能为空");
    runMode = (runMode == null) ? RunMode.NORMAL : runMode;
    timestamp = (timestamp == null) ? Instant.now() : timestamp;
    argumentKeys = (argumentKeys == null) ? List.of() : List.copyOf(argumentKeys);
    projectedArguments = (projectedArguments == null) ? Map.of() : Map.copyOf(projectedArguments);
  }
}
```

### 1.4 `HookExecutionRecord`、`HookExecutionResult` 与 `PreToolHookOutcome`

```java
package com.sableos.core.hook;

import com.sableos.core.run.RunMode;
import java.time.Instant;
import java.util.List;

public record HookExecutionRecord(
    Long id,
    String hookId,
    String hookName,
    HookPoint hookPoint,
    HookActionType actionType,
    String eventId,
    String runId,
    String sessionId,
    String toolCallId,
    String toolName,
    String profileName,
    RunMode runMode,
    int executionOrder,
    HookDecision decision,
    HookExecutionStatus status,
    HookExecutionMode executionMode,
    String reason,
    String inputSummaryJson,
    long durationMs,
    String traceId,
    Instant createdAt,
    Instant finishedAt) {}

public record HookExecutionResult(
    Long executionId,
    String hookId,
    String hookName,
    HookPoint hookPoint,
    String eventId,
    int executionOrder,
    HookDecision decision,
    HookExecutionStatus status,
    HookExecutionMode executionMode,
    String reason,
    long durationMs,
    boolean deduplicated) {

  public boolean isAllow() {
    return status == HookExecutionStatus.SUCCEEDED && decision == HookDecision.ALLOW;
  }
}

public record PreToolHookOutcome(
    boolean allowed,
    String denialReason,
    String blockedByHookId,
    HookExecutionStatus blockStatus,
    List<HookExecutionResult> executions) {

  public PreToolHookOutcome {
    executions = (executions == null) ? List.of() : List.copyOf(executions);
  }

  public static PreToolHookOutcome allow(List<HookExecutionResult> executions) {
    return new PreToolHookOutcome(true, null, null, null, executions);
  }

  public static PreToolHookOutcome deny(
      String hookId,
      HookExecutionStatus status,
      String reason,
      List<HookExecutionResult> executions) {
    return new PreToolHookOutcome(false, reason, hookId, status, executions);
  }
}
```

---

## 2. 依赖倒置存储、审计与外发契约

### 2.1 `HookRuleStore`（`sableos-storage` 提供 `JpaHookRuleStore` 实现）

```java
package com.sableos.core.hook;

import java.util.List;
import java.util.Optional;

public interface HookRuleStore {
  /** 返回全部规则，按 (priority ASC, createdAt ASC, id ASC) 排序。 */
  List<HookRule> listAll();

  /** 仅返回已启用规则，按 (priority ASC, createdAt ASC, id ASC) 排序。 */
  List<HookRule> listEnabled();

  Optional<HookRule> findById(String hookId);

  Optional<HookRule> findByName(String name);

  HookRule save(HookRule rule);

  boolean deleteById(String hookId);

  long countEnabledByHookPoint(HookPoint hookPoint);
}
```

### 2.2 `HookExecutionAuditor`（`sableos-storage` 提供 `JpaHookExecutionAuditor` 实现）

```java
package com.sableos.core.hook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HookExecutionAuditor {

  /**
   * 原子占坑去重（短事务 INSERT，利用 UNIQUE (hook_id, event_id)）。
   *
   * @return 首次占坑成功返回已分配主键 ID；若 (hook_id, event_id) 已存在返回 Optional.empty()（触发去重跳过）。
   */
  Optional<Long> tryClaim(HookExecutionRecord initialRunningRecord);

  /**
   * 收尾更新（第二段短事务 UPDATE）：写入最终状态、决定、原因、耗时与完成时刻。
   * 绝不持 DB 事务执行外部 HTTP 或慢逻辑。
   */
  void complete(
      long executionId,
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode executionMode,
      String sanitizedReason,
      long durationMs,
      Instant finishedAt);

  Optional<HookExecutionRecord> findByHookIdAndEventId(String hookId, String eventId);

  /** 按 runId 查询该次运行的全部 Hook 审计记录（按 createdAt ASC, id ASC 排序）。 */
  List<HookExecutionRecord> findByRunId(String runId);
}
```

### 2.3 `HookNotifyDispatcher`（`sableos-tool` 提供 `SandboxCheckedHookNotifyDispatcher` 实现）

```java
package com.sableos.core.hook;

/**
 * 外发通知依赖倒置契约：core 不依赖 sableos-tool 的 Sandbox 与 NotifyChannelAdapter。
 *
 * <p>sableos-tool 实现必须严格按顺序执行：
 * 1) 现查 NotifyChannelStore.find(channelName)；不存在抛 IllegalArgumentException；
 * 2) 先调用 WhitelistSandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, channel.url()))；
 *    若命中沙箱违规，抛出 HookSandboxViolationException（零网络请求）；
 * 3) 调用 NotifyChannelAdapter.send(target, sanitizedMessage)。
 */
public interface HookNotifyDispatcher {
  void dispatch(String channelName, String sanitizedMessage);

  /** core 侧沙箱拒绝语义异常，供 NotifyChannelHookHandler 精准映射为 SANDBOX_DENIED。 */
  final class HookSandboxViolationException extends RuntimeException {
    public HookSandboxViolationException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
```

### 2.4 `HookActionHandler`（受控内置处理器 SPI）

```java
package com.sableos.core.hook;

public interface HookActionHandler {
  HookActionType actionType();

  /**
   * 执行单条规则动作。
   *
   * <p>PRE_TOOL 必须返回明确决定（ALLOW/DENY）；若返回 null 或抛出异常，引擎统一按 fail-closed 阻断。
   * POST_TOOL / RUN_END 忽略 decision，仅消费 status / executionMode / reason。
   */
  HandlerOutcome execute(HookRule rule, HookContext context);

  record HandlerOutcome(
      HookDecision decision,
      HookExecutionStatus status,
      HookExecutionMode executionMode,
      String reason) {}
}
```

---

## 3. 核心引擎契约（`LifecycleHookEngine`）

```java
package com.sableos.core.hook;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunEvent;
import com.sableos.core.run.RunRecord;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolResult;
import java.util.List;

public interface LifecycleHookEngine {

  /** 刷新内存只读规则快照（规则 CRUD 提交后调用）。 */
  void reloadRules();

  /**
   * 步骤 (3) PRE_TOOL 评估：按确定性优先级串行执行，任一规则 DENY / 超时 / 异常 / 返回不可识别决定立即 fail-closed 短路。
   * 绝不向上抛异常。
   */
  PreToolHookOutcome evaluatePreTool(PreToolHookRequest request);

  /**
   * 步骤 (6) POST_TOOL 分发：消费与 TOOL_FINISHED 相同的 eventId 与实际结果摘要。
   * 单 Hook 有界超时且兄弟独立隔离；任何失败只落 hook_executions，绝不抛异常、绝不篡改原 ToolResult。
   */
  List<HookExecutionResult> dispatchPostTool(PostToolHookRequest request);

  /**
   * RUN_END 分发：仅在 018 RunCoordinator 赢得单终态 CAS 且发布唯一 RUN_TERMINAL 后调用一次。
   * 消费与 RUN_TERMINAL 相同的 eventId；任何失败只落 hook_executions，绝不改变原运行终态。
   */
  List<HookExecutionResult> dispatchRunEnd(RunEndHookRequest request);

  record PreToolHookRequest(
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      Profile profile,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      String rawArgumentsJson) {}

  record PostToolHookRequest(
      String eventId,
      String runId,
      String sessionId,
      String traceId,
      Profile profile,
      String toolCallId,
      String toolName,
      SideEffectClass sideEffectClass,
      ToolExecutionMode executionMode,
      ToolResult actualResult,
      long toolDurationMs) {}

  record RunEndHookRequest(
      String eventId,
      RunRecord terminalRun,
      RunEvent terminalEvent) {}
}
```

---

## 4. `ToolExecutor` 6 步管道与 `RunCoordinator` 接线契约

### 4.1 `ToolExecutor` 严格顺序（不可重排）

1. **步骤 1 — 021 基础授权**：调用 `ToolAuthorizationService.authorizeExecution(profile, currentGrant, toolName)`；不通过则写入 `tool_invocations(execution_mode=DENIED)` 并直接返回失败 `ToolResult`，**不触发 `PRE_TOOL` / `POST_TOOL` Hook**。
2. **步骤 2 — 022 审批（如适用）**：若工具/策略需审批，通过 022 `InteractionService` 获取已生效的 `ApprovalTicket(requestId, action, argsHash, targetVersionFingerprint)`；未批准、被拒、取消或超时直接返回失败，**不触发 `PRE_TOOL` Hook**。
3. **步骤 3 — `PRE_TOOL` Hooks**：调用 `lifecycleHookEngine.evaluatePreTool(...)`（`eventId = "pre_tool:" + runId + ":" + toolCallId`）：
   - `PreToolHookOutcome.allowed() == false` → 写入 `tool_invocations(execution_mode=DENIED, error_message="[DENIED:HOOK_PRE_TOOL] " + sanitizedReason)`，返回失败 `ToolResult`，**绝不调用 `SableTool.execute`**。
4. **步骤 4 — 执行前即时复检（Immediate Pre-Execution Re-Check）**：
   - **4a. 021 实时授权复检**：重新调用 `ToolAuthorizationService.authorizeExecution(profile, liveGrantSupplier.get(), toolName)`；若 Hook 期间发生撤权或工具禁用，写入 `tool_invocations(execution_mode=DENIED, error_message="[DENIED:TOOL_REVOKED] ...")` 并零执行返回。
   - **4b. 022 审批目标与版本复检**：若步骤 2 产生了 `ApprovalTicket`，重新调用 `TargetVersionResolver.resolveCurrentVersion(toolName, parsedInput)` 并核对 `approvalTicket.matches(toolName, argsHash, currentTargetVersion)`；若目标或配置版本变化，原批准立即失效，按 022 策略触发重新审批或写入 `tool_invocations(execution_mode=DENIED, error_message="[DENIED:APPROVAL_TARGET_CHANGED] ...")`，零执行返回。
   - **4c. 取消/预算门禁**：检查 `CancellationToken.isCancelled()`。
   - **4d. Sandbox**：进入工具执行时，涉外工具首行调用 `WhitelistSandbox.enforce(...)`（读取最新不可变策略快照）。
5. **步骤 5 — 实际工具执行与审计**：执行 `SableTool.execute(input)`，写入 `tool_invocations(execution_mode=REAL)`，发布 018 `TOOL_FINISHED` 事件（产出稳定 `eventId`）。
6. **步骤 6 — `POST_TOOL` Hooks**：以步骤 5 产出的 `TOOL_FINISHED.eventId()` 调用 `lifecycleHookEngine.dispatchPostTool(...)`（外层捕获 `Throwable` 仅写日志，**恒返回步骤 5 的原始 `ToolResult`**）。

> **向后兼容**：保留既有 `ToolExecutor(ToolCatalog, ToolInvocationAuditor)` 2 参构造器（缺省注入无规则的 no-op `LifecycleHookEngine`），确保 17–28 节既有全部单测零改动通过。

### 4.2 `RunCoordinator` 终态单次触发约定

- 在 `RunCoordinator` 中，仅当 `runStore.transitionToTerminal(...)` **返回 `true`**（赢得唯一终态 CAS）且 `eventSink.emit(RunEventType.RUN_TERMINAL, ...)` 返回唯一 `terminalEvent` 后，调用：
  ```java
  lifecycleHookEngine.dispatchRunEnd(
      new LifecycleHookEngine.RunEndHookRequest(
          terminalEvent.eventId(), terminalRunRecord, terminalEvent));
  ```
- 若并发终态竞争（例如完成与取消/超时同时触发）导致 CAS 返回 `false`，**严禁**调用 `dispatchRunEnd`。

---

## 5. 并发、上下文与安全不变量清单

1. **零第二 `TaskDecorator`**：`DefaultLifecycleHookEngine` 内部管理虚拟线程执行器与有界 `Semaphore`，不向 Spring 注册任何 `TaskDecorator` bean。
2. **显式上下文传播**：每条 Hook 任务提交前调用 `RuntimeContextSnapshot.capture()`，工作线程内 `try (var scope = snapshot.openInCurrentThread())`，`finally` 精确恢复原线程状态；禁止 `InheritableThreadLocal`。
3. **无 `synchronized` 阻塞**：`DefaultLifecycleHookEngine` 全类零 `synchronized` 方法/块；规则快照用 `AtomicReference<List<HookRule>>`，并发限流用 `Semaphore`，超时控制用 `CompletableFuture` / `ExecutorService.submit` + `Future.get(timeout, MILLISECONDS)` + `future.cancel(true)`。
4. **日志与脱敏形态**：所有写入日志与 `hook_executions.reason` 的动态字符串先经 `SensitiveDataSanitizer.sanitize(...)`，再调用字面形态 `value.replaceAll("[\r\n]", "_")`（通过 findsecbugs CRLF 检查）。
5. **030 `RunMode.PREFLIGHT` 约束**：`context.runMode() == RunMode.PREFLIGHT` 且 `rule.actionType() == HookActionType.NOTIFY_CHANNEL` 时，**绝不调用 `HookNotifyDispatcher.dispatch`**，仅按配置记 `SIMULATED` 或 `SKIPPED`。
