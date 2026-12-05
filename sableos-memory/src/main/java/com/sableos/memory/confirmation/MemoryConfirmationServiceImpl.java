package com.sableos.memory.confirmation;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryBackendUnavailableException;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateConflictException;
import com.sableos.core.memory.MemoryCandidateNotFoundException;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryCorrelationIds;
import com.sableos.core.memory.MemoryEntryNotFoundException;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionManager;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.MemoryScope;
import com.sableos.memory.MemoryService;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 两阶段确认、去重、安全重试、对账与授权事实管理的默认实现（027）。
 *
 * <p><b>确认前零正式写入</b>：{@code PENDING} / {@code REJECTED} / {@code EXPIRED} 三态对长期记忆后端的写入次数恒为 0。
 *
 * <p><b>两阶段提交</b>：{@code PENDING -> WRITING(PRE_SUBMIT)} 条件 CAS 占锁 → 发往后端前 {@code markSubmitting}
 * 独立提交 → 调后端 {@code appendWithMetadata} → 成功 {@code APPROVED(CONFIRMED)}；收到歧义失败转 {@code
 * PENDING_RECONCILIATION(AMBIGUOUS)}；提交前确证不可达则回退 {@code PENDING(FAILED_RETRYABLE)} 并抛 503。
 *
 * <p><b>对账协议</b>：{@link MemoryReconciliationProbe} 只在权威确证「不存在」时返回 {@code NOT_FOUND} 才安全重试；{@code
 * FOUND} 直接收敛 APPROVED（零额外写入）；{@code INDETERMINATE} 一律保留 {@code PENDING_RECONCILIATION}，绝不盲目追加。
 *
 * <p><b>并发</b>：按候选 ID 哈希的条纹 {@link ReentrantLock} 只做内存级互斥，持锁期间可能有 JDBC / HTTP 调用但不使用 {@code
 * synchronized}，不会钉住虚拟线程；持久层条件 UPDATE 才是最终屏障。
 */
public class MemoryConfirmationServiceImpl implements MemoryConfirmationService {

  private static final Logger LOG = LoggerFactory.getLogger(MemoryConfirmationServiceImpl.class);

  private static final int LOCK_STRIPES = 64;
  private static final int MAX_CONTENT_LENGTH = 2000;
  private static final int MAX_REASON_LENGTH = 500;
  private static final String REASON_CANDIDATE_EXPIRED = "CANDIDATE_EXPIRED";
  private static final String REASON_CANDIDATE_REJECTED = "CANDIDATE_REJECTED";
  private static final String REASON_CANDIDATE_WRITING = "CANDIDATE_WRITING";
  private static final String REASON_SCOPE_MISMATCH = "SCOPE_MISMATCH";
  private static final String REASON_INVALID_STATE = "INVALID_STATE";
  private static final String REASON_BACKEND_UNREACHABLE = "BACKEND_UNREACHABLE";
  private static final String ROLE_ADMIN = "ADMIN";
  private static final String ROLE_AGENT_ADMIN = "AGENT_ADMIN";
  private static final String PROTECTED_VISIBILITY = "protected";

  private final MemoryCandidateStore candidateStore;
  private final MemoryService memoryService;
  private final LongTermMemoryStore memoryStore;
  private final AccessAuthorizer authorizer;
  private final SessionManager sessionManager;
  private final ProfileRegistry profileRegistry;
  private final SensitiveDataSanitizer sanitizer;
  private final Clock clock;
  private final ReentrantLock[] stripes = new ReentrantLock[LOCK_STRIPES];

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：全部参数均为注入的协作者引用，本类不暴露它们也不返回其内部集合。" + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public MemoryConfirmationServiceImpl(
      MemoryCandidateStore candidateStore,
      MemoryService memoryService,
      LongTermMemoryStore memoryStore,
      AccessAuthorizer authorizer,
      SessionManager sessionManager,
      ProfileRegistry profileRegistry,
      SensitiveDataSanitizer sanitizer,
      Clock clock) {
    this.candidateStore = Objects.requireNonNull(candidateStore, "candidateStore 不能为空");
    this.memoryService = Objects.requireNonNull(memoryService, "memoryService 不能为空");
    this.memoryStore = Objects.requireNonNull(memoryStore, "memoryStore 不能为空");
    this.authorizer = Objects.requireNonNull(authorizer, "authorizer 不能为空");
    this.sessionManager = sessionManager;
    this.profileRegistry = profileRegistry;
    this.sanitizer = sanitizer == null ? new SensitiveDataSanitizer(List.of()) : sanitizer;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    for (int i = 0; i < LOCK_STRIPES; i++) {
      stripes[i] = new ReentrantLock();
    }
  }

  // ---------------------------------------------------------------- 查询

  @Override
  public List<MemoryCandidate> listVisibleCandidates(
      Principal principal, String profileName, CandidateStatus statusFilter, int limit) {
    Principal current = authorizer.requireAuthenticated(principal);
    requireAgentAdmin(current, profileName);
    // 懒执行过期推进：已到期的 PENDING 候选在本次查询前切 EXPIRED，避免把过期项当待审。
    candidateStore.expirePendingBefore(clock.instant());
    List<MemoryCandidate> candidates =
        candidateStore.listByProfile(profileName, statusFilter, limit);
    List<MemoryCandidate> visible = new ArrayList<>(candidates.size());
    for (MemoryCandidate candidate : candidates) {
      if (canViewSource(current, candidate)) {
        visible.add(candidate);
      }
    }
    return List.copyOf(visible);
  }

  @Override
  public List<MemoryEntryRecord> listEntries(
      Principal principal, String profileName, boolean includeInvalidated) {
    Principal current = authorizer.requireAuthenticated(principal);
    requireAgentAdmin(current, profileName);
    return memoryService.listEntries(profileName, includeInvalidated);
  }

  // ---------------------------------------------------------------- 批准 / 拒绝 / 对账

  @Override
  public MemoryCandidate approve(Principal principal, ApproveCommand command) {
    Principal current = authorizer.requireAuthenticated(principal);
    Objects.requireNonNull(command, "command 不能为空");
    String profileName = command.profileName();
    requireAgentAdmin(current, profileName);
    if (command.targetScope() == null) {
      throw new IllegalArgumentException("scope 必填，仅接受 CORE 或 ARCHIVAL");
    }
    MemoryCandidate candidate = requireCandidate(profileName, command.candidateId());
    requireSourceVisible(current, candidate);

    ReentrantLock lock = lockFor(candidate.id());
    lock.lock();
    try {
      MemoryCandidate fresh = requireCandidate(profileName, candidate.id());
      CandidateStatus status = fresh.status();
      // APPROVED：同 scope 幂等返回，不同 scope 409。
      if (status == CandidateStatus.APPROVED) {
        if (fresh.targetScope() == command.targetScope()) {
          return fresh;
        }
        throw new MemoryCandidateConflictException(REASON_SCOPE_MISMATCH, "候选已以其它 scope 批准，不能重复写入");
      }
      if (status == CandidateStatus.REJECTED) {
        throw new MemoryCandidateConflictException(REASON_CANDIDATE_REJECTED, "候选已被拒绝");
      }
      if (status == CandidateStatus.EXPIRED || isExpired(fresh)) {
        candidateStore.expirePendingBefore(clock.instant());
        throw new MemoryCandidateConflictException(REASON_CANDIDATE_EXPIRED, "候选已过期，不能写入");
      }
      if (status == CandidateStatus.WRITING) {
        throw new MemoryCandidateConflictException(REASON_CANDIDATE_WRITING, "候选正在写入，请稍后重试");
      }
      if (status == CandidateStatus.PENDING_RECONCILIATION) {
        // 已在待对账：绝不盲目追加，走对账收敛；scope 必须一致，否则提示冲突。
        if (fresh.targetScope() != null && fresh.targetScope() != command.targetScope()) {
          throw new MemoryCandidateConflictException(REASON_SCOPE_MISMATCH, "候选已以其它 scope 发起写入");
        }
        return reconcileLocked(current, fresh);
      }
      return writeLocked(fresh, command, current);
    } finally {
      lock.unlock();
    }
  }

  /** PENDING -> 写入（含去重判定、两阶段提交）。调用方必须已持锁且确认状态为 PENDING。 */
  private MemoryCandidate writeLocked(
      MemoryCandidate candidate, ApproveCommand command, Principal current) {
    String content = resolveContent(candidate, command.editedContent());
    MemoryCategory category =
        command.category() == null ? candidate.category() : command.category();
    Instant reviewedAt = clock.instant();
    Instant expiresAt = resolveExpiresAt(command.expiresAt(), reviewedAt);
    String correlationId =
        MemoryCorrelationIds.forCandidate(
            candidate.id(), candidate.profileName(), command.targetScope());
    String fingerprint =
        MemoryCorrelationIds.factFingerprint(
            candidate.profileName(), command.targetScope(), content);

    // 去重：同 Agent + scope 下已存在未作废未过期的同指纹正式事实，则跳过后端追加直接收敛。
    Optional<MemoryEntryRecord> duplicate =
        findDuplicate(candidate.profileName(), command.targetScope(), fingerprint, content);
    if (duplicate.isPresent()) {
      candidateStore.markDeduplicatedApproved(
          candidate.id(),
          command.targetScope(),
          content,
          category,
          expiresAt,
          fingerprint,
          correlationId,
          duplicate.get().entryId(),
          current.id(),
          reviewedAt);
      return requireCandidate(candidate.profileName(), candidate.id());
    }

    boolean claimed =
        candidateStore.claimForWrite(
            candidate.id(),
            command.targetScope(),
            content,
            category,
            expiresAt,
            fingerprint,
            correlationId,
            current.id(),
            reviewedAt);
    if (!claimed) {
      // 并发下被别人抢先改了状态：返回最新态（可能是 APPROVED）或提示冲突。
      MemoryCandidate latest = requireCandidate(candidate.profileName(), candidate.id());
      if (latest.status() == CandidateStatus.APPROVED
          && latest.targetScope() == command.targetScope()) {
        return latest;
      }
      throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选状态已变化，无法写入");
    }

    // Stage 2a：发往后端前独立提交 SUBMITTING 意图。
    if (!candidateStore.markSubmitting(candidate.id(), clock.instant())) {
      throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选状态已变化，无法写入");
    }
    return submitToBackend(
        candidate,
        command.targetScope(),
        content,
        category,
        expiresAt,
        fingerprint,
        correlationId,
        current,
        reviewedAt);
  }

  /** Stage 2b：调用后端并依据回执类型收敛状态。 */
  private MemoryCandidate submitToBackend(
      MemoryCandidate candidate,
      MemoryFactScope scope,
      String content,
      MemoryCategory category,
      Instant expiresAt,
      String fingerprint,
      String correlationId,
      Principal current,
      Instant reviewedAt) {
    Profile profile = profileRegistry == null ? null : profileRegistry.get(candidate.profileName());
    MemoryFactMetadata metadata =
        new MemoryFactMetadata(
            candidate.id(),
            correlationId,
            candidate.sourceRunId(),
            candidate.sourceSessionId(),
            category,
            expiresAt,
            current.id(),
            reviewedAt,
            null,
            null);
    String entryId;
    try {
      entryId =
          profile == null
              ? withAgent(
                  candidate.profileName(),
                  () ->
                      memoryStore.appendWithMetadata(
                          content,
                          MemoryScope.fromFactScope(scope),
                          candidate.profileName(),
                          metadata))
              : memoryService.rememberWithMetadata(
                  content, MemoryScope.fromFactScope(scope), profile, metadata);
    } catch (MemoryBackendUnavailableException unreachable) {
      // 提交前确证未写入：安全回退 PENDING，允许重试。
      candidateStore.rollbackToRetryablePending(
          candidate.id(), truncateReason(unreachable.getMessage()), clock.instant());
      throw unreachable;
    } catch (RuntimeException backendFailure) {
      // 提交后失联 / 回执歧义：进入待对账，绝不盲目追加。
      LOG.warn("候选写入结果不确定，转待对账：candidateId={}", sanitize(candidate.id()));
      boolean moved =
          candidateStore.markPendingReconciliation(
              candidate.id(), truncateReason(REASON_BACKEND_UNREACHABLE), clock.instant());
      if (!moved) {
        // 条件迁移未命中（并发改写）：不臆测状态，让调用方读到的就是库里的真实值。
        LOG.warn("候选未能进入待对账（状态已变化）：candidateId={}", sanitize(candidate.id()));
      }
      return requireCandidate(candidate.profileName(), candidate.id());
    }
    boolean approved =
        candidateStore.markApproved(
            candidate.id(), CandidateWriteStage.CONFIRMED, entryId, null, clock.instant());
    if (!approved) {
      // 写入已成功但条件迁移没命中：库里可能已被并发收敛，按真实状态返回，不谎报 APPROVED。
      LOG.warn("候选写入成功但状态收敛未命中：candidateId={}", sanitize(candidate.id()));
    }
    return requireCandidate(candidate.profileName(), candidate.id());
  }

  @Override
  public MemoryCandidate reject(Principal principal, RejectCommand command) {
    Principal current = authorizer.requireAuthenticated(principal);
    Objects.requireNonNull(command, "command 不能为空");
    String profileName = command.profileName();
    requireAgentAdmin(current, profileName);
    MemoryCandidate candidate = requireCandidate(profileName, command.candidateId());
    requireSourceVisible(current, candidate);

    ReentrantLock lock = lockFor(candidate.id());
    lock.lock();
    try {
      MemoryCandidate fresh = requireCandidate(profileName, candidate.id());
      if (fresh.status() == CandidateStatus.REJECTED) {
        return fresh;
      }
      if (fresh.status() != CandidateStatus.PENDING) {
        throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选当前状态不允许拒绝");
      }
      boolean updated =
          candidateStore.markRejected(
              fresh.id(), current.id(), truncateReason(command.reason()), clock.instant());
      if (!updated) {
        throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选状态已变化，无法拒绝");
      }
      return requireCandidate(profileName, fresh.id());
    } finally {
      lock.unlock();
    }
  }

  @Override
  public MemoryCandidate reconcile(Principal principal, String profileName, String candidateId) {
    Principal current = authorizer.requireAuthenticated(principal);
    requireAgentAdmin(current, profileName);
    MemoryCandidate candidate = requireCandidate(profileName, candidateId);
    ReentrantLock lock = lockFor(candidate.id());
    lock.lock();
    try {
      MemoryCandidate fresh = requireCandidate(profileName, candidateId);
      if (fresh.status() == CandidateStatus.APPROVED) {
        return fresh;
      }
      if (fresh.status() != CandidateStatus.PENDING_RECONCILIATION) {
        throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "仅待对账候选可执行对账");
      }
      return reconcileLocked(current, fresh);
    } finally {
      lock.unlock();
    }
  }

  /** 对账核心：探针三态收敛。调用方必须已持锁。 */
  private MemoryCandidate reconcileLocked(Principal current, MemoryCandidate candidate) {
    MemoryFactScope scope =
        candidate.targetScope() == null ? MemoryFactScope.ARCHIVAL : candidate.targetScope();
    String correlationId =
        candidate.correlationId() == null
            ? MemoryCorrelationIds.forCandidate(candidate.id(), candidate.profileName(), scope)
            : candidate.correlationId();
    MemoryReconciliationProbe.ProbeResult probe =
        probe(candidate.profileName(), scope, correlationId);
    if (probe.outcome() == MemoryReconciliationProbe.ProbeOutcome.FOUND) {
      candidateStore.markApproved(
          candidate.id(), CandidateWriteStage.RECONCILED, probe.entryId(), null, clock.instant());
      return requireCandidate(candidate.profileName(), candidate.id());
    }
    if (probe.outcome() == MemoryReconciliationProbe.ProbeOutcome.NOT_FOUND) {
      // 权威确证未写入：用同一 correlationId 安全重试一次。
      if (!candidateStore.reclaimFromReconciliation(
          candidate.id(), current.id(), clock.instant())) {
        throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选状态已变化，无法重试写入");
      }
      if (!candidateStore.markSubmitting(candidate.id(), clock.instant())) {
        throw new MemoryCandidateConflictException(REASON_INVALID_STATE, "候选状态已变化，无法重试写入");
      }
      String content =
          candidate.approvedContent() == null
              ? candidate.factSummary()
              : candidate.approvedContent();
      MemoryCategory category =
          candidate.category() == null ? MemoryCategory.FACT : candidate.category();
      return submitToBackend(
          candidate,
          scope,
          content,
          category,
          candidate.expiresAt(),
          candidate.factFingerprint(),
          correlationId,
          current,
          clock.instant());
    }
    // INDETERMINATE：保留待对账，只刷新原因，绝不追加。
    candidateStore.recordReconciliationIndeterminate(
        candidate.id(), truncateReason(probe.reason()), clock.instant());
    return requireCandidate(candidate.profileName(), candidate.id());
  }

  @Override
  public int reconcileUnfinishedOnStartup() {
    List<MemoryCandidate> unfinished = candidateStore.findUnfinishedWrites();
    int processed = 0;
    for (MemoryCandidate candidate : unfinished) {
      ReentrantLock lock = lockFor(candidate.id());
      lock.lock();
      try {
        MemoryCandidate fresh = candidateStore.findById(candidate.id()).orElse(null);
        if (fresh == null) {
          continue;
        }
        if (fresh.status() == CandidateStatus.WRITING) {
          if (fresh.writeStage() == CandidateWriteStage.PRE_SUBMIT) {
            // 崩溃发生在发往后端之前：安全回退 PENDING。
            candidateStore.rollbackToRetryablePending(
                fresh.id(), "RESTART_BEFORE_SUBMIT", clock.instant());
            processed++;
            continue;
          }
          // SUBMITTING：已发往后端或已落盘未收口，强制转待对账再核验。
          candidateStore.markPendingReconciliation(
              fresh.id(), "RESTART_DURING_SUBMIT", clock.instant());
          fresh = candidateStore.findById(fresh.id()).orElse(fresh);
        }
        reconcileWithoutPrincipal(fresh);
        processed++;
      } catch (RuntimeException reconcileFailure) {
        LOG.warn("启动期候选对账失败（已隔离）：candidateId={}", sanitize(candidate.id()));
      } finally {
        lock.unlock();
      }
    }
    return processed;
  }

  /** 启动对账没有真实操作者：用哨兵 operator 收敛，仅按探针结论推进状态。 */
  private void reconcileWithoutPrincipal(MemoryCandidate candidate) {
    if (candidate.status() != CandidateStatus.PENDING_RECONCILIATION) {
      return;
    }
    MemoryFactScope scope =
        candidate.targetScope() == null ? MemoryFactScope.ARCHIVAL : candidate.targetScope();
    String correlationId =
        candidate.correlationId() == null
            ? MemoryCorrelationIds.forCandidate(candidate.id(), candidate.profileName(), scope)
            : candidate.correlationId();
    MemoryReconciliationProbe.ProbeResult probe =
        probe(candidate.profileName(), scope, correlationId);
    if (probe.outcome() == MemoryReconciliationProbe.ProbeOutcome.FOUND) {
      candidateStore.markApproved(
          candidate.id(), CandidateWriteStage.RECONCILED, probe.entryId(), null, clock.instant());
    } else if (probe.outcome() == MemoryReconciliationProbe.ProbeOutcome.NOT_FOUND) {
      // 重启对账不下发真实写入（缺操作者授权）：留待管理员显式批准，保持待对账可读。
      candidateStore.recordReconciliationIndeterminate(
          candidate.id(), "RESTART_SAFE_RETRY_REQUIRES_ADMIN", clock.instant());
    } else {
      candidateStore.recordReconciliationIndeterminate(
          candidate.id(), truncateReason(probe.reason()), clock.instant());
    }
  }

  // ---------------------------------------------------------------- 授权事实管理

  @Override
  public MemoryEntryRecord createEntry(Principal principal, CreateEntryCommand command) {
    Principal current = authorizer.requireAuthenticated(principal);
    Objects.requireNonNull(command, "command 不能为空");
    String profileName = command.profileName();
    requireAgentAdmin(current, profileName);
    if (command.scope() == null) {
      throw new IllegalArgumentException("scope 必填，仅接受 CORE 或 ARCHIVAL");
    }
    String content = requireContent(command.content());
    Instant now = clock.instant();
    Instant expiresAt = resolveExpiresAt(command.expiresAt(), now);
    MemoryFactMetadata metadata =
        new MemoryFactMetadata(
            null, null, null, null, command.category(), expiresAt, current.id(), now, null, null);
    Profile profile = profileRegistry == null ? null : profileRegistry.get(profileName);
    if (profileRegistry != null && profile == null) {
      // 未注册 Agent 不允许手工写入：Markdown 档会落全局 memory/<profile>/，与 agents/<name>/ 读路径不一致，
      // 表现为「写入成功但提示词 / 列表都读不到」。
      throw new IllegalArgumentException("Agent 未注册：" + profileName);
    }
    String entryId =
        profile == null
            ? withAgent(
                profileName,
                () ->
                    memoryStore.appendWithMetadata(
                        content, MemoryScope.fromFactScope(command.scope()), profileName, metadata))
            : memoryService.rememberWithMetadata(
                content, MemoryScope.fromFactScope(command.scope()), profile, metadata);
    return new MemoryEntryRecord(
        entryId, profileName, command.scope(), content, now, metadata, null);
  }

  @Override
  public void invalidateEntry(Principal principal, String profileName, String entryId) {
    Principal current = authorizer.requireAuthenticated(principal);
    requireAgentAdmin(current, profileName);
    boolean invalidated =
        withAgent(
            profileName,
            () -> memoryStore.invalidateEntry(profileName, entryId, current.id(), clock.instant()));
    if (!invalidated) {
      // 越权或不存在一律 404，避免探测其它 Agent 的条目存在性。
      throw new MemoryEntryNotFoundException();
    }
  }

  // ---------------------------------------------------------------- 辅助

  private Optional<MemoryEntryRecord> findDuplicate(
      String profileName, MemoryFactScope scope, String fingerprint, String content) {
    // 先按已批准候选去重（避免重复写）；再按后端结构化条目按指纹比对。
    Optional<MemoryCandidate> approved =
        candidateStore.findApprovedByFingerprint(profileName, fingerprint);
    if (approved.isPresent()) {
      String entryId = approved.get().writtenEntryId();
      return Optional.of(
          new MemoryEntryRecord(
              entryId,
              profileName,
              scope,
              content,
              clock.instant(),
              MemoryFactMetadata.empty(),
              null));
    }
    for (MemoryEntryRecord entry : memoryService.listEntries(profileName, false)) {
      if (entry.scope() != scope) {
        continue;
      }
      String existingFingerprint =
          MemoryCorrelationIds.factFingerprint(profileName, scope, entry.content());
      if (existingFingerprint.equals(fingerprint)) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  private MemoryCandidate requireCandidate(String profileName, String candidateId) {
    return candidateStore
        .findByProfileAndId(profileName, candidateId)
        .orElseThrow(MemoryCandidateNotFoundException::new);
  }

  private boolean isExpired(MemoryCandidate candidate) {
    return candidate.expiresAt() != null && !candidate.expiresAt().isAfter(clock.instant());
  }

  private String resolveContent(MemoryCandidate candidate, String editedContent) {
    String content =
        editedContent == null || editedContent.isBlank() ? candidate.factSummary() : editedContent;
    return requireContent(content);
  }

  private String requireContent(String content) {
    String value = content == null ? "" : content.strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("content 不能为空");
    }
    if (value.length() > MAX_CONTENT_LENGTH) {
      throw new IllegalArgumentException("content 超过 " + MAX_CONTENT_LENGTH + " 字符上限");
    }
    return value;
  }

  private Instant resolveExpiresAt(Instant requested, Instant now) {
    if (requested == null) {
      return null;
    }
    if (!requested.isAfter(now)) {
      throw new IllegalArgumentException("expiresAt 必须晚于当前时间");
    }
    return requested;
  }

  private String truncateReason(String reason) {
    if (reason == null) {
      return null;
    }
    String sanitized = sanitizer.sanitizeForLog(reason);
    return sanitized.length() > MAX_REASON_LENGTH
        ? sanitized.substring(0, MAX_REASON_LENGTH)
        : sanitized;
  }

  private ReentrantLock lockFor(String candidateId) {
    return stripes[Math.floorMod(candidateId.hashCode(), LOCK_STRIPES)];
  }

  /** 在目标 Agent 上下文内执行探针（Markdown 档按 Agent 定文件，探到错文件即误判 NOT_FOUND）。 */
  private MemoryReconciliationProbe.ProbeResult probe(
      String profileName, MemoryFactScope scope, String correlationId) {
    return withAgent(
        profileName,
        () ->
            memoryStore.probeByCorrelationId(
                profileName, MemoryScope.fromFactScope(scope), correlationId));
  }

  /**
   * 在「当前 Agent」上下文里直接委托 store（对账探针 / 无 Profile 的写入路径）。
   *
   * <p>Markdown 后端按 {@code ToolExecutionContext.agentName()} 决定落 {@code agents/<name>/MEMORY.md}
   * 还是全局 {@code memory/<profile>/MEMORY.md}；不置入就会写到与 {@code MemoryServiceImpl} 读路径不同的文件，表现为
   * 「确认写入成功但提示词读不到」。结束后**复原**原值而非清空。
   */
  private static <T> T withAgent(String agentName, java.util.function.Supplier<T> action) {
    String previous = com.sableos.core.agent.ToolExecutionContext.agentName();
    com.sableos.core.agent.ToolExecutionContext.setAgentName(agentName);
    try {
      return action.get();
    } finally {
      com.sableos.core.agent.ToolExecutionContext.setAgentName(previous);
    }
  }

  // ---------------------------------------------------------------- 鉴权

  /** Agent 管理权：管理员，或角色含 AGENT_ADMIN / ADMIN 且 allowedAgents 允许。 */
  private void requireAgentAdmin(Principal principal, String profileName) {
    if (principal.isAdmin()) {
      return;
    }
    boolean agentAllowed = principal.allowedAgents().contains(profileName);
    boolean hasAdminRole =
        principal.roles().contains(ROLE_AGENT_ADMIN) || principal.roles().contains(ROLE_ADMIN);
    if (agentAllowed && hasAdminRole) {
      return;
    }
    throw new ForbiddenException("Access denied");
  }

  /** 逐条源会话可见性过滤：仍存在则实时判定，否则按候选固化的 owner + visibility 判定。 */
  private boolean canViewSource(Principal principal, MemoryCandidate candidate) {
    if (principal.isAdmin()) {
      return true;
    }
    if (sessionManager != null && candidate.sourceSessionId() != null) {
      Optional<Session> source = sessionManager.get(candidate.sourceSessionId());
      if (source.isPresent()) {
        return authorizer.canViewSession(principal, source.get());
      }
    }
    if (!PROTECTED_VISIBILITY.equals(candidate.sourceVisibility())) {
      return true;
    }
    String owner = candidate.sourceOwnerPrincipalId();
    if (owner != null && owner.equals(principal.id())) {
      return true;
    }
    return candidate.profileName() != null
        && principal.allowedAgents().contains(candidate.profileName());
  }

  private void requireSourceVisible(Principal principal, MemoryCandidate candidate) {
    if (!canViewSource(principal, candidate)) {
      // 无权查看来源：返回 403，绝不暴露任何事实文本。
      throw new ForbiddenException("Access denied");
    }
  }

  /** 暴露可见性判定供 Web 层在必要时复用（同一口径）。 */
  static SessionVisibility visibilityOf(MemoryCandidate candidate) {
    return PROTECTED_VISIBILITY.equals(candidate.sourceVisibility())
        ? SessionVisibility.PROTECTED
        : SessionVisibility.UNPROTECTED;
  }

  /** 供日志使用的净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String sanitize(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
