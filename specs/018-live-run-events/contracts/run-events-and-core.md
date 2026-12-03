# Core & Event Contracts: `com.sableos.core.{run,security,provider,tool}`

> 本契约定义 `sableos-core` 对外与跨模块复用的接口、值对象与事件协议。所有类型严格遵守 `ArchitectureTest` 红线（零反向依赖 `provider`/`storage`/`web`/`tool`/`cli`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

## 1. 安全与可信身份底座（`com.sableos.core.security`）

> 018 落地，供 019、022、024–031、034 直接复用。

```java
package com.sableos.core.security;

public enum PrincipalType {
  USER,
  ADMIN,
  SERVICE,
  LOCAL_OPERATOR,
  ANONYMOUS
}

public enum SessionVisibility {
  PROTECTED,
  UNPROTECTED;

  public String dbValue() {
    return this == PROTECTED ? "protected" : "unprotected";
  }
}

public record Principal(
    String id,
    PrincipalType type,
    Set<String> roles,
    Set<String> allowedAgents) {

  public static final Principal ANONYMOUS =
      new Principal("anonymous", PrincipalType.ANONYMOUS, Set.of(), Set.of());

  public Principal {
    roles = (roles == null) ? Set.of() : Set.copyOf(roles);
    allowedAgents = (allowedAgents == null) ? Set.of() : Set.copyOf(allowedAgents);
  }

  public boolean isAuthenticated() {
    return type != null && type != PrincipalType.ANONYMOUS && id != null && !id.isBlank();
  }

  public boolean isAdmin() {
    return type == PrincipalType.ADMIN || roles.contains("ADMIN");
  }
}
```

### 1.1 `PrincipalContext`（普通 `ThreadLocal`，严禁 `InheritableThreadLocal`）

```java
public final class PrincipalContext {
  // private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();
  public static Principal current();                      // 无上下文时返回 Principal.ANONYMOUS
  public static Principal currentOrNull();                // 供 RuntimeContextSnapshot 精准捕获与恢复
  public static Scope open(Principal principal);          // try-with-resources，close 时恢复原值
  public static void clear();
}
```

### 1.2 `AuthenticationResolver` 与 `AccessAuthorizer`

```java
public interface AuthenticationResolver {
  /** 从请求凭证映射中解析可信主体；凭证缺失返回 ANONYMOUS；凭证存在但非法/过期抛 UnauthenticatedException。 */
  Principal resolve(CredentialSource source);

  interface CredentialSource {
    String header(String name);
    Object attribute(String name); // 例如 jakarta.servlet.request.X509Certificate
  }
}

public enum SessionAction {
  READ,
  RUN,
  WRITE,
  ARCHIVE
}

public enum RunAction {
  SUBSCRIBE,
  READ,
  CANCEL
}

public interface AccessAuthorizer {
  /** 新入口必调：要求已验证非匿名主体，否则抛 UnauthenticatedException(401)。 */
  Principal requireAuthenticated(Principal principal);

  /** 核验主体对指定会话的访问权限；受保护会话在任何入口（含旧入口）未认证抛 401，非归属且无显式授权抛 403。 */
  void requireSessionAccess(Principal principal, Session session, SessionAction action);

  /** 列表过滤判定：绝不向未认证或非归属主体暴露他人 protected 会话。 */
  boolean canViewSession(Principal principal, Session session);

  /** 核验主体对指定运行的订阅/查询/取消权限；未认证抛 401，越权抛 403。 */
  void requireRunAccess(Principal principal, RunRecord run, RunAction action);
}

public final class UnauthenticatedException extends RuntimeException { ... } // -> HTTP 401
public final class ForbiddenException extends RuntimeException { ... }       // -> HTTP 403
```

### 1.3 `SensitiveDataSanitizer`

```java
public final class SensitiveDataSanitizer {
  public SensitiveDataSanitizer(Collection<String> configuredSecrets);

  /** 脱敏任意文本中的已配置密钥字面量与常见凭据正则（替换为 "[REDACTED]"）。 */
  public SanitizeResult sanitize(String raw);

  /** 面向日志的脱敏 + CRLF 净化（末步保持 String.replaceAll("[\\r\\n]", "_") 形态以通过 findsecbugs）。 */
  public String sanitizeForLog(String raw);

  /** 为 TOOL_STARTED 生成参数安全摘要（仅顶层键与脱敏截断 <= 120 字符预览，不输出原文密钥）。 */
  public ToolArgumentSummary summarizeArguments(String toolName, String argumentsJson);

  /** 为 TOOL_FINISHED 生成获准安全摘要（脱敏 + 规整空白 + 截断 <= 240 字符，不输出原文凭据）。 */
  public ToolResultSummary summarizeToolResult(String toolName, ToolResult result);

  public record SanitizeResult(String text, boolean redacted) {}
  public record ToolArgumentSummary(List<String> keys, String preview, boolean redacted) {}
  public record ToolResultSummary(String summary, boolean truncated, boolean redacted) {}
}
```

## 2. 运行与事件底座（`com.sableos.core.run`）

```java
package com.sableos.core.run;

public enum RunStatus {
  ACCEPTED,
  RUNNING,
  WAITING_INPUT, // 022 预留
  COMPLETED,
  FAILED,
  TIMED_OUT,
  CANCELLED;

  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == TIMED_OUT || this == CANCELLED;
  }
}

public enum RunMode {
  NORMAL,
  PREFLIGHT // 030 预留
}

public enum RunEventType {
  RUN_ACCEPTED,
  TEXT_DELTA,
  TOOL_STARTED,
  TOOL_FINISHED,
  RUN_WAITING,    // 022 预留
  RUN_RESUMED,    // 022 预留
  RECOVERY_STAGE, // 032 预留
  RUN_TERMINAL;

  public boolean isTerminal() {
    return this == RUN_TERMINAL;
  }
}

public record RunEvent(
    String eventId,
    String runId,
    String sessionId,
    String traceId,
    long seq,
    RunEventType type,
    Instant timestamp,
    Map<String, Object> payload) {

  public RunEvent {
    payload = (payload == null) ? Map.of() : Map.copyOf(payload);
  }
}
```

### 2.1 事件 JSON Schema 与前向兼容规则

每条事件序列化为 JSON 对象（SSE `data:` 字段）：

```json
{
  "eventId": "evt_01j...",
  "runId": "run_01j...",
  "sessionId": "web:user-a:assistant",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "seq": 2,
  "type": "TEXT_DELTA",
  "timestamp": "2026-12-03T10:15:30.123Z",
  "payload": {
    "text": "第一段正文",
    "turn": 1,
    "streaming": true
  }
}
```

各事件 `payload` 精确字段约定：

| `type` | `payload` 必填/可选字段 | 语义 |
| --- | --- | --- |
| `RUN_ACCEPTED` | `entryPoint` (string), `profileName` (string), `status` (`"ACCEPTED"`), `deadlineAt` (ISO-8601), `parentRunId` (string\|null) | 恒为 `seq = 1`；告知消费方 `runId` 与受理时固化的截止时刻 |
| `TEXT_DELTA` | `text` (string, 非空), `turn` (int, 1-based), `streaming` (boolean: 真实流式为 `true`，非流式整段交付为 `false`) | 真实流式按上游 chunk 实时交付；非流式 Provider 仅交付一次整段正文，绝不伪造分段 |
| `TOOL_STARTED` | `toolCallId` (string, 非空), `toolName` (string), `turn` (int), `argumentKeys` (string[]), `argumentPreview` (string, 脱敏 ≤ 120 字符), `redacted` (boolean) | 工具开始执行前发布；`toolCallId` 与 `TOOL_FINISHED` 及 `tool_invocations.tool_call_id` 严格一致 |
| `TOOL_FINISHED` | `toolCallId` (string, 非空), `toolName` (string), `turn` (int), `success` (boolean), `durationMs` (long), `summary` (string, 脱敏 ≤ 240 字符), `truncated` (boolean), `redacted` (boolean) | 工具结束并落审计后发布；绝不包含未筛选的工具原文或凭据 |
| `RUN_TERMINAL` | `status` (`"COMPLETED"`\|`"FAILED"`\|`"TIMED_OUT"`\|`"CANCELLED"`), `terminalReason` (string), `errorMessage` (string\|null, 脱敏), `partialOutputIncomplete` (boolean), `finishedAt` (ISO-8601) | 每次运行**有且仅有一条**；`COMPLETED` 必在 `sessionStore.save(session)` 成功后发布；非完成终态且已推送过文本时 `partialOutputIncomplete = true` |

**前向兼容跳过规则（Edge Case 3）**：
- 消费方（管理台 SSE 客户端、未来 CLI/SDK 客户端）按字符串解析 `type`：
  - 若 `type === "RUN_TERMINAL"` → 进入终态收敛并停止等待；
  - 若 `type` 属于当前消费方已识别的非终态类型（`RUN_ACCEPTED` / `TEXT_DELTA` / `TOOL_STARTED` / `TOOL_FINISHED`）→ 按定义渲染；
  - 若 `type` 为未知字符串（例如后续 022/023/032 新增的 `RUN_WAITING` / `RECOVERY_STAGE` / `CHILD_RUN_STARTED` 等）→ **不得抛错或中断流，记录/更新 `lastSeq` 后静默跳过该事件，继续等待后续事件与 `RUN_TERMINAL`**。

### 2.2 `CancellationToken`、`RunContext` 与 `RuntimeContextSnapshot`

```java
public final class CancellationToken {
  public enum Cause { NONE, USER_CANCELLED, TIMED_OUT }

  public boolean isCancelled();
  public Cause cause();
  /** 首次取消返回 true 并触发所有已注册回调（如 dispose 上游 HTTP 流、中断执行线程）；重复调用幂等返回 false。 */
  public boolean cancel(Cause cause);
  /** 注册一次性中断回调；若注册时已取消，立即同步执行回调。内部使用 ReentrantLock，不持锁执行回调。 */
  public AutoCloseable onCancel(Runnable callback);
  /** 若已取消则按 cause 抛 RunCancelledException 或 RunTimedOutException。 */
  public void throwIfCancelled();
}

public final class RunContext {
  // private static final ThreadLocal<RunContext> CURRENT = new ThreadLocal<>();
  public String runId();
  public String parentRunId();
  public String sessionId();
  public String entryPoint();
  public RunMode mode();
  public Instant deadlineAt();
  public CancellationToken cancellationToken();
  public RunEventSink eventSink();
  public boolean hasEmittedText();
  public void markTextEmitted();

  public static RunContext current();         // 无上下文返回 null
  public static String currentRunId();        // 无上下文返回 null
  public static Scope open(RunContext ctx);   // try-with-resources，close 恢复原值
}

public record RuntimeContextSnapshot(
    TraceSnapshot trace,
    Profile profile,
    String toolAgentName,
    Principal principal,
    RunContext runContext) {

  /** 在提交线程一次性捕获 5 个 ThreadLocal（严禁依赖 InheritableThreadLocal）。 */
  public static RuntimeContextSnapshot capture();

  /** 在目标线程安装 5 个上下文，close 时逐一恢复为安装前原值。 */
  public Scope openInCurrentThread();

  public Runnable wrapRunnable(Runnable task);
  public <T> Callable<T> wrapCallable(Callable<T> task);

  public interface Scope extends AutoCloseable {
    @Override void close();
  }
}
```

### 2.3 `RunEventSink`、`RunEventBus`、`RunStore`、`RunAuditReader` 与 `RunCoordinator`

```java
public interface RunEventSink {
  RunEvent emit(RunEventType type, Map<String, Object> payload);
}

public interface RunEventSubscriber extends AutoCloseable {
  /** 非阻塞入队；返回 false 表示慢消费者队列溢出，由 RunEventBus 摘除并关闭。 */
  boolean offer(RunEvent event);
  void closeOnOverflow();
  @Override void close();
}

public final class RunEventBus {
  public RunEventBus(int defaultQueueCapacity);
  public AutoCloseable subscribe(String runId, RunEventSubscriber subscriber);
  public void publish(RunEvent event);
  public void closeRun(String runId);
}

public record RunRecord(
    String runId,
    String sessionId,
    String parentRunId,
    String profileName,
    String entryPoint,
    RunMode mode,
    String ownerPrincipalId,
    String traceId,
    RunStatus status,
    String terminalReason,
    String errorMessage,
    boolean partialOutputIncomplete,
    long lastSeq,
    Instant acceptedAt,
    Instant startedAt,
    Instant deadlineAt,
    Instant finishedAt,
    Instant updatedAt) {}

public interface RunStore {
  void insert(RunRecord record);
  Optional<RunRecord> findById(String runId);
  /** 条件更新 ACCEPTED -> RUNNING（仅当仍为 ACCEPTED 时生效）。 */
  boolean markRunning(String runId, Instant startedAt);
  /**
   * 单终态条件 CAS：仅当 status IN ('ACCEPTED','RUNNING','WAITING_INPUT') 时更新并返回 true；
   * 若已被并发置为终态则返回 false。
   */
  boolean transitionToTerminal(
      String runId,
      RunStatus terminalStatus,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant finishedAt);
  /** 启动期孤儿收敛：将上次进程遗留的 ACCEPTED/RUNNING 全部置为 FAILED(RESTART_INTERRUPTED)。 */
  int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage);
}

public interface RunAuditReader {
  RunAuditSnapshot readByRunId(String runId);

  record RunAuditSnapshot(
      String runId,
      List<LlmCallAuditRecord> llmCalls,
      List<ToolInvocationAuditRecord> toolInvocations) {}

  record LlmCallAuditRecord(
      long id,
      String sessionId,
      String runId,
      boolean runAssociationAvailable,
      Integer attemptIndex,
      String provider,
      String model,
      Usage usage,
      String traceId,
      boolean success,
      String errorMessage,
      long durationMs,
      Instant createdAt) {}

  record ToolInvocationAuditRecord(
      long id,
      String sessionId,
      String runId,
      boolean runAssociationAvailable,
      String toolCallId,
      String executionMode,
      String toolName,
      boolean success,
      String errorMessage,
      long durationMs,
      String traceId,
      Instant createdAt) {}
}
```

## 3. 既有核心接口的向后兼容扩展（`provider` / `tool` / `session` / `agent`）

### 3.1 `ProviderService` 与 `LlmCallAuditor`

```java
// com.sableos.core.provider.StreamDeltaConsumer
@FunctionalInterface
public interface StreamDeltaConsumer {
  void onTextDelta(String text, boolean streaming);
}

// com.sableos.core.provider.ProviderService（追加 default 方法，原 chat 不变）
default ProviderResponse chatStream(
    String sessionId,
    Profile profile,
    ProviderRequest request,
    StreamDeltaConsumer deltaConsumer,
    CancellationToken cancellationToken) {
  if (cancellationToken != null) {
    cancellationToken.throwIfCancelled();
  }
  ProviderResponse response = chat(sessionId, profile, request);
  if (deltaConsumer != null && response.content() != null && !response.content().isEmpty()) {
    deltaConsumer.onTextDelta(response.content(), false);
  }
  return response;
}

// com.sableos.core.provider.LlmCallAuditEntry
public record LlmCallAuditEntry(
    String sessionId,
    String runId,
    Integer attemptIndex,
    String provider,
    String model,
    Usage usage,
    boolean success,
    String errorMessage,
    long durationMs) {}

// com.sableos.core.provider.LlmCallAuditor（保留原 7 参方法，追加 default 重载）
default void record(LlmCallAuditEntry entry) {
  record(
      entry.sessionId(),
      entry.provider(),
      entry.model(),
      entry.usage(),
      entry.success(),
      entry.errorMessage(),
      entry.durationMs());
}
```

### 3.2 `ToolInvocationAuditor` 与 `ToolExecutor`

```java
// com.sableos.core.tool.ToolExecutionMode
public enum ToolExecutionMode {
  REAL,
  SIMULATED, // 030 预留
  SKIPPED,   // 021/029 预留
  DENIED     // 021/029 预留
}

// com.sableos.core.tool.ToolInvocationAuditEntry
public record ToolInvocationAuditEntry(
    String sessionId,
    String runId,
    String toolCallId,
    ToolExecutionMode executionMode,
    String toolName,
    String inputJson,
    String resultJson,
    boolean success,
    String errorMessage,
    long durationMs) {}

// com.sableos.core.tool.ToolInvocationAuditor（保留原 7 参方法，追加 default 重载）
default void record(ToolInvocationAuditEntry entry) {
  record(
      entry.sessionId(),
      entry.toolName(),
      entry.inputJson(),
      entry.resultJson(),
      entry.success(),
      entry.errorMessage(),
      entry.durationMs());
}
```

- `ToolExecutor.execute(String sessionId, ToolCallRequest call)` 保持既有签名不变；内部读取 `RunContext.current()`：
  - 若 `call.id()` 为空，生成稳定调用标识并统一用于事件与审计；
  - 执行前通过 `RunEventSink` 发布 `TOOL_STARTED`（脱敏参数摘要）；
  - 执行后通过 `ToolInvocationAuditor.record(ToolInvocationAuditEntry)` 写入 `run_id`、`tool_call_id`、`execution_mode='REAL'`；
  - 落库完成后发布 `TOOL_FINISHED`（经 `SensitiveDataSanitizer.summarizeToolResult` 筛选后的安全摘要）。

### 3.3 `Session` 与 `SessionManager` 扩展

- `Session` 新增只读属性 `ownerPrincipalId()`（可空）、`visibility()`（`SessionVisibility`，缺省 `UNPROTECTED`）、`historyVersion()`（`long`，缺省 `0`），**保留**既有 4 参构造与 8 参 `rehydrate(...)`（新增 11 参 `rehydrate(...)` 重载）。
- `SessionManager` 保留全部既有方法签名，新增 `default` 方法：
  - `openOwned(String channel, String userId, String profileName, OpenIntent intent, String ownerPrincipalId, SessionVisibility visibility)`
  - `listRecentVisible(int limit, String status, Principal principal)`（在 `JpaSessionManager` 中下推 SQL，利用索引 `idx_sessions_owner_profile_status_active`，确保不泄露其他用户的 `protected` 会话）。
