package com.sableos.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDegradeReason;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeHashes;
import com.sableos.core.knowledge.KnowledgeHit;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefSnippetFormatter;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import com.sableos.core.tool.ToolBatchPlan;
import com.sableos.tool.ToolRegistry;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T016：绑定隔离、空命中/异常语义、只读并行、最小化审计与 019 预算衔接。 */
class KnowledgeToolsTest {

  @AfterEach
  void clearContext() {
    ToolExecutionContext.clear();
  }

  @Test
  @DisplayName("retrieve_knowledge 可由 021 归入只读并行批次")
  void registersAsParallelReadOnly() {
    StubBackend backend = new StubBackend(request -> emptyResult(request.kbId()));
    KnowledgeTools tools =
        new KnowledgeTools(backend, new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))), 5, 20);
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(tools);

    ToolBatchPlan plan =
        ToolBatchPlan.plan(
            List.of(
                new ToolCallRequest("a", "retrieve_knowledge", "{\"query\":\"a\"}"),
                new ToolCallRequest("b", "retrieve_knowledge", "{\"query\":\"b\"}")),
            registry);

    assertThat(registry.find("retrieve_knowledge").executionAttributes().isParallelReadOnly())
        .isTrue();
    assertThat(plan.steps()).hasSize(1);
    assertThat(plan.steps().get(0)).isInstanceOf(ToolBatchPlan.ParallelBatch.class);
  }

  @Test
  @DisplayName("越权 KB 返回 KNOWLEDGE_BASE_NOT_BOUND，且完全不访问后端、不泄漏内容")
  void unauthorizedHasZeroLeakage() {
    StubBackend backend =
        new StubBackend(
            request -> {
              throw new AssertionError("越权请求不得到达 backend");
            });
    KnowledgeTools tools =
        new KnowledgeTools(backend, new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))), 5, 20);
    ToolExecutionContext.setAgentName("eng-agent");

    assertThatThrownBy(() -> tools.retrieveKnowledge("secret query", "hr-kb", 5))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> {
              assertThat(error.code()).isEqualTo(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_BOUND);
              assertThat(error.getMessage()).doesNotContain("secret query", "TOP SECRET");
            });
    assertThat(backend.calls).isEmpty();
  }

  @Test
  @DisplayName("空命中是成功结果；后端异常保持异常语义")
  void emptyHitsVersusFailure() {
    KnowledgeTools empty =
        new KnowledgeTools(
            new StubBackend(request -> emptyResult(request.kbId())),
            new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))),
            5,
            20);
    ToolExecutionContext.setAgentName("eng-agent");
    String emptyOutput = empty.retrieveKnowledge("nothing", null, null);
    assertThat(emptyOutput).contains("\"hitCount\":0", "没有命中知识库片段");

    KnowledgeTools failing =
        new KnowledgeTools(
            new StubBackend(
                request -> {
                  throw new KnowledgeException(
                      KnowledgeErrorCode.SEARCH_FAILED, "backend unavailable", true);
                }),
            new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))),
            5,
            20);
    assertThatThrownBy(() -> failing.retrieveKnowledge("anything", null, null))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.SEARCH_FAILED));
  }

  @Test
  @DisplayName("输出保留稳定引用、降级尾行与机读 hitCount/degraded")
  void rendersCitationAndDegradation() {
    KnowledgeChunk chunk = chunk("eng-kb", "docs/runbook.md", 3, "restart the service");
    StubBackend backend =
        new StubBackend(
            request ->
                new KnowledgeSearchResult(
                    request.kbId(),
                    "kgen_1",
                    true,
                    KnowledgeDegradeReason.EMBEDDING_NOT_CONFIGURED,
                    List.of(
                        new KnowledgeHit(
                            chunk, 0.5d, 1, null, "keywordRank=1;rrfScore=0.50000000")),
                    3));
    KnowledgeTools tools =
        new KnowledgeTools(backend, new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))), 5, 20);
    ToolExecutionContext.setAgentName("eng-agent");

    String output = tools.retrieveKnowledge("restart", null, null);

    assertThat(output)
        .contains("[eng-kb:docs/runbook.md#3]")
        .contains("\"hitCount\":1")
        .contains("\"degraded\":true")
        .contains("degraded=true reason=EMBEDDING_NOT_CONFIGURED");
  }

  @Test
  @DisplayName("048 最小化审计只留 queryHash / kbId / topK，不落原始查询")
  void auditMinimizesQuery() {
    String query = "highly sensitive internal acquisition plan";
    String minimized =
        new ToolAuditArgumentMinimizer()
            .minimize(
                "retrieve_knowledge",
                "{\"query\":\"" + query + "\",\"kbId\":\"eng-kb\",\"topK\":3}");

    assertThat(minimized)
        .doesNotContain(query)
        .contains("\"queryHash\":\"" + KnowledgeHashes.sha256Hex(query) + "\"")
        .contains("\"kbId\":\"eng-kb\"")
        .contains("\"topK\":3")
        .contains("\"operation\":\"retrieve-knowledge\"");
  }

  @Test
  @DisplayName("大结果可被 019 ToolResultRefSnippetFormatter 压缩并保留回查引用")
  void largeOutputFitsToolResultRefContract() {
    String large = "x".repeat(24_000);
    KnowledgeChunk chunk = chunk("eng-kb", "docs/large.md", 0, large);
    KnowledgeTools tools =
        new KnowledgeTools(
            new StubBackend(
                request ->
                    new KnowledgeSearchResult(
                        request.kbId(),
                        "kgen_1",
                        false,
                        null,
                        List.of(new KnowledgeHit(chunk, 1.0d, 1, 1, "rrfScore=1")),
                        1)),
            new MapBindings(Map.of("eng-agent", Set.of("eng-kb"))),
            5,
            20);
    ToolExecutionContext.setAgentName("eng-agent");
    String output = tools.retrieveKnowledge("large", null, null);

    ToolResultRef ref =
        new ToolResultRef(
            "tref_0123456789abcdef",
            "session-1",
            "run-1",
            null,
            null,
            0,
            "retrieve_knowledge",
            output.length(),
            8000,
            "",
            KnowledgeHashes.sha256Hex(output),
            "INLINE_CACHE",
            null,
            ToolResultRefStatus.AVAILABLE,
            Instant.now(),
            null);
    String snippet = ToolResultRefSnippetFormatter.format(ref, output, 400, 200);

    assertThat(output.length()).isGreaterThan(16_384);
    assertThat(snippet.length()).isLessThan(output.length());
    assertThat(snippet).contains("ref_id: tref_0123456789abcdef", "tool: retrieve_knowledge");
  }

  private static KnowledgeSearchResult emptyResult(String kbId) {
    return new KnowledgeSearchResult(kbId, "kgen_1", false, null, List.of(), 1);
  }

  private static KnowledgeChunk chunk(String kbId, String path, int index, String content) {
    return new KnowledgeChunk(
        "kchk_" + index,
        kbId,
        "kgen_1",
        "kdoc_1",
        path,
        path,
        "Operations",
        index,
        index + 1,
        index + 1,
        null,
        null,
        content,
        Math.max(1, content.length() / 4),
        KnowledgeHashes.sha256Hex(content));
  }

  private static final class MapBindings implements KnowledgeBindingService {

    private final Map<String, Set<String>> values;

    private MapBindings(Map<String, Set<String>> values) {
      this.values = Map.copyOf(values);
    }

    @Override
    public Set<String> boundKnowledgeBases(String agentName) {
      return values.getOrDefault(agentName, Set.of());
    }

    @Override
    public boolean isBound(String agentName, String kbId) {
      return boundKnowledgeBases(agentName).contains(kbId);
    }
  }

  private static final class StubBackend implements KnowledgeBackend {

    private final Search search;
    private final List<KnowledgeSearchRequest> calls = new ArrayList<>();

    private StubBackend(Search search) {
      this.search = search;
    }

    @Override
    public KnowledgeBase create(com.sableos.core.knowledge.KnowledgeCreateRequest request) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<KnowledgeBase> find(String kbId) {
      return Optional.empty();
    }

    @Override
    public List<KnowledgeBase> list() {
      return List.of();
    }

    @Override
    public KnowledgeIngestResult ingest(String kbId, Path source) {
      throw new UnsupportedOperationException();
    }

    @Override
    public KnowledgeSearchResult search(KnowledgeSearchRequest request) {
      calls.add(request);
      return search.find(request);
    }

    @Override
    public List<KnowledgeGeneration> generations(String kbId) {
      return List.of();
    }

    @Override
    public Optional<KnowledgeGeneration> activeGeneration(String kbId) {
      return Optional.empty();
    }

    @Override
    public void retryGeneration(String generationId) {
      throw new UnsupportedOperationException();
    }
  }

  @FunctionalInterface
  private interface Search {
    KnowledgeSearchResult find(KnowledgeSearchRequest request);
  }
}
