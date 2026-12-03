# Contract: 上下文预算内核契约（`com.sableos.core.prompt`）

> 所有类型均位于 `sableos-core` 模块的 `com.sableos.core.prompt` 包下，**不依赖任何其他 `com.sableos.*` 模块**（满足 `ArchitectureTest` 红线）。所有语法遵守 PMD 6.55 `targetJdk=17` 约束（可用 `record`、`sealed` 与 `instanceof` 模式变量，禁止 Java 18–21 语法）。

## 1. 预算策略与估算器

### 1.1 `ContextBudgetPolicy`

```java
package com.sableos.core.prompt;

import java.time.Duration;
import java.util.Map;

/**
 * 上下文预算策略（不可变）。
 *
 * @param defaultWindowTokens 未知/未声明模型的保守默认上下文窗口（>= 256，默认 8192）
 * @param reserveOutputTokens 默认预留输出 token（>= 1，默认 1024）
 * @param maxOutputReserveRatio 预留输出占模型窗口的最大比例（(0, 0.8]，默认 0.25）
 * @param safetyMarginRatio 已知模型估算安全余量倍率（>= 1.0，默认 1.10）
 * @param unknownModelSafetyMultiplier 未知模型额外保守倍率（>= 1.0，默认 1.20）
 * @param perToolResultMaxTokens 单条工具结果直接内联进上下文的上限（>= 64，默认 1024）
 * @param perToolResultMaxShare 单条工具结果最多占用可编排预算 F 的比例（(0, 1.0]，默认 0.40）
 * @param snippetHeadChars 超预算工具结果受控片段的头部保留字符数（>= 64，默认 400）
 * @param snippetTailChars 超预算工具结果受控片段的尾部保留字符数（>= 0，默认 200）
 * @param refCacheTtl 派生缓存 TTL（可空表示跟随 034 默认保留策略，默认 24h）
 * @param summaryEnabled 是否启用 Phase 2 会话摘要（Phase 1 默认 false，Phase 2 默认 true）
 * @param summaryTriggerRatio 未覆盖历史占可编排预算 F 达到该比例时触发摘要（(0, 1.0]，默认 0.70）
 * @param minUnitsToSummarize 触发摘要所需的最小未覆盖历史单元数（>= 2，默认 4）
 * @param keepRecentUnits 摘要后保留原样的最近历史单元数（>= 1，默认 2）
 * @param summaryMaxTokens 单次摘要目标最大 token（>= 64，默认 512）
 * @param modelWindows 按模型名显式覆盖的上下文窗口映射（model -> ModelWindowConfig）
 */
public record ContextBudgetPolicy(
    int defaultWindowTokens,
    int reserveOutputTokens,
    double maxOutputReserveRatio,
    double safetyMarginRatio,
    double unknownModelSafetyMultiplier,
    int perToolResultMaxTokens,
    double perToolResultMaxShare,
    int snippetHeadChars,
    int snippetTailChars,
    Duration refCacheTtl,
    boolean summaryEnabled,
    double summaryTriggerRatio,
    int minUnitsToSummarize,
    int keepRecentUnits,
    int summaryMaxTokens,
    Map<String, ModelWindowOverride> modelWindows) {

  public record ModelWindowOverride(
      int contextWindowTokens, Integer reserveOutputTokens, Double safetyMarginRatio) {}

  public static ContextBudgetPolicy defaults() { /* ... */ }
}
```

### 1.2 `TokenEstimator`

```java
package com.sableos.core.prompt;

import com.sableos.core.tool.SableTool;
import java.util.List;

/**
 * Token 估算与真实用量校准契约。实现必须线程安全且不在阻塞 I/O 外层持有 synchronized。
 */
public interface TokenEstimator {

  /** 估算一段文本在目标模型下的 token 数（已包含安全倍率与校准系数）。 */
  int estimateText(String providerName, String modelName, String text);

  /** 返回未乘在线校准系数的原始启发式估算值，供收到真实 Usage 时计算观察比率。 */
  int estimateRawHeuristic(String text);

  /** 估算本次可用工具定义（名称、描述、JSON schema）的 token 占用。 */
  int estimateToolSchemas(String providerName, String modelName, List<SableTool> tools);

  /**
   * 用真实 Provider 返回的 promptTokens 校准该模型的估算倍率（EMA 平滑并做上下界钳位）。
   * actualPromptTokens <= 0 或 rawHeuristicTokens <= 0 时忽略。
   */
  void recordActualUsage(
      String providerName, String modelName, int rawHeuristicTokens, int actualPromptTokens);

  /** 是否已针对该模型收到至少一次真实用量校准。 */
  boolean isCalibrated(String providerName, String modelName);
}
```

## 2. 预算明细与超限异常

### 2.1 `BudgetBreakdown`

```java
package com.sableos.core.prompt;

import java.util.List;

/**
 * 单次上下文组装的预算分配快照（可观测、可断言、用于 TC-019-01 / TC-019-02）。
 */
public record BudgetBreakdown(
    String providerName,
    String modelName,
    boolean knownModel,
    boolean calibrated,
    int modelWindowTokens,
    int reservedOutputTokens,
    int availableInputTokens,
    int systemPromptTokens,
    int coreMemoryTokens,
    int toolSchemasTokens,
    int currentTaskTokens,
    int framingTokens,
    int summaryTokens,
    int historyTokens,
    int totalEstimatedInputTokens,
    int trimmedUnitCount,
    int referencedToolResultCount,
    boolean exceeded,
    int overflowTokens,
    List<String> adjustableSources) {

  /** 必需输入合计（永不截断）：system + coreMemory + toolSchemas + currentTask + framing。 */
  public int mandatoryInputTokens() {
    return systemPromptTokens
        + coreMemoryTokens
        + toolSchemasTokens
        + currentTaskTokens
        + framingTokens;
  }

  /** 估算总占用（输入 + 预留输出）；正常发送前恒满足 <= modelWindowTokens。 */
  public int totalWithReservedOutput() {
    return totalEstimatedInputTokens + reservedOutputTokens;
  }
}
```

### 2.2 `BudgetExceededException`

```java
package com.sableos.core.prompt;

import java.util.List;

/**
 * 必需输入加预留输出超过模型窗口上限时抛出（FR-004）。
 *
 * <p>抛出本异常时，本轮严禁发起 ProviderService.chat(...) 调用。
 * 在 018 RunCoordinator 内映射为 RunStatus.FAILED（errorCode = CONTEXT_BUDGET_EXCEEDED）；
 * 在同步 Web 入口经 GlobalExceptionHandler 映射为 HTTP 400（5 字段 ApiResponse）。
 */
public final class BudgetExceededException extends RuntimeException {

  public static final String ERROR_CODE = "CONTEXT_BUDGET_EXCEEDED";

  private final BudgetBreakdown breakdown;
  private final List<String> adjustableSources;

  public BudgetExceededException(
      BudgetBreakdown breakdown, List<String> adjustableSources, String message) {
    super(message);
    this.breakdown = breakdown;
    this.adjustableSources = List.copyOf(adjustableSources);
  }

  public BudgetBreakdown breakdown() {
    return breakdown;
  }

  /** 按 token 占比降序排列的可调整来源标识，如 ["currentTask", "systemPrompt", "coreMemory", "toolSchemas", "reservedOutput"]。 */
  public List<String> adjustableSources() {
    return adjustableSources;
  }
}
```

## 3. 工具结果引用契约（Phase 1）

### 3.1 `ToolResultRefStatus`、`ToolResultRef` 与 `ToolResultRefContent`

```java
package com.sableos.core.prompt;

import java.time.Instant;

public enum ToolResultRefStatus {
  /** 派生缓存有效，直接可读。 */
  AVAILABLE,
  /** 派生缓存已失效或被 034 清理，已自动回退读取原始工具返回记录或原始会话历史。 */
  FALLBACK_RAW_RECORD,
  /** 派生缓存已过期且原始记录按保留策略不可再查。 */
  EXPIRED,
  /** 引用源不可访问或原文缺失。 */
  UNAVAILABLE
}

public record ToolResultRef(
    String refId,
    String sessionId,
    String runId,
    Long toolInvocationId,
    String toolCallId,
    int messageIndex,
    String toolName,
    int originalChars,
    int originalTokensEst,
    String snippetText,
    String contentSha256,
    String storageKind,
    String artifactId,
    ToolResultRefStatus status,
    Instant createdAt,
    Instant expiresAt) {}

public record ToolResultRefContent(
    ToolResultRef metadata,
    ToolResultRefStatus effectiveStatus,
    String content,
    int offsetChars,
    int returnedChars,
    int totalChars,
    boolean hasMore,
    String unavailableReason) {}
```

### 3.2 `ToolResultRefStore`

```java
package com.sableos.core.prompt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 超预算工具结果引用的持久化与受权回查端口（由 sableos-storage 实现）。
 *
 * <p>所有读操作都必须以 sessionId 为必选过滤条件，杜绝跨会话越权读取。
 */
public interface ToolResultRefStore {

  /**
   * 按 (sessionId, messageIndex) 幂等登记或复用已有引用。
   * 不会修改 sessions.messages_json 或 tool_invocations.result_json。
   */
  ToolResultRef getOrCreate(CreateToolResultRefCommand command);

  /** 查询同一会话下的全部结果引用元数据（按创建时间倒序）。 */
  List<ToolResultRef> listBySession(String sessionId);

  /** 按会话与引用 ID 查询元数据；跨会话返回 Optional.empty()。 */
  Optional<ToolResultRef> find(String sessionId, String refId);

  /**
   * 按会话与引用 ID 分页读取完整原始工具返回内容：
   * 1. 若派生缓存有效，直接读取并返回 AVAILABLE；
   * 2. 若派生缓存过期或已被 034 清理，回退查询原会话历史/工具审计记录并返回 FALLBACK_RAW_RECORD；
   * 3. 若源头也不可访问，返回 EXPIRED / UNAVAILABLE 与可读 unavailableReason（不抛 NPE、不返回伪造空串）。
   */
  Optional<ToolResultRefContent> readContent(
      String sessionId, String refId, int offsetChars, int maxChars);

  /** 由 034 TemporaryArtifactRegistry 清理回调调用：将关联 artifactId 的派生缓存置空并标 CACHE_EXPIRED，不删原文。 */
  int markCacheExpiredByArtifactId(String artifactId);

  record CreateToolResultRefCommand(
      String sessionId,
      String runId,
      Long toolInvocationId,
      String toolCallId,
      int messageIndex,
      String toolName,
      String originalContent,
      int originalTokensEst,
      String snippetText,
      Instant expiresAt) {}
}
```

## 4. 版本化会话摘要契约（Phase 2）

### 4.1 `SessionSummaryStatus` 与 `SessionSummary`

```java
package com.sableos.core.prompt;

import java.time.Instant;

public enum SessionSummaryStatus {
  ACTIVE,
  SUPERSEDED,
  INVALIDATED,
  FAILED
}

public record SessionSummary(
    Long id,
    String sessionId,
    int summaryVersion,
    long historyVersion,
    int coveredUntilIndex,
    String coveredDigest,
    String summaryText,
    int summaryTokens,
    SessionSummaryStatus status,
    String runId,
    Long llmCallId,
    String errorMessage,
    Instant createdAt,
    Instant updatedAt) {}
```

### 4.2 `SessionSummaryStore` 与 `SessionSummarizer`

```java
package com.sableos.core.prompt;

import com.sableos.core.profile.Profile;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import java.util.List;
import java.util.Optional;

public interface SessionSummaryStore {

  /** 查询会话当前最新一条 ACTIVE 摘要。 */
  Optional<SessionSummary> findLatestActive(String sessionId);

  /** 查询会话的全部摘要审计记录（含 ACTIVE / SUPERSEDED / INVALIDATED / FAILED，按版本号倒序）。 */
  List<SessionSummary> listBySession(String sessionId);

  /** 在单事务内将旧 ACTIVE 置为 SUPERSEDED，并持久化新 ACTIVE 摘要（summaryVersion 自增）。 */
  SessionSummary saveActive(SaveActiveSummaryCommand command);

  /** 持久化一条 FAILED 摘要审计记录；严禁修改或删除先前的 ACTIVE 摘要。 */
  SessionSummary recordFailure(RecordSummaryFailureCommand command);

  /** 将已失效的 ACTIVE 摘要标记为 INVALIDATED（例如重启后发现 coveredDigest 不匹配）。 */
  void markInvalidated(Long summaryId, String reason);

  record SaveActiveSummaryCommand(
      String sessionId,
      long historyVersion,
      int coveredUntilIndex,
      String coveredDigest,
      String summaryText,
      int summaryTokens,
      String runId,
      Long llmCallId) {}

  record RecordSummaryFailureCommand(
      String sessionId,
      long historyVersion,
      int attemptedCoveredUntilIndex,
      String attemptedCoveredDigest,
      String runId,
      Long llmCallId,
      String errorMessage) {}
}

public interface SessionSummarizer {

  /**
   * 基于既有有效摘要（可空）与新增待覆盖历史片段生成新摘要。
   * 实现必须通过 ProviderService.chat(...) 发起调用（落 llm_calls 审计并携带当前 RunContext.runId()），
   * 且严禁向任何长期记忆存储写入数据。
   */
  SummaryGenerationResult summarize(
      Session session,
      Profile profile,
      SessionSummary previousActive,
      List<SessionMessage> messagesToCover,
      int targetCoveredUntilIndex,
      int maxSummaryTokens);

  record SummaryGenerationResult(
      boolean success, String summaryText, int summaryTokens, Long llmCallId, String errorMessage) {}
}
```

## 5. `PromptBuilder` 与 `ReActLoop` 扩展契约

### 5.1 `PromptBuildResult`

```java
package com.sableos.core.prompt;

import com.sableos.core.provider.ProviderRequest;
import java.util.List;

/**
 * 预算驱动上下文组装的输出包。
 */
public record PromptBuildResult(
    ProviderRequest request,
    BudgetBreakdown breakdown,
    int rawHeuristicPromptTokens,
    List<ToolResultRef> toolResultRefs,
    SessionSummary appliedSummary) {}
```

### 5.2 `PromptBuilder` 扩展

- **向后兼容**：保留既有 `PromptBuilder(ContextLoader, ToolCatalog, MemoryProvider)`、`PromptBuilder(ContextLoader, ToolCatalog, MemoryProvider, ZoneId)` 与 `public ProviderRequest build(Session session, Profile profile)`。
- **新主构造器**：接收 `(ContextLoader, ToolCatalog, MemoryProvider, ZoneId, ContextBudgetPolicy, TokenEstimator, ToolResultRefStore, SessionSummaryStore, SessionSummarizer)`（后三者可为 `null` 以支持单测或 Phase 1 仅装配引用存储）。
- **新主方法**：
  - `public PromptBuildResult buildWithBudget(Session session, Profile profile)`
  - `public PromptBuildResult buildWithBudget(Session session, Profile profile, ContextBudgetPolicy overridePolicy)`
- **不变量**：
  1. `CoreMemory`（`memoryProvider.memorySection(profile)`）恒计入必需段，绝不截断；
  2. `breakdown.totalWithReservedOutput() <= breakdown.modelWindowTokens()` 恒成立，否则在返回前抛出 `BudgetExceededException`；
  3. 调用前后 `session.messages()` 的内容与长度恒不变。

### 5.3 `ReActLoop` 协同契约

```text
for each iteration in 0 .. maxIterations-1:
  1. PromptBuildResult built = promptBuilder.buildWithBudget(session, profile);
     // 若必需输入超限，此处直接抛 BudgetExceededException，绝不调用 providerService.chat
  2. ProviderResponse response = providerService.chat(session.id(), profile, built.request());
  3. if (response.usage() != null && response.usage().promptTokens() != null):
       tokenEstimator.recordActualUsage(
           profile.provider().name(),
           profile.provider().model(),
           built.rawHeuristicPromptTokens(),
           response.usage().promptTokens());
  4. session.appendAssistantMessage(response);
  5. 若无 toolCalls 返回正文；否则按既有 ToolExecutor 顺序执行并原样 session.appendToolResult(...)
```
