package com.sableos.memory.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sableos.core.memory.CandidateStatus;
import com.sableos.core.memory.CandidateWriteStage;
import com.sableos.core.memory.MemoryCandidate;
import com.sableos.core.memory.MemoryCandidateStore;
import com.sableos.core.memory.MemoryExtractionConfig;
import com.sableos.core.memory.MemoryExtractor;
import com.sableos.core.memory.MemoryFactScope;
import com.sableos.core.memory.SensitiveExtractionPolicy;
import com.sableos.core.profile.Profile;
import com.sableos.core.provider.ProviderResponse;
import com.sableos.core.provider.ProviderService;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunStatus;
import com.sableos.core.security.SensitiveDataSanitizer;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionMessage;
import com.sableos.storage.LlmCall;
import com.sableos.storage.LlmCallRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-027-01：门闩隔离主运行终态、PREFLIGHT 排除、独立 llm_calls 审计回填、提取失败不污染终态。 */
class LlmMemoryExtractorTest {

  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private MemoryExtractionExecutor executor;

  @AfterEach
  void tearDown() {
    if (executor != null) {
      executor.close();
    }
  }

  @Test
  @DisplayName("门闩未释放时 submitAsync 立即返回，主线程零阻塞")
  void submitAsync_doesNotBlockOnLatch() throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    StubCandidateStore store = new StubCandidateStore();
    ProviderService provider = providerReturning(latch, "[]");
    executor = new MemoryExtractionExecutor(2, 8);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    long startedAt = System.nanoTime();
    MemoryExtractor.SubmitOutcome outcome =
        extractor.submitAsync(request(enabledProfile(), RunMode.NORMAL));
    long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;

    // 提交立刻返回（毫秒级），不等待 5 秒门闩。
    assertThat(outcome).isEqualTo(MemoryExtractor.SubmitOutcome.SUBMITTED);
    assertThat(elapsedMs).isLessThan(2000L);

    latch.countDown();
    assertThat(executor.awaitIdle(5000L)).isTrue();
  }

  @Test
  @DisplayName("门闩释放后生成候选，带来源、分类、时效与独立模型审计")
  void extractNow_persistsCandidateWithAudit() {
    StubCandidateStore store = new StubCandidateStore();
    String json =
        "[{\"summary\":\"项目统一使用 ReentrantLock\",\"category\":\"CONVENTION\","
            + "\"scope\":\"CORE\",\"ttlDays\":90}]";
    ProviderService provider = providerReturning(new CountDownLatch(0), json);
    executor = new MemoryExtractionExecutor(2, 8);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            llmCalls(42L),
            CLOCK);

    List<MemoryCandidate> persisted =
        extractor.extractNow(request(enabledProfile(), RunMode.NORMAL));

    assertThat(persisted).hasSize(1);
    MemoryCandidate candidate = persisted.get(0);
    assertThat(candidate.profileName()).isEqualTo("agent-a");
    assertThat(candidate.sourceSessionId()).isEqualTo("web:u1:agent-a");
    assertThat(candidate.category()).isEqualTo(com.sableos.core.memory.MemoryCategory.CONVENTION);
    assertThat(candidate.suggestedScope()).isEqualTo(MemoryFactScope.CORE);
    assertThat(candidate.suggestedExpiresAt()).isAfter(NOW);
    assertThat(candidate.extractionLlmCallId()).isEqualTo(42L);
    // 确认前零正式写入：状态为 PENDING + NONE。
    assertThat(candidate.status()).isEqualTo(CandidateStatus.PENDING);
    assertThat(candidate.writeStage()).isEqualTo(CandidateWriteStage.NONE);
    assertThat(store.inserted).hasSize(1);
  }

  @Test
  @DisplayName("Agent 未启用提取时零候选、零模型调用")
  void disabledAgent_skipped() {
    StubCandidateStore store = new StubCandidateStore();
    AtomicInteger calls = new AtomicInteger();
    ProviderService provider =
        (sessionId, profile, request) -> {
          calls.incrementAndGet();
          return new ProviderResponse("[]", List.of(), null, null);
        };
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    MemoryExtractor.SubmitOutcome outcome =
        extractor.submitAsync(request(disabledProfile(), RunMode.NORMAL));

    assertThat(outcome).isEqualTo(MemoryExtractor.SubmitOutcome.SKIPPED_DISABLED);
    assertThat(calls.get()).isZero();
    assertThat(store.inserted).isEmpty();
  }

  @Test
  @DisplayName("实例级总开关关闭时任何 Agent 都不触发")
  void instanceDisabled_skipped() {
    StubCandidateStore store = new StubCandidateStore();
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            providerReturning(new CountDownLatch(0), "[]"),
            executor,
            MemoryExtractionProperties.defaults(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    assertThat(extractor.submitAsync(request(enabledProfile(), RunMode.NORMAL)))
        .isEqualTo(MemoryExtractor.SubmitOutcome.SKIPPED_DISABLED);
  }

  @Test
  @DisplayName("PREFLIGHT 运行被硬排除，即使 Agent 已启用")
  void preflight_skipped() {
    StubCandidateStore store = new StubCandidateStore();
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            providerReturning(new CountDownLatch(0), "[]"),
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    assertThat(extractor.submitAsync(request(enabledProfile(), RunMode.PREFLIGHT)))
        .isEqualTo(MemoryExtractor.SubmitOutcome.SKIPPED_PREFLIGHT);
  }

  @Test
  @DisplayName("非 COMPLETED 终态不触发提取")
  void nonCompleted_skipped() {
    StubCandidateStore store = new StubCandidateStore();
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            providerReturning(new CountDownLatch(0), "[]"),
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    MemoryExtractor.ExtractionRequest failed =
        new MemoryExtractor.ExtractionRequest(
            "run-1", RunMode.NORMAL, RunStatus.FAILED, session(), enabledProfile());

    assertThat(extractor.submitAsync(failed))
        .isEqualTo(MemoryExtractor.SubmitOutcome.SKIPPED_NON_COMPLETED);
  }

  @Test
  @DisplayName("提取模型抛异常时被隔离：extractNow 返回空列表，不向上抛")
  void providerFailure_isolated() {
    StubCandidateStore store = new StubCandidateStore();
    ProviderService provider =
        (sessionId, profile, request) -> {
          throw new IllegalStateException("上游 500");
        };
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor extractor =
        new LlmMemoryExtractor(
            store,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    List<MemoryCandidate> persisted =
        extractor.extractNow(request(enabledProfile(), RunMode.NORMAL));

    assertThat(persisted).isEmpty();
    assertThat(store.inserted).isEmpty();
  }

  @Test
  @DisplayName("敏感命中 SKIP 策略时该条跳过；FLAG_FOR_REVIEW 脱敏并标记")
  void sensitiveContent_handledByPolicy() {
    StubCandidateStore skipStore = new StubCandidateStore();
    ProviderService provider =
        providerReturning(
            new CountDownLatch(0),
            "[{\"summary\":\"api_key=sk-abc123456789012\",\"category\":\"FACT\"}]");
    executor = new MemoryExtractionExecutor(1, 4);
    LlmMemoryExtractor skipExtractor =
        new LlmMemoryExtractor(
            skipStore,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);

    assertThat(
            skipExtractor.extractNow(
                request(profileWithPolicy(SensitiveExtractionPolicy.SKIP), RunMode.NORMAL)))
        .isEmpty();

    StubCandidateStore flagStore = new StubCandidateStore();
    LlmMemoryExtractor flagExtractor =
        new LlmMemoryExtractor(
            flagStore,
            provider,
            executor,
            enabledProperties(),
            new SensitiveDataSanitizer(List.of()),
            null,
            CLOCK);
    List<MemoryCandidate> flagged =
        flagExtractor.extractNow(
            request(profileWithPolicy(SensitiveExtractionPolicy.FLAG_FOR_REVIEW), RunMode.NORMAL));

    assertThat(flagged).hasSize(1);
    assertThat(flagged.get(0).sensitiveFlagged()).isTrue();
    assertThat(flagged.get(0).factSummary()).doesNotContain("sk-abc123456789012");
  }

  // ---------------------------------------------------------------- 夹具

  private static MemoryExtractionProperties enabledProperties() {
    return new MemoryExtractionProperties(true, 2, 8, java.time.Duration.ofSeconds(5), "", "");
  }

  private static MemoryExtractionConfig enabledConfig(SensitiveExtractionPolicy policy) {
    return new MemoryExtractionConfig(true, null, null, Set.of(), Set.of(), 30, 5, policy);
  }

  private static Profile enabledProfile() {
    return profileWithPolicy(SensitiveExtractionPolicy.FLAG_FOR_REVIEW);
  }

  private static Profile profileWithPolicy(SensitiveExtractionPolicy policy) {
    return new Profile(
        "agent-a",
        "desc",
        null,
        new Profile.ProviderRef("mock", "mock-chat", null),
        List.of("save_memory"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null),
        Profile.ToolDiscoveryConfig.DISABLED,
        Profile.DelegationConfig.DISABLED,
        enabledConfig(policy));
  }

  private static Profile disabledProfile() {
    return new Profile(
        "agent-a",
        "desc",
        null,
        new Profile.ProviderRef("mock", "mock-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static Session session() {
    Session session =
        Session.rehydrate(
            "web:u1:agent-a",
            "agent-a",
            "web",
            "u1",
            "active",
            NOW,
            NOW,
            List.of(
                SessionMessage.user("以后并发锁统一用 ReentrantLock"),
                SessionMessage.assistant(new ProviderResponse("好的，已记录这个约定。", List.of(), null))),
            "u1",
            SessionVisibility.PROTECTED,
            1L);
    return session;
  }

  private static MemoryExtractor.ExtractionRequest request(Profile profile, RunMode mode) {
    return new MemoryExtractor.ExtractionRequest(
        "run-1", mode, RunStatus.COMPLETED, session(), profile);
  }

  private static ProviderService providerReturning(CountDownLatch latch, String content) {
    return (sessionId, profile, request) -> {
      try {
        latch.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      return new ProviderResponse(content, List.of(), null, null);
    };
  }

  private static LlmCallRepository llmCalls(Long id) {
    LlmCallRepository repository = mock(LlmCallRepository.class);
    LlmCall call = mock(LlmCall.class);
    when(call.getId()).thenReturn(id);
    when(repository.findTopBySessionIdOrderByIdDesc(anyString())).thenReturn(Optional.of(call));
    return repository;
  }

  private static final class StubCandidateStore implements MemoryCandidateStore {

    private final List<MemoryCandidate> inserted = new ArrayList<>();

    @Override
    public MemoryCandidate insert(MemoryCandidate candidate) {
      inserted.add(candidate);
      return candidate;
    }

    @Override
    public Optional<MemoryCandidate> findById(String candidateId) {
      return inserted.stream().filter(c -> c.id().equals(candidateId)).findFirst();
    }

    @Override
    public Optional<MemoryCandidate> findByProfileAndId(String profileName, String candidateId) {
      return inserted.stream()
          .filter(c -> c.profileName().equals(profileName) && c.id().equals(candidateId))
          .findFirst();
    }

    @Override
    public List<MemoryCandidate> listByProfile(
        String profileName, CandidateStatus statusFilter, int limit) {
      return inserted;
    }

    @Override
    public List<MemoryCandidate> listBySourceRunId(String sourceRunId) {
      return inserted;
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
        com.sableos.core.memory.MemoryCategory category,
        Instant expiresAt,
        String factFingerprint,
        String correlationId,
        String reviewedBy,
        Instant reviewedAt) {
      return false;
    }

    @Override
    public boolean reclaimFromReconciliation(String candidateId, String operatorId, Instant now) {
      return false;
    }

    @Override
    public boolean markSubmitting(String candidateId, Instant now) {
      return false;
    }

    @Override
    public boolean rollbackToRetryablePending(String candidateId, String reason, Instant now) {
      return false;
    }

    @Override
    public boolean markApproved(
        String candidateId,
        CandidateWriteStage stage,
        String writtenEntryId,
        String statusReason,
        Instant now) {
      return false;
    }

    @Override
    public boolean markDeduplicatedApproved(
        String candidateId,
        MemoryFactScope targetScope,
        String approvedContent,
        com.sableos.core.memory.MemoryCategory category,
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
  }
}
