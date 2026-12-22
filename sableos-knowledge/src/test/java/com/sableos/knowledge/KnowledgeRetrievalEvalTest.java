package com.sableos.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeDegradeReason;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.core.knowledge.RetrievalOptions;
import com.sableos.core.knowledge.RetrievalPipeline;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-063-03 / TC-063-04：离线同义召回、双路降级与混维 fail-fast。 */
class KnowledgeRetrievalEvalTest {

  @TempDir Path temp;

  @Test
  @DisplayName("TC-063-03 十篇同义夹具：混合 RRF Recall@5 严格高于关键词单路")
  void hybridRecallBeatsKeywordOnly() throws IOException {
    MockEmbeddingProvider mock = new MockEmbeddingProvider("eval-mock", "mock-embedding", 64);
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(
            temp, Map.of("eval-mock", mock), Duration.ofSeconds(5));
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "eval-kb", "eval-mock");

    Map<String, String> docs = evalDocuments();
    for (Map.Entry<String, String> entry : docs.entrySet()) {
      var result =
          fixture
              .backend()
              .ingest(kb.id(), KnowledgeTestSupport.write(temp, entry.getKey(), entry.getValue()));
      fixture.pipeline().awaitGeneration(result.generationId());
    }
    KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
    RetrievalPipeline retrieval =
        new RetrievalPipeline(
            new RetrievalOptions(
                5, 20, 60, 1.0d, 1.0d, Duration.ofSeconds(5), Duration.ofSeconds(30)));

    List<QueryCase> cases = queryCases();
    double keywordRecall = recall(retrieval, fixture, active, cases, null);
    double hybridRecall = recall(retrieval, fixture, active, cases, mock);

    assertThat(keywordRecall).isLessThan(1.0d);
    assertThat(hybridRecall).isGreaterThan(keywordRecall);
    assertThat(hybridRecall).isGreaterThanOrEqualTo(0.7d);
  }

  @Test
  @DisplayName("TC-063-03 无 embedding / 超时均显式 degraded，不返回 500")
  void degradesWhenEmbeddingUnavailable() {
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixture(temp, List.of(), Duration.ofMillis(20));
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "degrade-kb", null);
    try {
      var result =
          fixture
              .backend()
              .ingest(
                  kb.id(),
                  KnowledgeTestSupport.write(temp, "degrade.md", "# Degrade\nkeyword path works"));
      fixture.pipeline().awaitGeneration(result.generationId());
    } catch (IOException error) {
      throw new AssertionError(error);
    }
    KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
    RetrievalPipeline retrieval =
        new RetrievalPipeline(
            new RetrievalOptions(
                5, 20, 60, 1.0d, 1.0d, Duration.ofMillis(20), Duration.ofSeconds(30)));
    KnowledgeSearchRequest request = new KnowledgeSearchRequest(kb.id(), "keyword", 5);

    KnowledgeSearchResult noProvider =
        retrieval.retrieve(
            request,
            active.id(),
            null,
            fixture.store()::keywordSearch,
            fixture.store()::vectorSearch);
    assertThat(noProvider.degraded()).isTrue();
    assertThat(noProvider.degradeReason())
        .isEqualTo(KnowledgeDegradeReason.EMBEDDING_NOT_CONFIGURED);

    EmbeddingProvider failing =
        new EmbeddingProvider() {
          @Override
          public String name() {
            return "failing";
          }

          @Override
          public String model() {
            return "failing";
          }

          @Override
          public int dimension() {
            return 4;
          }

          @Override
          public EmbeddingVector embed(String text) {
            throw new KnowledgeException(KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "down", true);
          }
        };
    KnowledgeSearchResult unavailable =
        retrieval.retrieve(
            request,
            active.id(),
            failing,
            fixture.store()::keywordSearch,
            fixture.store()::vectorSearch);
    assertThat(unavailable.degraded()).isTrue();
    assertThat(unavailable.degradeReason()).isEqualTo(KnowledgeDegradeReason.EMBEDDING_UNAVAILABLE);

    EmbeddingProvider slow =
        new EmbeddingProvider() {
          @Override
          public String name() {
            return "slow";
          }

          @Override
          public String model() {
            return "slow";
          }

          @Override
          public int dimension() {
            return 4;
          }

          @Override
          public EmbeddingVector embed(String text) {
            try {
              Thread.sleep(200L);
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
            return new EmbeddingVector(new float[] {1.0f, 0.0f, 0.0f, 0.0f});
          }
        };
    KnowledgeSearchResult timedOut =
        retrieval.retrieve(
            request,
            active.id(),
            slow,
            fixture.store()::keywordSearch,
            fixture.store()::vectorSearch);
    assertThat(timedOut.degraded()).isTrue();
    assertThat(timedOut.degradeReason()).isEqualTo(KnowledgeDegradeReason.EMBEDDING_UNAVAILABLE);
  }

  @Test
  @DisplayName("TC-063-04 维度变化 fail-fast，失败代不替换旧 ACTIVE")
  void mixedDimensionsFailFastWithoutReplacingActiveGeneration() throws IOException {
    EmbeddingProvider stable = new MockEmbeddingProvider("stable", "stable", 4);
    AlternatingProvider drifting = new AlternatingProvider();
    KnowledgeTestSupport.Fixture fixture =
        KnowledgeTestSupport.fixtureWithProviders(
            temp, Map.of("stable", stable, "drift", drifting), Duration.ofSeconds(5));
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "dimension-kb", "stable");
    var first =
        fixture
            .backend()
            .ingest(
                kb.id(),
                KnowledgeTestSupport.write(
                    temp, "first.md", "# First\n" + "stable content ".repeat(80)));
    KnowledgeGeneration firstGeneration = fixture.pipeline().awaitGeneration(first.generationId());
    assertThat(firstGeneration.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);

    KnowledgeBase current = fixture.store().findKnowledgeBase(kb.id()).orElseThrow();
    KnowledgeBase switched =
        new KnowledgeBase(
            current.id(),
            current.name(),
            current.description(),
            "drift",
            "drift",
            4,
            current.chunkSize(),
            current.chunkOverlap(),
            current.activeGenerationId(),
            current.status(),
            current.createdAt(),
            java.time.Instant.now());
    fixture.store().updateKnowledgeBase(switched);

    var second =
        fixture
            .backend()
            .ingest(
                kb.id(),
                KnowledgeTestSupport.write(
                    temp, "second.md", "# Second\n" + "drifting content ".repeat(80)));
    KnowledgeGeneration failed = fixture.pipeline().awaitGeneration(second.generationId());

    assertThat(failed.status()).isEqualTo(KnowledgeGenerationStatus.FAILED);
    assertThat(failed.errorSummary()).contains("维度").contains("STAGING");
    assertThat(fixture.store().activeGeneration(kb.id()).orElseThrow().id())
        .isEqualTo(firstGeneration.id());
    assertThat(fixture.store().activeGeneration(kb.id()).orElseThrow().status())
        .isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThatThrownBy(() -> TwoStageIndexPipeline.validateDimension(4, 8))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error ->
                assertThat(error.code())
                    .isEqualTo(KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH));
  }

  private static double recall(
      RetrievalPipeline retrieval,
      KnowledgeTestSupport.Fixture fixture,
      KnowledgeGeneration active,
      List<QueryCase> cases,
      EmbeddingProvider provider) {
    int hits = 0;
    for (QueryCase query : cases) {
      KnowledgeSearchResult result =
          retrieval.retrieve(
              query.request(active.kbId()),
              active.id(),
              provider,
              fixture.store()::keywordSearch,
              fixture.store()::vectorSearch);
      boolean found =
          result.hits().stream()
              .anyMatch(hit -> hit.chunk().docPath().equals(query.expectedPath()));
      if (found) {
        hits++;
      }
    }
    return (double) hits / cases.size();
  }

  private static Map<String, String> evalDocuments() {
    Map<String, String> docs = new LinkedHashMap<>();
    docs.put("laptop.md", "# Device\nlaptop battery runtime lasts all day");
    docs.put("security.md", "# Governance\nsecurity controls and safety review");
    docs.put("refund.md", "# Billing\nrefund policy for returned products");
    docs.put("vacation.md", "# People\nvacation leave approval workflow");
    docs.put("alpha.md", "# Alpha\nalpha launch protocol details");
    docs.put("beta.md", "# Beta\nbeta backup schedule details");
    docs.put("gamma.md", "# Gamma\ngamma network policy details");
    docs.put("delta.md", "# Delta\ndelta incident response details");
    docs.put("epsilon.md", "# Epsilon\nepsilon audit checklist details");
    docs.put("zeta.md", "# Zeta\nzeta migration runbook details");
    return docs;
  }

  private static List<QueryCase> queryCases() {
    List<QueryCase> cases = new ArrayList<>();
    cases.add(new QueryCase("notebook autonomy", "laptop.md"));
    cases.add(new QueryCase("safety compliance", "security.md"));
    cases.add(new QueryCase("money-back reimbursement", "refund.md"));
    cases.add(new QueryCase("holiday", "vacation.md"));
    cases.add(new QueryCase("alpha launch protocol", "alpha.md"));
    cases.add(new QueryCase("beta backup schedule", "beta.md"));
    cases.add(new QueryCase("gamma network policy", "gamma.md"));
    cases.add(new QueryCase("delta incident response", "delta.md"));
    cases.add(new QueryCase("epsilon audit checklist", "epsilon.md"));
    cases.add(new QueryCase("zeta migration runbook", "zeta.md"));
    return List.copyOf(cases);
  }

  private record QueryCase(String query, String expectedPath) {
    private KnowledgeSearchRequest request(String kbId) {
      return new KnowledgeSearchRequest(kbId, query, 5);
    }
  }

  /** dimension() 固定为 4，但第二次调用返回 dim=8，模拟同代混维写入。 */
  private static final class AlternatingProvider implements EmbeddingProvider {

    private final AtomicInteger calls = new AtomicInteger();

    @Override
    public String name() {
      return "drift";
    }

    @Override
    public String model() {
      return "drift";
    }

    @Override
    public int dimension() {
      return 4;
    }

    @Override
    public EmbeddingVector embed(String text) {
      int call = calls.incrementAndGet();
      if (call % 2 == 0) {
        return new EmbeddingVector(new float[] {1, 0, 0, 0, 1, 0, 0, 0});
      }
      return new EmbeddingVector(new float[] {1, 0, 0, 0});
    }
  }
}
