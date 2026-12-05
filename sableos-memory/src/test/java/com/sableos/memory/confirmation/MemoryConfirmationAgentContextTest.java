package com.sableos.memory.confirmation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryCategory;
import com.sableos.core.memory.MemoryConfirmationService;
import com.sableos.core.memory.MemoryCorrelationIds;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.memory.MemoryServiceImpl;
import com.sableos.memory.store.MarkdownMemoryStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 回归：Markdown 后端下「候选确认写入」与「提示词读取」必须落在同一个 {@code MEMORY.md}。
 *
 * <p>两者分属 {@code MemoryConfirmationServiceImpl}（确认路径）与 {@code MemoryServiceImpl}（PromptBuilder
 * 读路径）； Markdown 后端按 {@code ToolExecutionContext.agentName()} 决定文件位置，任一侧漏置入上下文就会出现「写入成功但提示词读不到」。
 */
class MemoryConfirmationAgentContextTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PROFILE = "agent-a";

  @TempDir Path tempDir;

  @Test
  @DisplayName("确认写入后，PromptBuilder 读路径能读到同一条事实")
  void approvedFactVisibleToPromptPath() {
    MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
    InMemoryCandidateStore candidateStore = new InMemoryCandidateStore();
    MemoryServiceImpl memoryService = new MemoryServiceImpl(store, CLOCK);
    MemoryConfirmationServiceImpl service =
        new MemoryConfirmationServiceImpl(
            candidateStore,
            memoryService,
            store,
            new DefaultAccessAuthorizer(false),
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            CLOCK);
    Principal admin =
        new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of(PROFILE));

    candidateStore.insert(candidate("c1", "项目统一使用 ReentrantLock"));
    service.approve(
        admin,
        new MemoryConfirmationService.ApproveCommand(
            PROFILE, "c1", MemoryFactScope.CORE, null, MemoryCategory.CONVENTION, null));

    // 提示词读路径（MemoryServiceImpl.memorySection）必须能看到刚确认的核心事实。
    String section =
        memoryService.memorySection(
            new com.sableos.core.profile.Profile(
                PROFILE, null, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                null),
            new com.sableos.core.memory.MemoryRecallQuery("ReentrantLock", 8, 2000, NOW));

    assertThat(section).contains("项目统一使用 ReentrantLock");
  }

  @Test
  @DisplayName("授权的对账探针与确认写入共享同一后端位置")
  void probeSeesConfirmedFact() {
    MarkdownMemoryStore store = new MarkdownMemoryStore(tempDir, CLOCK);
    InMemoryCandidateStore candidateStore = new InMemoryCandidateStore();
    MemoryServiceImpl memoryService = new MemoryServiceImpl(store, CLOCK);
    MemoryConfirmationServiceImpl service =
        new MemoryConfirmationServiceImpl(
            candidateStore,
            memoryService,
            store,
            new DefaultAccessAuthorizer(false),
            null,
            null,
            new SensitiveDataSanitizer(List.of()),
            CLOCK);
    Principal admin =
        new Principal("admin-1", PrincipalType.ADMIN, Set.of("ADMIN"), Set.of(PROFILE));

    candidateStore.insert(candidate("c2", "项目发布窗口为每周二"));
    MemoryCandidate approved =
        service.approve(
            admin,
            new MemoryConfirmationService.ApproveCommand(
                PROFILE, "c2", MemoryFactScope.ARCHIVAL, null, MemoryCategory.CONVENTION, null));

    String expectedCorrelation =
        MemoryCorrelationIds.forCandidate("c2", PROFILE, MemoryFactScope.ARCHIVAL);
    assertThat(approved.correlationId()).isEqualTo(expectedCorrelation);
    // 探针必须与写入同一 Agent 上下文（确认服务内部用 withAgent(profileName) 包裹，生产路径即如此）。
    com.sableos.core.agent.ToolExecutionContext.setAgentName(PROFILE);
    try {
      assertThat(
              store
                  .probeByCorrelationId(
                      PROFILE, com.sableos.memory.MemoryScope.ARCHIVAL, expectedCorrelation)
                  .outcome())
          .isEqualTo(com.sableos.core.memory.MemoryReconciliationProbe.ProbeOutcome.FOUND);
    } finally {
      com.sableos.core.agent.ToolExecutionContext.clear();
    }
    // 写入位置应为 Agent 专属文件（与读路径一致），而非全局 memory/<profile>/
    assertThat(tempDir.resolve("agents").resolve(PROFILE).resolve("MEMORY.md")).exists();
    assertThat(tempDir.resolve("memory").resolve(PROFILE).resolve("MEMORY.md")).doesNotExist();
  }

  private static MemoryCandidate candidate(String id, String summary) {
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
        CandidateStatus.PENDING,
        CandidateWriteStage.NONE,
        null,
        false,
        null,
        0,
        null,
        null,
        null,
        null,
        NOW,
        NOW);
  }

  /** 最小内存候选存储：只覆盖确认路径用到的迁移。 */
  private static final class InMemoryCandidateStore implements MemoryCandidateStore {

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
      return rows.values().stream().toList();
    }

    @Override
    public List<MemoryCandidate> listBySourceRunId(String sourceRunId) {
      return rows.values().stream().toList();
    }

    @Override
    public Optional<MemoryCandidate> findApprovedByFingerprint(
        String profileName, String factFingerprint) {
      return Optional.empty();
    }

    @Override
    public int expirePendingBefore(Instant now) {
      return 0;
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
          mutate(
              c,
              CandidateStatus.WRITING,
              CandidateWriteStage.PRE_SUBMIT,
              targetScope,
              correlationId,
              null));
      return true;
    }

    @Override
    public boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now) {
      return false;
    }

    @Override
    public boolean markSubmitting(String candidateId, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null || c.status() != CandidateStatus.WRITING) {
        return false;
      }
      rows.put(
          candidateId,
          mutate(
              c,
              CandidateStatus.WRITING,
              CandidateWriteStage.SUBMITTING,
              c.targetScope(),
              c.correlationId(),
              null));
      return true;
    }

    @Override
    public boolean rollbackToRetryablePending(String candidateId, String reason, Instant now) {
      MemoryCandidate c = rows.get(candidateId);
      if (c == null) {
        return false;
      }
      rows.put(
          candidateId,
          mutate(
              c,
              CandidateStatus.PENDING,
              CandidateWriteStage.FAILED_RETRYABLE,
              c.targetScope(),
              c.correlationId(),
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
      if (c == null) {
        return false;
      }
      rows.put(
          candidateId,
          mutate(
              c,
              CandidateStatus.APPROVED,
              stage,
              c.targetScope(),
              c.correlationId(),
              writtenEntryId));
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
      return false;
    }

    @Override
    public boolean markPendingReconciliation(String candidateId, String reason, Instant now) {
      return false;
    }

    @Override
    public boolean recordReconciliationIndeterminate(
        String candidateId, String reason, Instant now) {
      return false;
    }

    @Override
    public boolean markRejected(
        String candidateId, String reviewedBy, String reason, Instant reviewedAt) {
      return false;
    }

    @Override
    public List<MemoryCandidate> findUnfinishedWrites() {
      return List.of();
    }

    private static MemoryCandidate mutate(
        MemoryCandidate c,
        CandidateStatus status,
        CandidateWriteStage stage,
        MemoryFactScope targetScope,
        String correlationId,
        String writtenEntryId) {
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
          targetScope,
          c.factFingerprint(),
          correlationId,
          status,
          stage,
          writtenEntryId == null ? c.writtenEntryId() : writtenEntryId,
          c.sensitiveFlagged(),
          c.statusReason(),
          c.attemptCount(),
          c.suggestedExpiresAt(),
          c.expiresAt(),
          c.reviewedBy(),
          c.reviewedAt(),
          c.createdAt(),
          NOW);
    }
  }
}
