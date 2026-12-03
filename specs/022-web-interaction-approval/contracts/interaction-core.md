# Core Contracts: `com.sableos.core.interaction.*` 与 `ReActLoop` 挂起恢复契约

> 本契约定义 `sableos-core` 侧的交互领域模型、SPI 边界、`ReActLoop`/`AgentService`/`RunCoordinator` 协作式挂起恢复接口以及 `RUN_WAITING` / `RUN_RESUMED` 运行事件载荷。所有 Java 签名均严守 `ArchitectureTest` 红线（零反向依赖 `provider`/`storage`/`tool`/`web`/`cli`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

## 1. 核心枚举与值对象（`com.sableos.core.interaction`）

```java
package com.sableos.core.interaction;

public enum InteractionType {
  QUESTION,
  APPROVAL
}

public enum InteractionStatus {
  PENDING,
  ANSWERED,
  APPROVED,
  DENIED,
  EXPIRED,
  CANCELLED;

  public boolean isTerminal() {
    return this != PENDING;
  }
}

public enum ExecutionPhase {
  NONE,
  PRE_EXEC,
  DISPATCHING,
  COMPLETED,
  RECONCILED,
  RECONCILED_UNKNOWN
}

public enum ExecutionOutcome {
  NONE,
  CONFIRMED,
  UNKNOWN
}

public enum InteractionDecisionType {
  ANSWER,
  APPROVE,
  DENY
}
```

### 1.1 结构化问题、目标绑定与领域实体

```java
public record InteractionQuestionPayload(
    String prompt,
    List<String> options,
    boolean allowNote,
    String noteLabel) {

  public InteractionQuestionPayload {
    if (prompt == null || prompt.isBlank()) {
      throw new IllegalArgumentException("问题内容不能为空");
    }
    options = (options == null) ? List.of() : List.copyOf(options);
  }
}

public record ResolvedTarget(
    String toolName,
    String logicalTarget,
    String resolvedTarget,
    String targetVersion,
    String paramsHash,
    String paramsSummary,
    boolean redacted) {

  public ResolvedTarget {
    Objects.requireNonNull(toolName, "toolName 不能为空");
    Objects.requireNonNull(resolvedTarget, "resolvedTarget 不能为空");
    Objects.requireNonNull(targetVersion, "targetVersion 不能为空");
    Objects.requireNonNull(paramsHash, "paramsHash 不能为空");
    Objects.requireNonNull(paramsSummary, "paramsSummary 不能为空");
  }
}

public record RunInteraction(
    String requestId,
    String runId,
    String sessionId,
    String traceId,
    InteractionType type,
    InteractionStatus status,
    String initiatorPrincipalId,
    Set<String> eligiblePrincipals,
    Set<String> eligibleRoles,
    String toolCallId,
    String toolName,
    String logicalTarget,
    String resolvedTarget,
    String targetVersion,
    String paramsHash,
    String paramsSummary,
    String promptPayloadJson,
    String decidedByPrincipalId,
    String decisionPayloadJson,
    String decisionNote,
    Instant decidedAt,
    ExecutionPhase executionPhase,
    ExecutionOutcome executionOutcome,
    Long executionToolInvocationId,
    String invalidationReason,
    long version,
    Instant expiresAt,
    Instant createdAt,
    Instant updatedAt) {

  public RunInteraction {
    eligiblePrincipals = (eligiblePrincipals == null) ? Set.of() : Set.copyOf(eligiblePrincipals);
    eligibleRoles = (eligibleRoles == null) ? Set.of() : Set.copyOf(eligibleRoles);
  }
}

public record InteractionDecision(
    InteractionDecisionType decision,
    String selectedOption,
    String answerText,
    String note) {

  public InteractionDecision {
    Objects.requireNonNull(decision, "decision 不能为空");
  }
}

public record InteractionRespondResult(
    RunInteraction interaction,
    boolean idempotentReplay,
    RunStatus runStatus,
    boolean resumeScheduled) {}
```

### 1.2 异常契约

```java
/** 会话当前有 WAITING_INPUT 运行占用时抛出的忙碌异常（Web -> HTTP 409；CLI -> 终端提示并保留 REPL）。 */
public final class SessionBusyException extends RuntimeException {
  private final String sessionId;
  private final String waitingRunId;
  private final String waitingRequestId;

  public SessionBusyException(String sessionId, String waitingRunId, String waitingRequestId) {
    super(
        "会话正在等待交互响应，暂不可发送新消息（runId="
            + waitingRunId
            + ", requestId="
            + waitingRequestId
            + "）");
    this.sessionId = sessionId;
    this.waitingRunId = waitingRunId;
    this.waitingRequestId = waitingRequestId;
  }

  public String sessionId() { return sessionId; }
  public String waitingRunId() { return waitingRunId; }
  public String waitingRequestId() { return waitingRequestId; }
}

/** 交互请求状态冲突（重复提交不同决定、已过期、已取消）-> Web HTTP 409。 */
public final class InteractionConflictException extends RuntimeException {
  private final String requestId;
  private final InteractionStatus currentStatus;
  private final String conflictCode; // CONFLICTING_DECISION | ALREADY_EXPIRED | ALREADY_CANCELLED | RUN_NOT_WAITING

  public InteractionConflictException(
      String requestId, InteractionStatus currentStatus, String conflictCode, String message) {
    super(message);
    this.requestId = requestId;
    this.currentStatus = currentStatus;
    this.conflictCode = conflictCode;
  }

  public String requestId() { return requestId; }
  public InteractionStatus currentStatus() { return currentStatus; }
  public String conflictCode() { return conflictCode; }
}
```

## 2. 跨模块 SPI 契约（依赖倒置，定义于 `sableos-core`）

### 2.1 `TargetVersionResolver`（由 `sableos-tool` 提供具体实现）

```java
package com.sableos.core.interaction;

import java.util.Optional;

public interface TargetVersionResolver {

  /** 声明本解析器负责的工具名集合（如 {"notify"}）；兜底解析器返回空集。 */
  boolean supports(String toolName);

  /**
   * 实时解析工具调用的实际目标、配置/资源版本指纹、规范化参数哈希与无密摘要。
   * 若目标资源当前不存在（如未注册的通知渠道），返回 Optional.empty() 交由上层点名失败或使旧审批失效。
   */
  Optional<ResolvedTarget> resolve(String toolName, String rawArgumentsJson);
}
```

- **内置实现规范（`sableos-tool`）**：
  - `NotifyTargetVersionResolver`：实时查询 `NotifyChannelStore`（严格复用 `NotifyTools` 的 `default`/空白取首个、非空按名精确匹配语义）；`targetVersion = sha256("notify|" + name + "|" + type + "|" + url + "|" + canonicalConfig + "|" + updatedAtEpochMs)`；`resolvedTarget` 对 URL 中的敏感 query/token 经 `SensitiveDataSanitizer` 脱敏。渠道 `ops` 从接收器 A 换绑到 B 时，`targetVersion` 与 `resolvedTarget` 必同时变化。
  - `HttpTargetVersionResolver`：`resolvedTarget` 为脱敏后 URL（隐去 query secret），`targetVersion = sha256("http|" + toolName + "|" + fullUrl + "|" + sortedHeaderKeys)`。
  - `FileTargetVersionResolver`：`resolvedTarget` 为规范化工作区相对路径，`targetVersion = sha256("file|" + normalizedPath + "|" + fileSha256OrAbsent)`。
  - `ShellTargetVersionResolver`：`resolvedTarget` 为工作目录与命令安全摘要，`targetVersion = sha256("shell|" + cwd + "|" + command)`。
  - 兜底解析器（`CompositeTargetVersionResolver` 内置）：对未注册专用解析器的工具，计算规范 JSON `paramsHash`、用 `SensitiveDataSanitizer` 生成无密 `paramsSummary`，`resolvedTarget = toolName`，`targetVersion = "args:" + paramsHash`。

### 2.2 `InteractionSandboxChecker` 与 `ActionReconciliationProbe`

```java
/** 在写入 DISPATCHING 之前对已批准动作执行沙箱策略预检（sableos-tool 桥接 Sandbox.enforce）。 */
public interface InteractionSandboxChecker {
  /** 违反当前白名单时抛出异常（如 SandboxViolationException），确保 0 次外发且不进入 UNKNOWN。 */
  void verifyBeforeDispatch(String toolName, String rawArgumentsJson, ResolvedTarget resolvedTarget);
}

/** 启动期对账探针：核验崩溃前已进入 DISPATCHING/UNKNOWN 的已批准动作是否存在可核验完成证据。 */
public interface ActionReconciliationProbe {
  ReconciliationResult reconcile(RunRecord run, RunInteraction interaction);

  record ReconciliationResult(
      ExecutionOutcome outcome,
      Long toolInvocationId,
      String evidenceSummary) {}
}
```

### 2.3 `InteractionStore`（由 `sableos-storage` 的 `JpaInteractionStore` 实现）

```java
public interface InteractionStore {

  void insert(RunInteraction interaction);

  Optional<RunInteraction> findById(String requestId);

  List<RunInteraction> findByRunIdOrderByCreatedAtAsc(String runId);

  Optional<RunInteraction> findPendingByRunId(String runId);

  /** 拉取所有已过期的 PENDING 请求（按 expires_at 升序，限制批量条数）。 */
  List<RunInteraction> findExpiredPending(Instant now, int limit);

  /** 启动期拉取所有处于 DISPATCHING 且 outcome=UNKNOWN 的已批准动作，供可核验对账。 */
  List<RunInteraction> findDispatchingUnknown();

  /**
   * 乐观锁 CAS：唯一允许离开 PENDING 状态的原子更新。
   * 仅当 request_id = :requestId AND status = 'PENDING' AND version = :expectedVersion 时更新并返回 true。
   */
  boolean casTransitionFromPending(
      String requestId,
      long expectedVersion,
      InteractionStatus targetStatus,
      String decidedByPrincipalId,
      String decisionPayloadJson,
      String decisionNote,
      ExecutionPhase initialExecutionPhase,
      String invalidationReason,
      Instant now);

  /** 标记批准动作即将对外投递（PRE_EXEC -> DISPATCHING, outcome=UNKNOWN），在调用外部工具前独立提交。 */
  boolean casMarkDispatching(String requestId, long expectedVersion, Instant now);

  /** 标记批准动作已确认执行完成（DISPATCHING -> COMPLETED, outcome=CONFIRMED, 绑定 tool_invocation_id）。 */
  boolean markExecutionConfirmed(
      String requestId, Long toolInvocationId, ExecutionPhase finalPhase, Instant now);

  /** 标记批准动作因门禁拦截/执行前取消/未知对账收口（写 invalidationReason 与最终 executionPhase/outcome）。 */
  boolean markExecutionClosed(
      String requestId,
      ExecutionPhase finalPhase,
      ExecutionOutcome finalOutcome,
      String invalidationReason,
      Instant now);
}
```

### 2.4 `InteractionService` 与 `AccessAuthorizer` 扩展

```java
public interface InteractionService {

  /** 查询指定运行的全部交互记录（已鉴权后调用）。 */
  List<RunInteraction> listByRunId(String runId, Principal principal);

  /**
   * 提交答复/批准/拒绝：
   * 1. 认证与授权校验（401 / 403，含 eligiblePrincipals / eligibleRoles 校验）
   * 2. 惰性到期检查（已过期则先执行 PENDING->EXPIRED CAS 再抛 409）
   * 3. 乐观锁 CAS（成功 -> 切 runs 为 RUNNING 并异步调度恢复；0 行 -> 精确比对决定决定幂等重放 200 或抛 409 冲突）
   */
  InteractionRespondResult respond(
      String requestId, InteractionDecision decision, Principal principal);

  /** 取消联动：关闭 run 上尚未离开 PENDING 的交互（或向已批准但未开始执行的动作发出取消信号）。 */
  void onRunCancelled(String runId, String cancelledByPrincipalId);

  /** 到期清扫：批量处理 now >= expiresAt 的 PENDING 交互并关闭父运行为 TIMED_OUT。 */
  int sweepExpired(int batchSize);

  /** 启动期恢复：收敛已过期的 WAITING_INPUT、校验挂起快照完整性、对 DISPATCHING/UNKNOWN 执行可核验对账。 */
  void reconcileOnStartup();
}
```

`AccessAuthorizer`（`com.sableos.core.security`）新增默认/显式方法：

```java
/** 校验主体是否有权对该交互请求做出答复或审批（未认证 401，无对象访问权或不在可答复/审批集合 403）。 */
void requireInteractionRespondAccess(Principal principal, RunRecord run, RunInteraction interaction);
```

## 3. `ReActLoop`、`ToolExecutor`、`AgentService` 与 `RunCoordinator` 挂起恢复契约

### 3.1 `SuspendedRunState` 与 `RunSuspendSignal`

```java
public record SuspendedRunState(
    int schemaVersion,
    int iterationIndex,
    int maxIterations,
    boolean pendingUserMessageAppended,
    List<ToolCallRequest> pendingToolCalls,
    int currentToolCallIndex,
    List<CompletedToolCallResult> completedToolResults,
    String waitingRequestId,
    long expectedSessionHistoryVersion,
    long activeBudgetMs,
    long activeElapsedMs,
    long suspendedAtEpochMs,
    ToolGrantSnapshot toolGrant) {

  public static final int CURRENT_SCHEMA_VERSION = 1;

  public record CompletedToolCallResult(
      String toolCallId, String toolName, ToolResult result) {}

  public record ToolGrantSnapshot(
      Set<String> directTools,
      Set<String> delegatableTools,
      Set<String> discoverableCatalog,
      Set<String> revokedTools) {}
}

/** 协作式挂起信号：仅在交互运行路径内部由 ToolExecutor 透传至 ReActLoop，绝不直接暴露给外部调用方。 */
public final class RunSuspendSignal extends RuntimeException {
  private final InteractionType interactionType;
  private final ToolCallRequest toolCall;
  private final InteractionQuestionPayload questionPayload; // QUESTION 非空
  private final ResolvedTarget resolvedTarget;              // APPROVAL 非空
  private final String promptPayloadJson;
  // ... getters
}
```

### 3.2 `ReActLoop` 挂起与恢复方法

- 保留既有 `public String run(Session session, String userMessage, Profile profile)` 签名与行为不变（同步/CLI/定时回归零破坏）。
- 新增面向运行协调器的可执行结果方法：
  ```java
  public sealed interface ReActOutcome permits ReActOutcome.Finished, ReActOutcome.Suspended {
    record Finished(String reply) implements ReActOutcome {}
    record Suspended(SuspendedRunState state, RunSuspendSignal signal) implements ReActOutcome {}
  }

  public ReActOutcome runInterruptible(Session session, String userMessage, Profile profile);

  public ReActOutcome resume(
      Session session,
      Profile profile,
      SuspendedRunState suspendedState,
      RunInteraction resolvedInteraction);
  ```
- **挂起流程**：
  1. `ReActLoop` 捕获 `RunSuspendSignal` 时，确保当前轮已完成的前序工具结果已追加进 `session`，构造 `SuspendedRunState` 并返回 `ReActOutcome.Suspended`。
  2. `AgentService`（仍处于条纹 `ReentrantLock` 内）先调用 `sessionStore.save(session)`（获取最新 `historyVersion` 写入快照），再交由 `RunCoordinator` 原子落 `run_interactions(PENDING)` + `runs(WAITING_INPUT)` + 发布 `RUN_WAITING`，然后 `finally` **释放条纹锁并退出虚拟工作线程**。
- **恢复流程（`resume`）**：
  1. `AgentService.resume(...)` 重新获取同一 `sessionId` 的条纹 `ReentrantLock`（等待锁耗时计入剩余活动预算），执行 `refreshFromStore(session)`。
  2. 校验 `session.historyVersion() == suspendedState.expectedSessionHistoryVersion()` 与 `schemaVersion == 1`；不匹配直接失败（`RESUME_STATE_INVALID`）。
  3. 依据 `resolvedInteraction.status()` 处理 `pendingToolCalls.get(currentToolCallIndex)`：
     - `ANSWERED` → 构造格式化答复 `ToolResult.success(...)`，补写 `tool_invocations(execution_mode=REAL)`（关联原 `runId`/`toolCallId`），追加到 `session`；
     - `DENIED` → 写 `tool_invocations(execution_mode=DENIED)`，向 `session` 追加 `ToolResult.failure("审批已拒绝：...", false)`；
     - `APPROVED` → 进入 `ToolExecutor.executeApproved(...)`：依次执行「取消复核 → `TargetVersionResolver` 实时复核 → 021 `ToolAuthorizationService` 实时复核 → `InteractionSandboxChecker` 预检 → 落 `DISPATCHING/UNKNOWN` → `tool.execute(...)` → 落 `tool_invocations` 与 `CONFIRMED`」。若目标漂移触发重新审批，再次返回 `ReActOutcome.Suspended`（原批准标记失效，新目标执行 0 次）。
  4. 继续执行本轮剩余 `pendingToolCalls`（自 `currentToolCallIndex + 1` 起）及后续迭代（自 `iterationIndex + 1` 至 `maxIterations - 1`）。

### 3.3 `RunStore` 扩展契约

在 018 既有 `RunStore` 上追加（保留原有方法不变）：

```java
/** 条件更新 RUNNING -> WAITING_INPUT，并保存 waiting_request_id 与 suspended_state_json。 */
boolean markWaiting(
    String runId,
    String waitingRequestId,
    String suspendedStateJson,
    long lastSeq,
    Instant updatedAt);

/** 条件更新 WAITING_INPUT -> RUNNING（清 waiting_request_id、更新新活动段 deadlineAt）。 */
boolean resumeFromWaiting(
    String runId,
    String expectedWaitingRequestId,
    Instant newSegmentDeadlineAt,
    Instant updatedAt);

/** 查指定会话当前是否正处于 WAITING_INPUT（用于跨入口/跨进程 SessionBusyGuard）。 */
Optional<RunRecord> findWaitingBySessionId(String sessionId);

/** 启动期查所有 WAITING_INPUT 运行用于到期与状态完整性校验。 */
List<RunRecord> findAllWaiting();
```

## 4. `RunEventType.RUN_WAITING` 与 `RUN_RESUMED` 事件载荷契约

沿用 018 的 `RunEvent(eventId, runId, sessionId, traceId, seq, type, timestamp, payload)` 信封格式与单调递增 `seq`（与 `RUN_ACCEPTED`、`TEXT_DELTA`、`TOOL_STARTED`、`TOOL_FINISHED`、`RUN_TERMINAL` 共享同一序号序列）：

| `type` | `payload` 字段 | 语义与安全约束 |
| --- | --- | --- |
| `RUN_WAITING` | `requestId` (string), `interactionType` (`"QUESTION"`\|`"APPROVAL"`), `toolCallId` (string), `toolName` (string), `prompt` (string, 脱敏), `options` (string[], 仅 QUESTION), `allowNote` (boolean), `logicalTarget` (string\|null), `resolvedTarget` (string\|null, 脱敏), `targetVersion` (string\|null), `paramsHash` (string\|null), `paramsSummary` (string\|null, 无密 ≤ 512 字符), `expiresAt` (ISO-8601), `activeElapsedMs` (long), `remainingActiveBudgetMs` (long) | 挂起已落库后发布；紧接着释放工作线程与会话写入锁；不泄露任何原始密钥/凭据 |
| `RUN_RESUMED` | `requestId` (string), `interactionType` (`"QUESTION"`\|`"APPROVAL"`), `decisionStatus` (`"ANSWERED"`\|`"APPROVED"`\|`"DENIED"`), `decidedByPrincipalId` (string), `resumedAt` (ISO-8601), `activeElapsedMs` (long), `remainingActiveBudgetMs` (long), `segmentDeadlineAt` (ISO-8601) | 恢复任务重新拿到会话锁准备继续原 `runId` 时发布；消费方据此退出等待态并恢复实时流渲染 |

- 未实现 022 的旧 018 SSE 消费方按 018 前向兼容规则静默跳过 `RUN_WAITING`/`RUN_RESUMED` 直到 `RUN_TERMINAL`，零破坏。

## 5. `InteractionTools` 与 `ToolSandboxWiringTest` 兼容性契约

- `UserInteraction` 保留 `String ask(String question)`，新增 `default String askStructured(String prompt, List<String> options, boolean allowNote)`（默认回落 `ask(prompt)`）。
- `InteractionTools.askUser` 扩展可选参数：
  ```java
  @Tool(name = "ask_user", description = "向当前用户提出结构化问题（可选提供选项与补充说明）并等待其回答")
  public String askUser(
      @ToolParam(required = true, description = "要问用户的问题") String question,
      @ToolParam(required = false, description = "可选的候选项列表") List<String> options,
      @ToolParam(required = false, description = "是否允许用户填写补充说明，默认 true") Boolean allowNote)
  ```
- 同步更新 `sableos-tool/src/test/java/com/sableos/tool/sandbox/ToolSandboxWiringTest.java` 的 `EXEMPTIONS`：
  - 将原键 `"com.sableos.tool.builtin.InteractionTools.askUser(java.lang.String)"` 更新为 `"com.sableos.tool.builtin.InteractionTools.askUser(java.lang.String, java.util.List, java.lang.Boolean)"`；
  - 理由保持明确：「仅走本地终端交互或在显式开启 Web 交互时触发运行挂起，不产生文件、进程或网络动作，没有涉外目标可供校验」。
