# Core Contracts: `com.sableos.core.recovery.*`、审计、事件与配置契约

> 本文定义 `032-provider-failure-recovery` 在 `sableos-core` 暴露的全部中立 Java 契约（零 `provider`/`storage`/`web`/`tool`/`cli`/`boot` 反向依赖，严格遵守 `ArchitectureTest` 红线与 PMD 6.55 `targetJdk=17` 语法边界），以及 `RunEventType.RECOVERY_STAGE`、`LlmCallAuditor`、`ReActLoop` 与 `sableos.provider.recovery.*` 配置契约。

## 1. 核心枚举与分类结果（`com.sableos.core.recovery`）

```java
package com.sableos.core.recovery;

import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.Objects;

/** 确定性模型故障分类（对应 llm_calls.failure_category）。 */
public enum FailureCategory {
  /** 上游临时限流（HTTP 429 非欠费配额耗尽、DashScope Throttling 等）。 */
  RATE_LIMIT,
  /** 上游拒绝输入过长（context_length_exceeded、413、DashScope 超长参数等）。 */
  CONTEXT_TOO_LONG,
  /** 上游输出因最大长度被截断（FinishReason.LENGTH 或流式工具参数截断）。 */
  OUTPUT_TRUNCATED,
  /** 不可恢复故障（401/403 鉴权权限、400 Schema 错误、404、欠费、5xx、网络断连、未知/含糊错误）。 */
  UNRECOVERABLE
}

/** 触发模型尝试或决策记录的恢复动作（对应 llm_calls.recovery_action 与 RECOVERY_STAGE）。 */
public enum RecoveryAction {
  /** 正常初始模型尝试（attemptIndex = 1）。 */
  NONE,
  /** 因 RATE_LIMIT 经受控可取消等待后的重试尝试。 */
  RETRY_AFTER_BACKOFF,
  /** 因 CONTEXT_TOO_LONG 经 019 有界压缩/裁剪后的重试尝试。 */
  COMPRESS_AND_RETRY,
  /** CONTEXT_TOO_LONG 恢复过程中由 019 SessionSummarizer 发起的摘要辅助调用。 */
  SUMMARY_COMPRESSION,
  /** 因 OUTPUT_TRUNCATED（仅纯文本无残缺工具调用）发起的续写尝试。 */
  CONTINUE_TRUNCATED,
  /** 仅用于决策与事件：明确终止恢复，不发起追加模型调用。 */
  ABORT
}

/** 标准化恢复原因码（面向事件、审计与终态诊断，绝不泄露密钥或敏感原文）。 */
public enum RecoveryReasonCode {
  RATE_LIMIT_RETRY_AFTER,
  RATE_LIMIT_MISSING_HINT_BOUNDED_WAIT,
  RATE_LIMIT_MISSING_HINT_FAIL_FAST,
  WAIT_EXCEEDS_BUDGET,
  WAIT_EXCEEDS_MAX_CAP,
  CANCELLED_BEFORE_RECOVERY,
  CANCELLED_DURING_WAIT,
  DEADLINE_EXCEEDED,
  AUTH_OR_PERMISSION_ERROR,
  INVALID_REQUEST_OR_SCHEMA,
  QUOTA_OR_BILLING_EXHAUSTED,
  UPSTREAM_SERVER_OR_AMBIGUOUS_ERROR,
  UNKNOWN_ERROR,
  RECOVERY_DISABLED,
  CATEGORY_DISABLED,
  RECOVERY_EXHAUSTED,
  CONTEXT_TOO_LONG_COMPRESSING,
  MANDATORY_CONTENT_EXCEEDS_BUDGET,
  COMPRESSION_NO_PROGRESS,
  PURE_TEXT_TRUNCATED,
  EMPTY_TEXT_TRUNCATED,
  INCOMPLETE_TOOL_CALL,
  CONTINUATION_EXCEEDS_BUDGET,
  RECOVERED
}

/**
 * 确定性故障分类结果（实现 Serializable，便于安全挂载在 ProviderFailureException 上且通过 SpotBugs SE_BAD_FIELD）。
 */
public record ClassifiedProviderFailure(
    FailureCategory category,
    Integer httpStatus,
    String providerErrorCode,
    Duration retryAfter,
    boolean retryAfterPresent,
    Integer reportedContextWindowTokens,
    boolean safeToContinue,
    RecoveryReasonCode reasonCode,
    String safeMessage)
    implements Serializable {

  @Serial private static final long serialVersionUID = 1L;

  public ClassifiedProviderFailure {
    Objects.requireNonNull(category, "category 不能为空");
    Objects.requireNonNull(reasonCode, "reasonCode 不能为空");
    if (retryAfter != null && retryAfter.isNegative()) {
      retryAfter = Duration.ZERO;
    }
    safeMessage = (safeMessage == null) ? "" : safeMessage;
  }
}
```

## 2. 跨模块 SPI：`ProviderErrorClassifier` 与 `RecoverySleeper`

### 2.1 `ProviderErrorClassifier`（由 `sableos-provider` 的 `SpringAiProviderErrorClassifier` 实现）

```java
package com.sableos.core.recovery;

import com.sableos.core.provider.ProviderResponse;

/**
 * 跨协议确定性故障与截断分类器（依赖倒置：core 定义接口，provider 模块实现）。
 *
 * <p>任何无法归入明确可恢复规则的异常或响应，一律返回 {@link FailureCategory#UNRECOVERABLE}。
 */
public interface ProviderErrorClassifier {

  /** 分类上游异常（HTTP 响应异常、SDK 异常、传输异常、Mock 注入异常）。 */
  ClassifiedProviderFailure classifyFailure(
      String providerName, String providerType, Throwable error);

  /**
   * 分类已返回的模型响应是否属于输出截断或含残缺工具调用。
   *
   * <p>正常完成（STOP / 完整合法 TOOL_CALLS）返回 {@code null}；
   * {@code FinishReason.LENGTH} 或检测到非法/残缺工具调用 JSON 返回对应的 {@link ClassifiedProviderFailure}。
   *
   * @param observedToolCallDeltaInStream 流式聚合期间是否收到过任何 tool_calls 分片（即使未能拼出完整对象）
   */
  ClassifiedProviderFailure classifyResponse(
      String providerName,
      String providerType,
      ProviderResponse response,
      boolean observedToolCallDeltaInStream);
}
```

### 2.2 `RecoverySleeper` 与 `InterruptibleRecoverySleeper`

```java
package com.sableos.core.recovery;

import com.sableos.core.run.CancellationToken;
import java.time.Duration;
import java.time.Instant;

/**
 * 可取消的有界等待端口（解耦真实等待与测试可控时钟推进）。
 */
public interface RecoverySleeper {

  /**
   * 等待至多 {@code duration}（且不超过 {@code deadlineAt}）。
   *
   * @return {@code true} 表示正常等满且未取消、未越过 {@code deadlineAt}；
   *         {@code false} 表示等待前或等待期间收到取消、线程中断或到达 {@code deadlineAt}
   */
  boolean await(Duration duration, Instant deadlineAt, CancellationToken cancellationToken);
}
```

**生产实现 `InterruptibleRecoverySleeper` 硬约束（AGENTS §5.2）**：
- 注入 `Clock`，内部持有 `private final ReentrantLock lock = new ReentrantLock();` 与 `private final Condition woken = lock.newCondition();`（**严禁使用 `synchronized` 或 `Object.wait`**，确保 JDK 21 虚拟线程绝不钉住载体线程）；
- 进入等待前向 `cancellationToken.onCancel(this::signalWakeup)` 注册一次性回调，在 `finally` 中关闭注销；
- 每次循环重新计算剩余纳秒 `remaining = min(targetInstant - clock.instant(), deadlineAt - clock.instant())`，若 `cancellationToken.isCancelled()` 或 `clock.instant() >= deadlineAt` 立即返回 `false`；
- 收到 `InterruptedException` 时恢复中断标记并立即返回 `false`。

## 3. 策略、决策与上下文传递

### 3.1 `RecoveryPolicy` 与 `RecoveryDecision`

```java
package com.sableos.core.recovery;

import java.time.Duration;
import java.util.Objects;

public enum MissingHintStrategy {
  /** 按配置的 defaultWaitMs 做有界等待（仍受 maxWait 与剩余活动预算双重约束）。 */
  BOUNDED_WAIT,
  /** 缺失可信等待提示时直接结束，不等待、不重试。 */
  FAIL_FAST
}

public record RecoveryPolicy(
    boolean enabled,
    int maxRecoveriesPerStep,
    Duration minRemainingBudget,
    Duration fallbackStepBudget,
    RateLimitPolicy rateLimit,
    ContextTooLongPolicy contextTooLong,
    OutputTruncatedPolicy outputTruncated) {

  public record RateLimitPolicy(
      boolean enabled,
      MissingHintStrategy missingHintStrategy,
      Duration defaultWait,
      Duration maxWait) {}

  public record ContextTooLongPolicy(
      boolean enabled, double shrinkRatio, boolean allowSummary) {}

  public record OutputTruncatedPolicy(
      boolean enabled, int maxOverlapChars, int minOverlapChars) {}

  public static RecoveryPolicy disabledDefaults() {
    return new RecoveryPolicy(
        false,
        1,
        Duration.ofMillis(500),
        Duration.ofSeconds(60),
        new RateLimitPolicy(
            true, MissingHintStrategy.BOUNDED_WAIT, Duration.ofSeconds(1), Duration.ofSeconds(10)),
        new ContextTooLongPolicy(true, 0.75, true),
        new OutputTruncatedPolicy(true, 128, 4));
  }

  public RecoveryPolicy {
    if (maxRecoveriesPerStep < 0 || maxRecoveriesPerStep > 3) {
      throw new IllegalArgumentException("maxRecoveriesPerStep 必须在 0..3 之间");
    }
    Objects.requireNonNull(minRemainingBudget, "minRemainingBudget 不能为空");
    Objects.requireNonNull(fallbackStepBudget, "fallbackStepBudget 不能为空");
    Objects.requireNonNull(rateLimit, "rateLimit 不能为空");
    Objects.requireNonNull(contextTooLong, "contextTooLong 不能为空");
    Objects.requireNonNull(outputTruncated, "outputTruncated 不能为空");
    if (minRemainingBudget.isNegative() || fallbackStepBudget.isNegative() || fallbackStepBudget.isZero()) {
      throw new IllegalArgumentException("预算时长必须合法且大于等于 0");
    }
    if (rateLimit.defaultWait().isNegative()
        || rateLimit.maxWait().isNegative()
        || rateLimit.defaultWait().compareTo(rateLimit.maxWait()) > 0) {
      throw new IllegalArgumentException("rateLimit.defaultWait 不能大于 maxWait 且不能为负");
    }
    if (contextTooLong.shrinkRatio() < 0.30 || contextTooLong.shrinkRatio() > 0.95) {
      throw new IllegalArgumentException("contextTooLong.shrinkRatio 必须在 [0.30, 0.95] 之间");
    }
    if (outputTruncated.maxOverlapChars() < 16 || outputTruncated.minOverlapChars() < 1) {
      throw new IllegalArgumentException("outputTruncated 重叠窗口参数非法");
    }
  }
}

/** 单次恢复评估决策记录（用于 RECOVERY_STAGE 事件与结构化日志）。 */
public record RecoveryDecision(
    int turn,
    int attemptIndex,
    int recoveriesUsedBefore,
    int maxRecoveriesPerStep,
    FailureCategory category,
    RecoveryAction action,
    RecoveryReasonCode reasonCode,
    Duration plannedWait,
    Duration remainingBudget,
    boolean shouldProceed,
    String safeMessage) {}
```

### 3.2 `ProviderAttemptContext`（普通 `ThreadLocal`，严禁 `InheritableThreadLocal`）

```java
package com.sableos.core.recovery;

/**
 * 传递当前物理模型尝试的 attemptIndex 与 recoveryAction 至 SpringAiProviderServiceImpl，
 * 以便 append-only 写入 llm_calls 审计而不破坏 ProviderService 既有方法签名。
 *
 * <p>内部使用普通 ThreadLocal（严禁 InheritableThreadLocal，AGENTS.md §5.2），
 * close 时严格恢复调用前原值（支持 019 SessionSummarizer 嵌套打开）。
 */
public final class ProviderAttemptContext {

  public record AttemptMeta(int attemptIndex, RecoveryAction recoveryAction) {}

  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  public static AttemptMeta currentOrDefault() { /* 无上下文返回 (1, RecoveryAction.NONE) */ }

  public static Scope open(int attemptIndex, RecoveryAction recoveryAction) { /* try-with-resources */ }
}
```

## 4. `ContinuationDeltaDeduplicator` 与 `ProviderRecoveryCoordinator`

### 4.1 `ContinuationDeltaDeduplicator`

```java
package com.sableos.core.recovery;

import com.sableos.core.provider.StreamDeltaConsumer;

/**
 * OUTPUT_TRUNCATED 纯文本续写时的流式增量去重过滤器。
 *
 * <p>仅在续写开头缓冲至多 min(prefix.length(), maxOverlapChars) 字符以检测并剥离与已交付前缀尾部重复的片段，
 * 随后直通推送净新增文本（确保已流式展示的文本绝不因续写重复展示）。
 */
public final class ContinuationDeltaDeduplicator implements StreamDeltaConsumer {

  public ContinuationDeltaDeduplicator(
      String deliveredPrefix,
      int maxOverlapChars,
      int minOverlapChars,
      StreamDeltaConsumer delegate);

  @Override
  public void onTextDelta(String text, boolean streaming);

  /** 流结束后刷新剩余缓冲中的净新增文本，返回本次续写最终净新增正文 C_net。 */
  public String finishAndGetNetNewText();
}
```

### 4.2 `ProviderRecoveryCoordinator` 与 `ProviderRecoveryAbortException`

```java
package com.sableos.core.recovery;

import com.sableos.core.profile.Profile;
import com.sableos.core.prompt.PromptBuildResult;
import com.sableos.core.prompt.PromptBuilder;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.StreamDeltaConsumer;
import com.sableos.core.session.Session;

/**
 * 步骤级模型故障恢复编排器（由 ReActLoop 在每轮模型步骤调用）。
 *
 * <p>不变量：
 * 1. 每模型步骤跨所有故障原因合计最多发起 policy.maxRecoveriesPerStep() 次自动恢复；
 * 2. 绝不跨 Provider 切换，绝不执行工具，绝不修改 Session 既有前序轮次；
 * 3. 绝不直接发布 RUN_TERMINAL，仅发布非终态 RECOVERY_STAGE，由 018 RunCoordinator 收敛唯一终态。
 */
public final class ProviderRecoveryCoordinator {

  public record StepExecutionResult(
      ProviderResponse response,
      PromptBuildResult finalPromptBuild,
      int attemptsUsed,
      boolean recovered) {}

  public StepExecutionResult executeModelStep(
      int turn,
      Session session,
      Profile profile,
      StreamDeltaConsumer deltaConsumer);
}

/** 恢复明确中止时抛出的类型化异常（由 018 RunCoordinator 映射至唯一终态 FAILED 与可读 terminalReason）。 */
public final class ProviderRecoveryAbortException extends RuntimeException {
  @Serial private static final long serialVersionUID = 1L;

  private final FailureCategory failureCategory;
  private final RecoveryReasonCode reasonCode;
  private final ClassifiedProviderFailure classifiedFailure;

  public FailureCategory failureCategory() { ... }
  public RecoveryReasonCode reasonCode() { ... }
  public ClassifiedProviderFailure classifiedFailure() { ... }
}
```

## 5. 既有核心接口的向后兼容扩展

### 5.1 `ProviderFailureException`（`com.sableos.core.provider`）

- 保留原 2 参构造器 `ProviderFailureException(String message, Throwable cause)`（`classifiedFailure = null`）；
- 追加 3 参构造器 `ProviderFailureException(String message, Throwable cause, ClassifiedProviderFailure classifiedFailure)` 与访问器 `public ClassifiedProviderFailure classifiedFailure()`；
- `GlobalExceptionHandler` 继续将未捕获的 `ProviderFailureException` / `ProviderRecoveryAbortException` 映射为固定 5 字段 `ApiResponse`（对外不回显原始上游内部细节或密钥）。

### 5.2 `LlmCallAuditEntry`、`LlmCallAuditor` 与 `RunAuditReader`

- `LlmCallAuditEntry`（`com.sableos.core.provider`，018 引入）在末尾兼容扩展三项可选审计字段：
  ```java
  public record LlmCallAuditEntry(
      String sessionId,
      String runId,
      Integer attemptIndex,
      String provider,
      String model,
      Usage usage,
      FinishReason finishReason,
      FailureCategory failureCategory,
      RecoveryAction recoveryAction,
      boolean success,
      String errorMessage,
      long durationMs) {

    /** 兼容 018 原 9 参构造器。 */
    public LlmCallAuditEntry(
        String sessionId,
        String runId,
        Integer attemptIndex,
        String provider,
        String model,
        Usage usage,
        boolean success,
        String errorMessage,
        long durationMs) {
      this(sessionId, runId, attemptIndex, provider, model, usage,
          null, null, null, success, errorMessage, durationMs);
    }
  }
  ```
- `LlmCallAuditor` 保留既有 7 参签名与 018 `default void record(LlmCallAuditEntry entry)` 与 020 8 参 `default` 重载，零破坏。
- `RunAuditReader.LlmCallAuditRecord`（`com.sableos.core.run`）补齐 `FinishReason finishReason`、`FailureCategory failureCategory`、`RecoveryAction recoveryAction` 只读字段（保留向后兼容构造器），使重启后按 `runId` 对账能直接断言两次尝试各自的分类、动作、耗时与用量。

### 5.3 `ReActLoop` 集成契约

- 保留既有 `ReActLoop(ProviderService, PromptBuilder, ToolExecutor)` 构造器（默认挂载 `RecoveryPolicy.disabledDefaults()`，保证 001–031 单测零改动）；
- 新增重载构造器注入 `ProviderRecoveryCoordinator`；
- 每轮模型调用改为 `StepExecutionResult step = recoveryCoordinator.executeModelStep(i + 1, session, profile, deltaConsumer)`：
  - 若成功返回 `step.response()`：执行 019 `tokenEstimator.recordActualUsage(...)`，追加 `session.appendAssistantMessage(step.response())`，并按既有/021/022 `ToolExecutor` 执行工具；
  - 若抛 `BudgetExceededException` / `ProviderRecoveryAbortException` / `ProviderFailureException` / `RunCancelledException` / `RunTimedOutException`：直接上抛至 `RunCoordinator` 收敛为唯一终态，**不追加残缺响应到 `session`，不调用 `toolExecutor`**。

## 6. `RunEventType.RECOVERY_STAGE` 事件载荷契约

沿用 018 的 `RunEvent(eventId, runId, sessionId, traceId, seq, RunEventType.RECOVERY_STAGE, timestamp, payload)` 与单调递增 `seq`：

```json
{
  "eventId": "evt_01j...",
  "runId": "run_01j...",
  "sessionId": "web:user-a:daily-report",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "seq": 3,
  "type": "RECOVERY_STAGE",
  "timestamp": "2026-12-03T10:15:32.000Z",
  "payload": {
    "turn": 1,
    "attemptIndex": 1,
    "nextAttemptIndex": 2,
    "stage": "WAITING",
    "failureCategory": "RATE_LIMIT",
    "recoveryAction": "RETRY_AFTER_BACKOFF",
    "reasonCode": "RATE_LIMIT_RETRY_AFTER",
    "waitMs": 2000,
    "remainingBudgetMs": 5000,
    "message": "上游限流，按 Retry-After 等待 2000ms 后发起第 2 次尝试"
  }
}
```

| `payload` 字段 | 类型 | 必填 | 约束与语义 |
| --- | --- | :---: | --- |
| `turn` | `int` | 是 | 1-based ReAct 轮次 |
| `attemptIndex` | `int` | 是 | 触发本阶段事件的当前/刚结束尝试序号（从 `1` 起） |
| `nextAttemptIndex` | `Integer\|null` | 否 | 计划发起的下一次尝试序号（`ABORTED` 与 `RECOVERED` 时为 `null`） |
| `stage` | `string` | 是 | 枚举：`WAITING` / `COMPRESSING` / `CONTINUING` / `RECOVERED` / `ABORTED` |
| `failureCategory` | `string` | 是 | `FailureCategory.name()` |
| `recoveryAction` | `string` | 是 | `RecoveryAction.name()` |
| `reasonCode` | `string` | 是 | `RecoveryReasonCode.name()` |
| `waitMs` | `Long\|null` | 否 | 仅 `WAITING` 阶段非空，单位毫秒 |
| `remainingBudgetMs` | `long` | 是 | 决策时刻 `max(0, deadlineAt - clock.instant())`（毫秒） |
| `message` | `string` | 是 | 经 `SensitiveDataSanitizer` 脱敏与 CRLF 净化的简明说明（≤ 240 字符） |

> **前向兼容与单终态守恒**：`RECOVERY_STAGE` 恒为非终态事件；未适配 032 的 018 SSE 客户端自动记录 `lastSeq` 并静默跳过，继续等待后续 `TEXT_DELTA` 与唯一 `RUN_TERMINAL`。

## 7. 配置契约：`sableos.provider.recovery.*`

绑定类：`com.sableos.boot.provider.ProviderRecoveryProperties`（`@ConfigurationProperties(prefix = "sableos.provider.recovery")`），启动期执行 `validate()` 失败快校验。

```yaml
sableos:
  provider:
    recovery:
      enabled: false                          # 显式开启条件（默认 false；开启后生效）
      max-recoveries-per-step: 1              # 每受影响模型步骤最多自动恢复次数（默认 1，范围 0..3）
      min-remaining-budget-ms: 500            # 恢复尝试前必须保留的最小执行余量（ms，>= 0）
      fallback-step-budget-ms: 60000          # 无 018 RunContext 时的局部步骤预算（ms，> 0）
      rate-limit:
        enabled: true                         # 是否允许 RATE_LIMIT 恢复
        missing-hint-strategy: BOUNDED_WAIT   # BOUNDED_WAIT | FAIL_FAST
        default-wait-ms: 1000                 # 缺 Retry-After 且 BOUNDED_WAIT 时的默认等待（ms）
        max-wait-ms: 10000                    # 单次限流等待硬上限（ms，>= default-wait-ms）
      context-too-long:
        enabled: true                         # 是否允许 CONTEXT_TOO_LONG 恢复
        shrink-ratio: 0.75                    # 激进预算窗口收缩比例（[0.30, 0.95]）
        allow-summary: true                   # 是否允许调用 019 SessionSummarizer
      output-truncated:
        enabled: true                         # 是否允许纯文本 OUTPUT_TRUNCATED 续写
        max-overlap-chars: 128                # 流式去重最大重叠检测窗口（>= 16）
        min-overlap-chars: 4                  # 重叠去重最小匹配字符数（>= 1）
```
