package com.sableos.memory.confirmation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryBackendUnavailableException;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateConflictException;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryCorrelationIds;
import com.sableos.core.memory.MemoryEntryRecord;
import com.sableos.core.memory.MemoryFactMetadata;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.MemoryReconciliationProbe;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.memory.LongTermMemoryStore;
import com.sableos.memory.MemoryScope;
import com.sableos.memory.MemoryServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-027-02 与 TC-027-05：拒绝 / 过期零写入、重复批准幂等、去重复用、提交前失败安全重试、提交后失联 + 重启对账。 */
class MemoryConfirmationServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PROFILE = "agent-a";

  private StubCandidateStore candidateStore;
  private StubMemoryStore memoryStore;
  private MemoryConfirmationServiceImpl service;
  private final Principal admin =
      new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of(PROFILE));

  @BeforeEach
  void setUp() {
    candidateStore = new StubCandidateStore();
    memoryStore = new StubMemoryStore();
    AccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);
    service =
        new MemoryConfirmationServiceImpl(
            candidateStore,
            new MemoryServiceImpl(memoryStore, CLOCK),
            memoryStore,
            authorizer,
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            CLOCK);
  }

  @Test
  @DisplayName("拒绝候选零后端写入，重复拒绝幂等返回")
  void reject_zeroWrite_idempotent() {
    candidateStore.insert(
        candidate("c1", "一次性请求", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));

    MemoryCandidate rejected =
        service.reject(admin, new MemoryConfirmationService.RejectCommand(PROFILE, "c1", "不保留"));
    assertThat(rejected.status()).isEqualTo(CandidateStatus.REJECTED);
    assertThat(memoryStore.appends.get()).isZero();

    MemoryCandidate again =
        service.reject(admin, new MemoryConfirmationService.RejectCommand(PROFILE, "c1", "不保留"));
    assertThat(again.status()).isEqualTo(CandidateStatus.REJECTED);
    assertThat(memoryStore.appends.get()).isZero();
  }

  @Test
  @DisplayName("批准已过期候选返回 409 且零写入")
  void approveExpired_conflictZeroWrite() {
    candidateStore.insert(
        candidate(
            "c-exp",
            "过期事实",
            CandidateStatus.PENDING,
            CandidateWriteStage.NONE,
            NOW.minusSeconds(60)));

    assertThatThrownBy(
            () ->
                service.approve(
                    admin,
                    new MemoryConfirmationService.ApproveCommand(
                        PROFILE, "c-exp", MemoryFactScope.CORE, null, null, null)))
        .isInstanceOf(MemoryCandidateConflictException.class)
        .hasMessageContaining("过期");
    assertThat(memoryStore.appends.get()).isZero();
  }

  @Test
  @DisplayName("编辑并显式 scope 批准后写一次；同 scope 重复批准幂等")
  void approveThenRepeat_idempotent() {
    candidateStore.insert(
        candidate("c1", "原始事实", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));

    MemoryCandidate approved =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c1", MemoryFactScope.CORE, "编辑后的事实", MemoryCategory.CONVENTION, null));

    assertThat(approved.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(approved.targetScope()).isEqualTo(MemoryFactScope.CORE);
    assertThat(approved.approvedContent()).isEqualTo("编辑后的事实");
    assertThat(approved.reviewedBy()).isEqualTo("admin-1");
    assertThat(memoryStore.appends.get()).isEqualTo(1);
    assertThat(memoryStore.lastScope).isEqualTo(MemoryScope.CORE);

    MemoryCandidate repeat =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c1", MemoryFactScope.CORE, "编辑后的事实", MemoryCategory.CONVENTION, null));
    assertThat(repeat.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(memoryStore.appends.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("不同 scope 重复批准返回 409")
  void approveOtherScope_conflict() {
    candidateStore.insert(
        candidate("c1", "事实", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));
    service.approve(
        admin,
        new MemoryConfirmationService.ApproveCommand(
            PROFILE, "c1", MemoryFactScope.CORE, null, null, null));

    assertThatThrownBy(
            () ->
                service.approve(
                    admin,
                    new MemoryConfirmationService.ApproveCommand(
                        PROFILE, "c1", MemoryFactScope.ARCHIVAL, null, null, null)))
        .isInstanceOf(MemoryCandidateConflictException.class)
        .hasMessageContaining("scope");
  }

  @Test
  @DisplayName("同指纹重复事实去重复用既有条目，零额外写入")
  void duplicateFact_deduplicated() {
    // 预置一条已写入的正式事实。
    memoryStore.appendWithMetadata(
        "统一使用 ReentrantLock", MemoryScope.CORE, PROFILE, MemoryFactMetadata.empty());
    int baseline = memoryStore.appends.get();

    candidateStore.insert(
        candidate(
            "c-dup",
            "统一使用 ReentrantLock",
            CandidateStatus.PENDING,
            CandidateWriteStage.NONE,
            null));

    MemoryCandidate approved =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c-dup", MemoryFactScope.CORE, null, MemoryCategory.CONVENTION, null));

    assertThat(approved.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(approved.writeStage()).isEqualTo(CandidateWriteStage.DEDUPLICATED);
    assertThat(approved.statusReason()).isEqualTo("DUPLICATE_FACT_REUSED");
    assertThat(memoryStore.appends.get()).isEqualTo(baseline);
  }

  @Test
  @DisplayName("提交前确证后端不可达：抛 503 并安全回退 PENDING，重试后只写一次")
  void preSubmitFailure_retryOnce() {
    candidateStore.insert(
        candidate("c5", "事实 C5", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));
    memoryStore.failNextWithUnavailable();

    assertThatThrownBy(
            () ->
                service.approve(
                    admin,
                    new MemoryConfirmationService.ApproveCommand(
                        PROFILE, "c5", MemoryFactScope.CORE, null, null, null)))
        .isInstanceOf(MemoryBackendUnavailableException.class);

    MemoryCandidate rolledBack = candidateStore.findById("c5").orElseThrow();
    assertThat(rolledBack.status()).isEqualTo(CandidateStatus.PENDING);
    assertThat(rolledBack.writeStage()).isEqualTo(CandidateWriteStage.FAILED_RETRYABLE);
    assertThat(memoryStore.appends.get()).isZero();

    MemoryCandidate approved =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c5", MemoryFactScope.CORE, null, null, null));
    assertThat(approved.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(memoryStore.appends.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("提交后失联：转 PENDING_RECONCILIATION，探针 FOUND 后收敛 APPROVED 且零额外写入")
  void receiptLostFound_reconciled() {
    candidateStore.insert(
        candidate("c6", "事实 C6", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));
    memoryStore.failNextAfterPersist();

    MemoryCandidate pending =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c6", MemoryFactScope.CORE, null, null, null));
    assertThat(pending.status()).isEqualTo(CandidateStatus.PENDING_RECONCILIATION);
    assertThat(memoryStore.appends.get()).isEqualTo(1);

    // 后端确实已落盘：探针命中同一 correlationId。
    MemoryCandidate reconciled = service.reconcile(admin, PROFILE, "c6");
    assertThat(reconciled.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(reconciled.writeStage()).isEqualTo(CandidateWriteStage.RECONCILED);
    assertThat(memoryStore.appends.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("提交后失联 + 禁止回查：保持待对账，绝不盲目追加")
  void receiptLostIndeterminate_staysPending() {
    candidateStore.insert(
        candidate("c7", "事实 C7", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));
    memoryStore.failNextAfterPersist();
    service.approve(
        admin,
        new MemoryConfirmationService.ApproveCommand(
            PROFILE, "c7", MemoryFactScope.CORE, null, null, null));

    memoryStore.probeOutcome = MemoryReconciliationProbe.ProbeOutcome.INDETERMINATE;
    MemoryCandidate stuck = service.reconcile(admin, PROFILE, "c7");

    assertThat(stuck.status()).isEqualTo(CandidateStatus.PENDING_RECONCILIATION);
    assertThat(memoryStore.appends.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("提交后失联 + 权威确证未写入：安全重试一次后 APPROVED")
  void receiptLostNotFound_retryOnce() {
    candidateStore.insert(
        candidate("c8", "事实 C8", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));
    memoryStore.failNextAfterPersist();
    service.approve(
        admin,
        new MemoryConfirmationService.ApproveCommand(
            PROFILE, "c8", MemoryFactScope.CORE, null, null, null));

    // 后端其实没落盘（夹具模拟「歧义异常但实际未写入」）。
    memoryStore.removeAll();
    memoryStore.probeOutcome = MemoryReconciliationProbe.ProbeOutcome.NOT_FOUND;
    MemoryCandidate approved = service.reconcile(admin, PROFILE, "c8");

    assertThat(approved.status()).isEqualTo(CandidateStatus.APPROVED);
    assertThat(memoryStore.stored).hasSize(1);
  }

  @Test
  @DisplayName("重启扫描：PRE_SUBMIT 回退 PENDING，SUBMITTING 转待对账并由探针收敛")
  void startupReconcile_recoversUnfinished() {
    candidateStore.insert(
        candidate("c-pre", "提交前崩溃", CandidateStatus.WRITING, CandidateWriteStage.PRE_SUBMIT, null));
    candidateStore.insert(
        candidate("c-sub", "提交中崩溃", CandidateStatus.WRITING, CandidateWriteStage.SUBMITTING, null));
    // 模拟后端已真实落盘 c-sub 的写入。
    String correlationSub =
        MemoryCorrelationIds.forCandidate("c-sub", PROFILE, MemoryFactScope.ARCHIVAL);
    memoryStore.appendWithMetadata(
        "提交中崩溃",
        MemoryScope.ARCHIVAL,
        PROFILE,
        new MemoryFactMetadata(
            "c-sub",
            correlationSub,
            null,
            null,
            MemoryCategory.FACT,
            null,
            "admin-1",
            NOW,
            null,
            null));
    candidateStore.findById("c-sub").orElseThrow();
    candidateStore.forceCorrelation("c-sub", correlationSub, MemoryFactScope.ARCHIVAL);

    int processed = service.reconcileUnfinishedOnStartup();

    assertThat(processed).isEqualTo(2);
    assertThat(candidateStore.findById("c-pre").orElseThrow().status())
        .isEqualTo(CandidateStatus.PENDING);
    assertThat(candidateStore.findById("c-pre").orElseThrow().writeStage())
        .isEqualTo(CandidateWriteStage.FAILED_RETRYABLE);
    assertThat(candidateStore.findById("c-sub").orElseThrow().status())
        .isEqualTo(CandidateStatus.APPROVED);
  }

  @Test
  @DisplayName("无权主体批准返回 403；跨 Agent 候选返回 404")
  void authorizationBoundaries() {
    candidateStore.insert(
        candidate("c1", "事实", CandidateStatus.PENDING, CandidateWriteStage.NONE, null));

    Principal ordinary = new Principal("user", PrincipalType.USER, Set.of(), Set.of("other"));
    assertThatThrownBy(
            () ->
                service.approve(
                    ordinary,
                    new MemoryConfirmationService.ApproveCommand(
                        PROFILE, "c1", MemoryFactScope.CORE, null, null, null)))
        .isInstanceOf(ForbiddenException.class);

    Principal otherAdmin =
        new Principal("admin-2", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of("other"));
    assertThatThrownBy(
            () ->
                service.approve(
                    otherAdmin,
                    new MemoryConfirmationService.ApproveCommand(
                        PROFILE, "missing", MemoryFactScope.CORE, null, null, null)))
        .isInstanceOf(com.sableos.core.memory.MemoryCandidateNotFoundException.class);
  }

  private static MemoryCandidate candidate(
      String id,
      String summary,
      CandidateStatus status,
      CandidateWriteStage stage,
      Instant expiresAt) {
    return new MemoryCandidate(
        id,
        PROFILE,
        "run-1",
        "web:u1:" + PROFILE,
        "u1",
        "protected",
        null,
        null,
        summary,
        null,
        MemoryCategory.CONVENTION,
        MemoryFactScope.CORE,
        null,
        MemoryCorrelationIds.factFingerprint(PROFILE, MemoryFactScope.CORE, summary),
        null,
        status,
        stage,
        null,
        false,
        null,
        0,
        null,
        expiresAt,
        null,
        null,
        NOW,
        NOW);
  }

  /** 内存候选存储：只实现本测试用到的迁移语义。 */
  private static final class StubCandidateStore implements MemoryCandidateStore {

    private final Map<String, MemoryCandidate> rows = new LinkedHashMap<>();

    @Override
    public MemoryCandidate insert(MemoryCandidate candidate) {
      rows.put(candidate.id(), candidate);
      return candidate;
    }

    @Override
    public Optional<MemoryCandidate> findById(String candidateId) {
      return Optional.ofNullable(rows.get(candidateId));
    }

    @Override
    public Optional<MemoryCandidate> findByProfileAndId(String profileName, String candidateId) {
      return findById(candidateId).filter(c -> c.profileName().equals(profileName));
    }

    @Override
    public List<MemoryCandidate> listByProfile(
        String profileName, CandidateStatus statusFilter, int limit) {
      return rows.values().stream()
          .filter(c -> c.profileName().equals(profileName))
          .filter(c -> statusFilter == null || c.status() == statusFilter)
          .limit(limit)
          .toList();
    }

    @Override
    public List<MemoryCandidate> listBySourceRunId(String sourceRunId) {
      return rows.values().stream().toList();
    }

    @Override
    public Optional<MemoryCandidate> findApprovedByFingerprint(
        String profileName, String factFingerprint) {
      return rows.values().stream()
          .filter(c -> c.profileName().equals(profileName))
          .filter(c -> c.status() == CandidateStatus.APPROVED)
          .filter(c -> factFingerprint.equals(c.factFingerprint()))
          .findFirst();
    }

    @Override
    public int expirePendingBefore(Instant now) {
      int count = 0;
      for (MemoryCandidate c : List.copyOf(rows.values())) {
        if (c.status() == CandidateStatus.PENDING
            && c.expiresAt() != null
            && !c.expiresAt().isAfter(now)) {
          rows.put(
              c.id(), copy(c, CandidateStatus.EXPIRED, c.writeStage(), null, null, null, null));
          count++;
        }
      }
      return count;
    }

    @Override
    public boolean claimForWrite(
        String candidateId,
        MemoryFactScope targetScope,
        String approvedContent,
        MemoryCategory category,
        Instant expiresAt,
        String factFingerprint,
        String correlationId,
        String reviewedBy,
        Instant reviewedAt) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.PENDING) {
        return false;
      }
      rows.put(
          candidateId,
          new MemoryCandidate(
              c.id(),
              c.profileName(),
              c.sourceRunId(),
              c.sourceSessionId(),
              c.sourceOwnerPrincipalId(),
              c.sourceVisibility(),
              c.extractionLlmCallId(),
              c.extractionTraceId(),
              c.factSummary(),
              approvedContent,
              category == null ? c.category() : category,
              c.suggestedScope(),
              targetScope,
              factFingerprint,
              correlationId,
              CandidateStatus.WRITING,
              CandidateWriteStage.PRE_SUBMIT,
              c.writtenEntryId(),
              c.sensitiveFlagged(),
              c.statusReason(),
              c.attemptCount() + 1,
              c.suggestedExpiresAt(),
              expiresAt,
              reviewedBy,
              reviewedAt,
              c.createdAt(),
              reviewedAt));
      return true;
    }

    @Override
    public boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.PENDING_RECONCILIATION) {
        return false;
      }
      rows.put(
          candidateId,
          copy(c, CandidateStatus.WRITING, CandidateWriteStage.PRE_SUBMIT, null, null, null, null));
      return true;
    }

    @Override
    public boolean markSubmitting(String candidateId, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null
          || c.status() != CandidateStatus.WRITING
          || c.writeStage() != CandidateWriteStage.PRE_SUBMIT) {
        return false;
      }
      rows.put(
          candidateId,
          copy(c, CandidateStatus.WRITING, CandidateWriteStage.SUBMITTING, null, null, null, null));
      return true;
    }

    @Override
    public boolean rollbackToRetryablePending(String candidateId, String reason, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.WRITING) {
        return false;
      }
      rows.put(
          candidateId,
          copy(
              c,
              CandidateStatus.PENDING,
              CandidateWriteStage.FAILED_RETRYABLE,
              null,
              null,
              reason,
              null));
      return true;
    }

    @Override
    public boolean markApproved(
        String candidateId,
        CandidateWriteStage stage,
        String writtenEntryId,
        String statusReason,
        Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null
          || (c.status() != CandidateStatus.WRITING
              && c.status() != CandidateStatus.PENDING_RECONCILIATION)) {
        return false;
      }
      rows.put(
          candidateId,
          copy(c, CandidateStatus.APPROVED, stage, writtenEntryId, null, statusReason, null));
      return true;
    }

    @Override
    public boolean markDeduplicatedApproved(
        String candidateId,
        MemoryFactScope targetScope,
        String approvedContent,
        MemoryCategory category,
        Instant expiresAt,
        String factFingerprint,
        String correlationId,
        String existingEntryId,
        String reviewedBy,
        Instant reviewedAt) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.PENDING) {
        return false;
      }
      rows.put(
          candidateId,
          new MemoryCandidate(
              c.id(),
              c.profileName(),
              c.sourceRunId(),
              c.sourceSessionId(),
              c.sourceOwnerPrincipalId(),
              c.sourceVisibility(),
              c.extractionLlmCallId(),
              c.extractionTraceId(),
              c.factSummary(),
              approvedContent,
              category == null ? c.category() : category,
              c.suggestedScope(),
              targetScope,
              factFingerprint,
              correlationId,
              CandidateStatus.APPROVED,
              CandidateWriteStage.DEDUPLICATED,
              existingEntryId,
              c.sensitiveFlagged(),
              "DUPLICATE_FACT_REUSED",
              c.attemptCount(),
              c.suggestedExpiresAt(),
              expiresAt,
              reviewedBy,
              reviewedAt,
              c.createdAt(),
              reviewedAt));
      return true;
    }

    @Override
    public boolean markPendingReconciliation(String candidateId, String reason, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null) {
        return false;
      }
      rows.put(
          candidateId,
          copy(
              c,
              CandidateStatus.PENDING_RECONCILIATION,
              CandidateWriteStage.AMBIGUOUS,
              null,
              null,
              reason,
              null));
      return true;
    }

    @Override
    public boolean recordReconciliationIndeterminate(
        String candidateId, String reason, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.PENDING_RECONCILIATION) {
        return false;
      }
      rows.put(
          candidateId,
          copy(
              c,
              CandidateStatus.PENDING_RECONCILIATION,
              CandidateWriteStage.AMBIGUOUS,
              null,
              null,
              reason,
              null));
      return true;
    }

    @Override
    public boolean markRejected(
        String candidateId, String reviewedBy, String reason, Instant reviewedAt) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.PENDING) {
        return false;
      }
      rows.put(
          candidateId,
          new MemoryCandidate(
              c.id(),
              c.profileName(),
              c.sourceRunId(),
              c.sourceSessionId(),
              c.sourceOwnerPrincipalId(),
              c.sourceVisibility(),
              c.extractionLlmCallId(),
              c.extractionTraceId(),
              c.factSummary(),
              c.approvedContent(),
              c.category(),
              c.suggestedScope(),
              c.targetScope(),
              c.factFingerprint(),
              c.correlationId(),
              CandidateStatus.REJECTED,
              c.writeStage(),
              c.writtenEntryId(),
              c.sensitiveFlagged(),
              reason,
              c.attemptCount(),
              c.suggestedExpiresAt(),
              c.expiresAt(),
              reviewedBy,
              reviewedAt,
              c.createdAt(),
              reviewedAt));
      return true;
    }

    @Override
    public List<MemoryCandidate> findUnfinishedWrites() {
      return rows.values().stream()
          .filter(
              c ->
                  c.status() == CandidateStatus.WRITING
                      || c.status() == CandidateStatus.PENDING_RECONCILIATION)
          .toList();
    }

    void forceCorrelation(String id, String correlationId, MemoryFactScope scope) {
      MemoryCandidate c = rows.get(id);
      rows.put(
          id,
          new MemoryCandidate(
              c.id(),
              c.profileName(),
              c.sourceRunId(),
              c.sourceSessionId(),
              c.sourceOwnerPrincipalId(),
              c.sourceVisibility(),
              c.extractionLlmCallId(),
              c.extractionTraceId(),
              c.factSummary(),
              c.approvedContent(),
              c.category(),
              c.suggestedScope(),
              scope,
              c.factFingerprint(),
              correlationId,
              c.status(),
              c.writeStage(),
              c.writtenEntryId(),
              c.sensitiveFlagged(),
              c.statusReason(),
              c.attemptCount(),
              c.suggestedExpiresAt(),
              c.expiresAt(),
              c.reviewedBy(),
              c.reviewedAt(),
              c.createdAt(),
              c.updatedAt()));
    }

    private static MemoryCandidate copy(
        MemoryCandidate c,
        CandidateStatus status,
        CandidateWriteStage stage,
        String writtenEntryId,
        String ignored,
        String reason,
        Instant ignoredAt) {
      return new MemoryCandidate(
          c.id(),
          c.profileName(),
          c.sourceRunId(),
          c.sourceSessionId(),
          c.sourceOwnerPrincipalId(),
          c.sourceVisibility(),
          c.extractionLlmCallId(),
          c.extractionTraceId(),
          c.factSummary(),
          c.approvedContent(),
          c.category(),
          c.suggestedScope(),
          c.targetScope(),
          c.factFingerprint(),
          c.correlationId(),
          status,
          stage,
          writtenEntryId == null ? c.writtenEntryId() : writtenEntryId,
          c.sensitiveFlagged(),
          reason == null ? c.statusReason() : reason,
          c.attemptCount(),
          c.suggestedExpiresAt(),
          c.expiresAt(),
          c.reviewedBy(),
          c.reviewedAt(),
          c.createdAt(),
          NOW);
    }
  }

  /** 内存长期记忆后端：可注入「提交前失败」与「提交后失联」，并记录写入次数。 */
  private static final class StubMemoryStore implements LongTermMemoryStore {

    private final List<Stored> stored = new ArrayList<>();
    private final AtomicInteger appends = new AtomicInteger();
    private final AtomicBoolean failBefore = new AtomicBoolean(false);
    private final AtomicBoolean failAfter = new AtomicBoolean(false);
    private volatile MemoryScope lastScope;
    private volatile MemoryReconciliationProbe.ProbeOutcome probeOutcome =
        MemoryReconciliationProbe.ProbeOutcome.FOUND;

    void failNextWithUnavailable() {
      failBefore.set(true);
    }

    void failNextAfterPersist() {
      failAfter.set(true);
    }

    void removeAll() {
      stored.clear();
    }

    @Override
    public void append(String content, MemoryScope scope, String profileName) {
      appendWithMetadata(content, scope, profileName, MemoryFactMetadata.empty());
    }

    @Override
    public String appendWithMetadata(
        String content, MemoryScope scope, String profileName, MemoryFactMetadata metadata) {
      if (failBefore.getAndSet(false)) {
        throw new MemoryBackendUnavailableException("连接被拒", null);
      }
      if (failAfter.getAndSet(false)) {
        stored.add(new Stored("101", profileName, scope, content, metadata));
        appends.incrementAndGet();
        throw new IllegalStateException("连接中断，回执丢失");
      }
      stored.add(
          new Stored(String.valueOf(stored.size() + 1), profileName, scope, content, metadata));
      appends.incrementAndGet();
      lastScope = scope;
      return stored.get(stored.size() - 1).id;
    }

    @Override
    public String load(String profileName) {
      return "";
    }

    @Override
    public List<String> recallByKeyword(String keyword, String profileName) {
      return List.of();
    }

    @Override
    public List<MemoryEntryRecord> loadEntries(String profileName, boolean includeInvalidated) {
      List<MemoryEntryRecord> records = new ArrayList<>();
      for (Stored item : stored) {
        if (!item.profile.equals(profileName)) {
          continue;
        }
        if (!includeInvalidated && item.metadata.isInvalidated()) {
          continue;
        }
        records.add(
            new MemoryEntryRecord(
                item.id,
                item.profile,
                item.scope.toFactScope(),
                item.content,
                NOW,
                item.metadata,
                null));
      }
      return records;
    }

    @Override
    public MemoryReconciliationProbe.ProbeResult probeByCorrelationId(
        String profileName, MemoryScope scope, String correlationId) {
      if (probeOutcome == MemoryReconciliationProbe.ProbeOutcome.INDETERMINATE) {
        return MemoryReconciliationProbe.ProbeResult.indeterminate("回查被禁用");
      }
      if (probeOutcome == MemoryReconciliationProbe.ProbeOutcome.NOT_FOUND) {
        return MemoryReconciliationProbe.ProbeResult.notFound();
      }
      for (Stored item : stored) {
        if (correlationId != null && correlationId.equals(item.metadata.correlationId())) {
          return MemoryReconciliationProbe.ProbeResult.found(item.id);
        }
      }
      return MemoryReconciliationProbe.ProbeResult.notFound();
    }

    @Override
    public boolean invalidateEntry(
        String profileName, String entryId, String operatorId, Instant invalidatedAt) {
      return false;
    }

    private record Stored(
        String id,
        String profile,
        MemoryScope scope,
        String content,
        MemoryFactMetadata metadata) {}
  }
}
