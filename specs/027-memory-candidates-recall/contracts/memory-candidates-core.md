# Core & Backend Contracts: `com.sableos.core.memory.*` 与 `LongTermMemoryStore` 扩展

> 所有核心契约位于 `sableos-core` 模块 `com.sableos.core.memory` 包下，**对 `sableos-memory`、`sableos-storage`、`sableos-web`、`sableos-provider`、`sableos-tool`、`sableos-boot` 保持零反向依赖**（满足 `ArchitectureTest` 红线）。所有代码遵守 PMD 6.55 `targetJdk=17` 语法边界。

---

## 1. 枚举与值对象（`com.sableos.core.memory`）

```java
package com.sableos.core.memory;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * core 侧长期记忆作用域（解耦 sableos-core 与 sableos-memory 既有 MemoryScope）。
 * sableos-memory 中的 MemoryScope 保持原包名与枚举值不变，保证既有测试零破坏。
 */
public enum MemoryFactScope {
  CORE,
  ARCHIVAL
}

/** 记忆候选与事实分类。 */
public enum MemoryCategory {
  PREFERENCE,
  CONVENTION,
  FACT,
  CONSTRAINT,
  OTHER
}

/** 候选审核与提交状态机。 */
public enum CandidateStatus {
  PENDING,
  WRITING,
  APPROVED,
  REJECTED,
  EXPIRED,
  PENDING_RECONCILIATION;

  public boolean isTerminal() {
    return this == APPROVED || this == REJECTED || this == EXPIRED;
  }
}

/** 两阶段写入细分阶段，用于精确区分「提交前失败（可安全重试）」与「提交后失联（必进对账）」。 */
public enum CandidateWriteStage {
  NONE,
  PRE_SUBMIT,
  SUBMITTING,
  CONFIRMED,
  DEDUPLICATED,
  FAILED_RETRYABLE,
  AMBIGUOUS,
  RECONCILED
}

/** 敏感数据命中策略。 */
public enum SensitiveExtractionPolicy {
  SKIP,
  FLAG_FOR_REVIEW
}

/**
 * AGENT.md frontmatter `memory_extraction` 配置值对象（不可变）。
 * 默认关闭；RunMode.PREFLIGHT 由内核硬排除，不受配置放开。
 */
public record MemoryExtractionConfig(
    boolean enabled,
    String providerName,
    String model,
    Set<String> allowedChannels,
    Set<String> allowedVisibilities,
    Integer defaultTtlDays,
    int maxCandidatesPerRun,
    SensitiveExtractionPolicy sensitivePolicy) {

  public static final int DEFAULT_MAX_CANDIDATES = 5;
  public static final int HARD_MAX_CANDIDATES = 20;

  public MemoryExtractionConfig {
    allowedChannels = (allowedChannels == null) ? Set.of() : Set.copyOf(allowedChannels);
    allowedVisibilities =
        (allowedVisibilities == null) ? Set.of() : Set.copyOf(allowedVisibilities);
    if (maxCandidatesPerRun <= 0) {
      maxCandidatesPerRun = DEFAULT_MAX_CANDIDATES;
    } else if (maxCandidatesPerRun > HARD_MAX_CANDIDATES) {
      maxCandidatesPerRun = HARD_MAX_CANDIDATES;
    }
    sensitivePolicy =
        (sensitivePolicy == null) ? SensitiveExtractionPolicy.FLAG_FOR_REVIEW : sensitivePolicy;
  }

  public static MemoryExtractionConfig disabled() {
    return new MemoryExtractionConfig(
        false, null, null, Set.of(), Set.of(), null, DEFAULT_MAX_CANDIDATES,
        SensitiveExtractionPolicy.FLAG_FOR_REVIEW);
  }
}

/**
 * 长期记忆条目的来源、时效、作废与幂等关联元信息（所有字段均允许为 null 以兼容旧手工记忆）。
 */
public record MemoryFactMetadata(
    String candidateId,
    String correlationId,
    String sourceRunId,
    String sourceSessionId,
    MemoryCategory category,
    Instant expiresAt,
    String confirmedBy,
    Instant confirmedAt,
    Instant invalidatedAt,
    String invalidatedBy) {

  public static MemoryFactMetadata empty() {
    return new MemoryFactMetadata(null, null, null, null, null, null, null, null, null, null);
  }

  public boolean isInvalidated() {
    return invalidatedAt != null;
  }

  public boolean isExpiredAt(Instant now) {
    return expiresAt != null && !expiresAt.isAfter(now);
  }
}

/** 结构化长期记忆条目视图（用于按需召回打分、过期核心标注、来源核对与授权作废）。 */
public record MemoryEntryRecord(
    String entryId,
    String profileName,
    MemoryFactScope scope,
    String content,
    Instant createdAt,
    MemoryFactMetadata metadata,
    Double backendRelevanceScore) {

  public boolean isInvalidated() {
    return metadata != null && metadata.isInvalidated();
  }

  public boolean isExpiredAt(Instant now) {
    return metadata != null && metadata.isExpiredAt(now);
  }
}

/** 记忆候选实体值对象（含来源 018 鉴权快照与确认审计记录）。 */
public record MemoryCandidate(
    String id,
    String profileName,
    String sourceRunId,
    String sourceSessionId,
    String sourceOwnerPrincipalId,
    String sourceVisibility,
    Long extractionLlmCallId,
    String extractionTraceId,
    String factSummary,
    String approvedContent,
    MemoryCategory category,
    MemoryFactScope suggestedScope,
    MemoryFactScope targetScope,
    String factFingerprint,
    String correlationId,
    CandidateStatus status,
    CandidateWriteStage writeStage,
    String writtenEntryId,
    boolean sensitiveFlagged,
    String statusReason,
    int attemptCount,
    Instant suggestedExpiresAt,
    Instant expiresAt,
    String reviewedBy,
    Instant reviewedAt,
    Instant createdAt,
    Instant updatedAt) {}

/** 按需召回查询参数。 */
public record MemoryRecallQuery(
    String taskText,
    int maxArchivalEntries,
    int maxArchivalChars,
    Instant now) {}
```

---

## 2. 确定性关联键与指纹契约（`MemoryCorrelationIds`）

```java
package com.sableos.core.memory;

/**
 * 确定性关联键与重复指纹计算（无状态纯函数，严禁使用随机 UUID）。
 */
public final class MemoryCorrelationIds {

  private MemoryCorrelationIds() {}

  /**
   * 同一候选在同一目标 Agent 与同一 scope 下生成恒定的 64 位小写 hex SHA-256。
   * 格式：sha256(candidateId + ":" + profileName + ":" + targetScope.name())
   */
  public static String forCandidate(
      String candidateId, String profileName, MemoryFactScope targetScope) { /* ... */ }

  /**
   * 规范化重复事实指纹：NFKC + 去首尾空白 + 连续空白折叠单空格 + Locale.ROOT 小写。
   * 格式：sha256(profileName + ":" + targetScope.name() + ":" + normalizedContent)
   */
  public static String factFingerprint(
      String profileName, MemoryFactScope targetScope, String content) { /* ... */ }
}
```

---

## 3. 核心端口接口（`sableos-core` 定义，跨模块实现）

### 3.1 `MemoryCandidateStore`（由 `sableos-storage` 的 `JpaMemoryCandidateStore` 实现）

```java
package com.sableos.core.memory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MemoryCandidateStore {

  MemoryCandidate insert(MemoryCandidate candidate);

  Optional<MemoryCandidate> findById(String candidateId);

  /** 按 Agent 隔离查找单条候选；跨 Agent 返回 Optional.empty()。 */
  Optional<MemoryCandidate> findByProfileAndId(String profileName, String candidateId);

  List<MemoryCandidate> listByProfile(String profileName, CandidateStatus statusFilter, int limit);

  List<MemoryCandidate> listBySourceRunId(String sourceRunId);

  /** 查询同一 Agent + 指纹下已确认（APPROVED）的候选，辅助去重。 */
  Optional<MemoryCandidate> findApprovedByFingerprint(String profileName, String factFingerprint);

  /** 将已到期的 PENDING 候选条件切换为 EXPIRED（WHERE status='PENDING' AND expires_at <= :now）。 */
  int expirePendingBefore(Instant now);

  /**
   * 条件 CAS：PENDING -> WRITING（Stage 1 预声明，write_stage = PRE_SUBMIT，attempt_count + 1）。
   * 仅当当前状态为 PENDING 时生效并返回 true。
   */
  boolean claimForWrite(
      String candidateId,
      MemoryFactScope targetScope,
      String approvedContent,
      MemoryCategory category,
      Instant expiresAt,
      String factFingerprint,
      String correlationId,
      String reviewedBy,
      Instant reviewedAt);

  /** 条件 CAS：PENDING_RECONCILIATION -> WRITING（仅在探针权威返回 NOT_FOUND 时允许安全重试）。 */
  boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now);

  /** Stage 2a：WRITING(PRE_SUBMIT) -> WRITING(SUBMITTING)，发往后端前独立提交。 */
  boolean markSubmitting(String candidateId, Instant now);

  /** 提交前确证未写入：WRITING(PRE_SUBMIT) -> PENDING(FAILED_RETRYABLE)。 */
  boolean rollbackToRetryablePending(String candidateId, String reason, Instant now);

  /** 写入成功或对账命中：WRITING / PENDING_RECONCILIATION -> APPROVED。 */
  boolean markApproved(
      String candidateId,
      CandidateWriteStage stage,
      String writtenEntryId,
      String statusReason,
      Instant now);

  /** 发现同指纹有效事实，跳过后端追加直接收敛：PENDING -> APPROVED(DEDUPLICATED)。 */
  boolean markDeduplicatedApproved(
      String candidateId,
      MemoryFactScope targetScope,
      String approvedContent,
      MemoryCategory category,
      Instant expiresAt,
      String factFingerprint,
      String correlationId,
      String existingEntryId,
      String reviewedBy,
      Instant reviewedAt);

  /** 提交后回执丢失或重启发现遗留 SUBMITTING：-> PENDING_RECONCILIATION(AMBIGUOUS)。 */
  boolean markPendingReconciliation(String candidateId, String reason, Instant now);

  /** 保持 PENDING_RECONCILIATION，仅刷新最近一次对账诊断原因与 updatedAt。 */
  boolean recordReconciliationIndeterminate(String candidateId, String reason, Instant now);

  /** 条件 CAS：PENDING -> REJECTED（零后端写入）。 */
  boolean markRejected(String candidateId, String reviewedBy, String reason, Instant reviewedAt);

  /** 启动期恢复扫描：返回全部 status IN ('WRITING', 'PENDING_RECONCILIATION') 的记录。 */
  List<MemoryCandidate> findUnfinishedWrites();
}
```

### 3.2 `MemoryReconciliationProbe`（由三档 `LongTermMemoryStore` 实现或适配）

```java
package com.sableos.core.memory;

/**
 * 后端写入证据核验探针：供重启恢复与显式对账判定 correlationId 是否已真实落盘。
 * 契约铁律：只有在完整且无截断地确认后端无匹配记录时，才允许返回 NOT_FOUND；
 * 任何网络失败、权限拒绝、配置禁用回查或远端分页截断，一律返回 INDETERMINATE，杜绝盲目追加。
 */
public interface MemoryReconciliationProbe {

  enum ProbeOutcome {
    FOUND,
    NOT_FOUND,
    INDETERMINATE
  }

  record ProbeResult(ProbeOutcome outcome, String entryId, String reason) {
    public static ProbeResult found(String entryId) {
      return new ProbeResult(ProbeOutcome.FOUND, entryId, null);
    }

    public static ProbeResult notFound() {
      return new ProbeResult(ProbeOutcome.NOT_FOUND, null, null);
    }

    public static ProbeResult indeterminate(String reason) {
      return new ProbeResult(ProbeOutcome.INDETERMINATE, null, reason);
    }
  }

  ProbeResult probeByCorrelationId(
      String profileName, MemoryFactScope scope, String correlationId);
}
```

### 3.3 `MemoryExtractor` 与 `PostRunMemoryExtractionListener`

```java
package com.sableos.core.memory;

import com.sableos.core.profile.Profile;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import java.util.List;

/** 终态后有界异步候选提取契约（由 sableos-memory 的 LlmMemoryExtractor + MemoryExtractionExecutor 实现）。 */
public interface MemoryExtractor {

  record ExtractionRequest(
      String runId,
      RunMode runMode,
      RunStatus terminalStatus,
      Session sessionSnapshot,
      Profile profile) {}

  enum SubmitOutcome {
    SUBMITTED,
    SKIPPED_DISABLED,
    SKIPPED_PREFLIGHT,
    SKIPPED_NON_COMPLETED,
    SKIPPED_SCOPE_EXCLUDED,
    SKIPPED_QUEUE_FULL
  }

  /** 非阻塞提交后台提取任务；绝不向上抛出异常，不影响主运行终态。 */
  SubmitOutcome submitAsync(ExtractionRequest request);

  /** 同步执行入口（供提取执行器工作线程与受控门闩集成测试调用）。 */
  List<MemoryCandidate> extractNow(ExtractionRequest request);
}

/** 供 RunCoordinator / AgentService 在主运行终态落库后触发的单向钩子接口。 */
@FunctionalInterface
public interface PostRunMemoryExtractionListener {
  void onRunTerminated(MemoryExtractor.ExtractionRequest request);
}
```

### 3.4 `MemoryConfirmationService`（供 `sableos-web` 与 `sableos-boot` 消费的统一门面）

```java
package com.sableos.core.memory;

import com.sableos.core.security.Principal;
import java.time.Instant;
import java.util.List;

/**
 * 候选审核、两阶段确认、重启对账与授权事实管理门面（全部写/删/查操作均内置 018 鉴权校验）。
 */
public interface MemoryConfirmationService {

  record ApproveCommand(
      String profileName,
      String candidateId,
      MemoryFactScope targetScope,   // 必填，CORE 或 ARCHIVAL
      String editedContent,          // 可选，null 则沿用 candidate.factSummary()
      MemoryCategory category,       // 可选
      Instant expiresAt) {}          // 可选，null 表示无过期

  record RejectCommand(String profileName, String candidateId, String reason) {}

  record CreateEntryCommand(
      String profileName,
      MemoryFactScope scope,
      String content,
      MemoryCategory category,
      Instant expiresAt) {}

  /** 列出当前主体有权查看来源的候选（按 Agent + 源会话 018 可见性过滤）。 */
  List<MemoryCandidate> listVisibleCandidates(
      Principal principal, String profileName, CandidateStatus statusFilter, int limit);

  /** 审核批准候选（幂等、防重复、两阶段提交；若已在 PENDING_RECONCILIATION 则自动走对账而非盲目追加）。 */
  MemoryCandidate approve(Principal principal, ApproveCommand command);

  /** 拒绝候选（零后端写入）。 */
  MemoryCandidate reject(Principal principal, RejectCommand command);

  /** 显式触发对账探针，尝试将 PENDING_RECONCILIATION 收敛为 APPROVED 或安全重试，无法确认则保留原态。 */
  MemoryCandidate reconcile(Principal principal, String profileName, String candidateId);

  /** 启动期自动收敛所有遗留 WRITING / PENDING_RECONCILIATION 候选。 */
  int reconcileUnfinishedOnStartup();

  /** 授权手工新增一条带来源与有效期的长期记忆。 */
  MemoryEntryRecord createEntry(Principal principal, CreateEntryCommand command);

  /** 授权作废本 Agent 下指定条目（越权 403，跨 Agent 或不存在 404）。 */
  void invalidateEntry(Principal principal, String profileName, String entryId);

  /** 列出目标 Agent 下结构化长期记忆条目（供授权用户核查来源、时效与已过期核心事实）。 */
  List<MemoryEntryRecord> listEntries(
      Principal principal, String profileName, boolean includeInvalidated);
}
```

---

## 4. 既有核心与后端接口的向后兼容扩展

### 4.1 `com.sableos.core.memory.MemoryProvider`（`sableos-core`）

```java
public interface MemoryProvider {

  /** 既有契约：返回长期记忆段文本；无记忆返回 null（或空白）。 */
  String memorySection(Profile profile);

  /**
   * 新增按需召回扩展（default 向后兼容）：
   * - CORE 分区永不截断，过期核心事实保留原文并标注 [已过期·待复核]；
   * - ARCHIVAL 分区按 query.taskText() 相关性 × 有效来源 × 未过期打分精选，过期与跨 Agent 一律排除。
   */
  default String memorySection(Profile profile, MemoryRecallQuery query) {
    return memorySection(profile);
  }
}
```

### 4.2 `com.sableos.memory.LongTermMemoryStore`（`sableos-memory`）

保留全部既有 3 个方法（`append` / `load` / `recallByKeyword`），追加带 `default` 回退的 4 个方法，同时实现 `MemoryReconciliationProbe` 适配能力：

```java
package com.sableos.memory;

import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import java.time.Instant;
import java.util.List;

public interface LongTermMemoryStore {

  // ---- 既有 3 个方法（签名与行为契约 100% 保持不变）----
  void append(String content, MemoryScope scope, String profileName);
  String load(String profileName);
  List<String> recallByKeyword(String keyword, String profileName);

  // ---- 027 向后兼容扩展 ----

  /** 带完整元信息与 correlationId 追加记忆，返回后端分配/派生的条目 ID。 */
  default String appendWithMetadata(
      String content, MemoryScope scope, String profileName, MemoryFactMetadata metadata) {
    append(content, scope, profileName);
    return null;
  }

  /** 读取指定 Agent 的结构化记忆条目（默认返回空列表供旧测试替身兼容）。 */
  default List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
    return List.of();
  }

  /** 按 correlationId 回查后端是否已真实持久化该候选写入（默认保守返回 INDETERMINATE）。 */
  default MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
      String profileName, MemoryScope scope, String correlationId) {
    return MemoryReconciliationProbe.ProbeResult.indeterminate(
        "当前存储后端未实现 correlationId 回查探针");
  }

  /** 授权作废目标 Agent 下的指定条目（仅允许影响 profileName 匹配项）；返回是否实际作废。 */
  default boolean invalidateEntry(
      String profileName, String entryId, String operatorId, Instant invalidatedAt) {
    return false;
  }
}
```

- **`MarkdownMemoryStore` / `SqliteMemoryStore` / `Mem0MemoryStore`** 全部重写上述 4 个扩展方法：
  - `MemoryTools` (`save_memory` / `recall_memory`) 继续调用 `MemoryService.remember(...)` / `recall(...)`，行为与旧格式记录 100% 兼容；
  - `MemoryServiceImpl` 在调用 `store` 前始终以 `withAgent(profileName, ...)` 显式置入并恢复 `ToolExecutionContext`，确保跨线程异步/Web 调用路径同样严格按 Agent 隔离。
