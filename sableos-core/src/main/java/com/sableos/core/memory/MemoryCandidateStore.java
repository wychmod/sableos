package com.sableos.core.memory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 候选持久化与条件 CAS 状态转换端口（027）。
 *
 * <p>实现见 {@code sableos-storage} 的 {@code JpaMemoryCandidateStore}。所有状态迁移都必须以条件 {@code UPDATE ...
 * WHERE id = :id AND status = :expected} 为最终并发屏障，返回值表示本次迁移是否真正生效。
 */
public interface MemoryCandidateStore {

  /** 插入一条候选（初始 {@code PENDING} / {@code NONE}）。 */
  MemoryCandidate insert(MemoryCandidate candidate);

  /** 按主键查（不校验 Agent 归属）。 */
  Optional<MemoryCandidate> findById(String candidateId);

  /** 按 Agent 隔离查找单条候选；跨 Agent 返回 {@link Optional#empty()}。 */
  Optional<MemoryCandidate> findByProfileAndId(String profileName, String candidateId);

  /**
   * 列出某 Agent 的候选（按创建时间倒序）。
   *
   * @param statusFilter 状态过滤；null 表示全部状态
   * @param limit 条数上限
   */
  List<MemoryCandidate> listByProfile(String profileName, CandidateStatus statusFilter, int limit);

  /** 按来源运行追溯候选。 */
  List<MemoryCandidate> listBySourceRunId(String sourceRunId);

  /** 查询同一 Agent + 指纹下已确认（APPROVED）的候选，辅助去重。 */
  Optional<MemoryCandidate> findApprovedByFingerprint(String profileName, String factFingerprint);

  /** 将已到期的 PENDING 候选条件切换为 EXPIRED。 */
  int expirePendingBefore(Instant now);

  /**
   * 条件 CAS：{@code PENDING -> WRITING}（Stage 1 预声明，{@code write_stage = PRE_SUBMIT}，attempt_count +
   * 1）。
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

  /** 条件 CAS：{@code PENDING_RECONCILIATION -> WRITING}（仅在探针权威返回 NOT_FOUND 时允许安全重试）。 */
  boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now);

  /** Stage 2a：{@code WRITING(PRE_SUBMIT) -> WRITING(SUBMITTING)}，发往后端前独立提交。 */
  boolean markSubmitting(String candidateId, Instant now);

  /** 提交前确证未写入：{@code WRITING -> PENDING(FAILED_RETRYABLE)}。 */
  boolean rollbackToRetryablePending(String candidateId, String reason, Instant now);

  /** 写入成功或对账命中：{@code WRITING / PENDING_RECONCILIATION -> APPROVED}。 */
  boolean markApproved(
      String candidateId,
      CandidateWriteStage stage,
      String writtenEntryId,
      String statusReason,
      Instant now);

  /** 发现同指纹有效事实，跳过后端追加直接收敛：{@code PENDING -> APPROVED(DEDUPLICATED)}。 */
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

  /** 提交后回执丢失或重启发现遗留 SUBMITTING：{@code -> PENDING_RECONCILIATION(AMBIGUOUS)}。 */
  boolean markPendingReconciliation(String candidateId, String reason, Instant now);

  /** 保持 {@code PENDING_RECONCILIATION}，仅刷新最近一次对账诊断原因与 updatedAt。 */
  boolean recordReconciliationIndeterminate(String candidateId, String reason, Instant now);

  /** 条件 CAS：{@code PENDING -> REJECTED}（零后端写入）。 */
  boolean markRejected(String candidateId, String reviewedBy, String reason, Instant reviewedAt);

  /** 启动期恢复扫描：返回全部 {@code status IN ('WRITING', 'PENDING_RECONCILIATION')} 的记录。 */
  List<MemoryCandidate> findUnfinishedWrites();
}
