package com.sableos.boot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.EmbeddingVector;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeHashes;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.core.profile.Profile;
import com.sableos.core.profile.ProfileContext;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.core.provider.ToolCallRequest;
import com.sableos.core.run.RunContext;
import com.sableos.core.run.RunMode;
import com.sableos.core.security.ToolAuditArgumentMinimizer;
import com.sableos.core.tool.ToolBatchPlan;
import com.sableos.core.tool.ToolExecutionAttributes;
import com.sableos.core.tool.ToolExecutor;
import com.sableos.core.tool.ToolResult;
import com.sableos.knowledge.EmbeddingProviderRegistry;
import com.sableos.knowledge.KnowledgeTools;
import com.sableos.knowledge.LocalKnowledgeBackend;
import com.sableos.knowledge.MockEmbeddingProvider;
import com.sableos.storage.ToolInvocation;
import com.sableos.storage.ToolInvocationRepository;
import com.sableos.tool.ToolRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 063 T022：SQLite 整机验收。
 *
 * <ul>
 *   <li>TC-063-02：重建期间并发检索持续读旧 ACTIVE；失败不中断；重试原子切代且始终仅一条 ACTIVE。
 *   <li>TC-063-05：Agent 绑定隔离、只读并行、最小化审计与 409 删除保护。
 * </ul>
 *
 * <p>向量化使用进程内可控桩（不访问任何外部 API）；TC-063-06 的真实 PostgreSQL 16 对账在 {@link KnowledgePostgresIT}。
 */
@Tag("integration")
@SpringBootTest(classes = {SableOsRuntime.class, KnowledgeIT.EmbeddingOverride.class})
@AutoConfigureMockMvc
class KnowledgeIT {

  private static final Path WORKSPACE = tempDir("sableos-063-it-");
  private static final Path IMPORT_ROOT = WORKSPACE.resolve("knowledge").resolve("imports");
  private static final String ADMIN_TOKEN = "tok-063-admin";
  private static final ControllableEmbeddingProvider EMBEDDING =
      new ControllableEmbeddingProvider();

  static {
    try {
      Files.createDirectories(IMPORT_ROOT);
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
    writeAgent("eng-agent", "kb_eng");
    writeAgent("hr-agent", "kb_hr");
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add(
        "spring.datasource.url",
        () ->
            "jdbc:sqlite:"
                + WORKSPACE.resolve("sableos.db")
                + "?transaction_mode=IMMEDIATE&foreign_keys=on");
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "kb-admin");
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
    // Agent 文件先于知识库创建，启动期存在性校验必须关闭；测试内创建 KB 后再验证绑定。
    registry.add("sableos.knowledge.validate-bindings-on-startup", () -> "false");
    registry.add("sableos.knowledge.build-wait-timeout", () -> "30s");
    registry.add("sableos.embedding.enabled", () -> "true");
    registry.add("sableos.embedding.default-provider", () -> "it-embed");
    registry.add("sableos.embedding.providers[it-embed].type", () -> "mock");
    registry.add("sableos.embedding.providers[it-embed].model", () -> "it-embedding");
    registry.add("sableos.embedding.providers[it-embed].dimension", () -> "8");
  }

  @TestConfiguration
  static class EmbeddingOverride {
    @Bean
    @Primary
    EmbeddingProviderRegistry itEmbeddingProviderRegistry() {
      return new EmbeddingProviderRegistry(true, "it-embed", Map.of("it-embed", EMBEDDING));
    }
  }

  @Autowired private LocalKnowledgeBackend backend;
  @Autowired private KnowledgeTools knowledgeTools;
  @Autowired private ProfileRegistry profileRegistry;
  @Autowired private ToolExecutor toolExecutor;
  @Autowired private ToolInvocationRepository toolInvocations;
  @Autowired private MockMvc mvc;

  @AfterEach
  void resetEmbedding() {
    EMBEDDING.reset();
    ToolExecutionContext.clear();
    ProfileContext.clear();
  }

  @Test
  @DisplayName("TC-063-02：重建阻塞期间并发检索读旧代，失败可重试且无双 ACTIVE")
  void concurrentRetrievalDuringIndexingAndAtomicRetry() throws Exception {
    String kbId = "kb_tc02";
    EMBEDDING.reset();
    backend.create(new KnowledgeCreateRequest(kbId, "tc02", null, "it-embed", null, null, 160, 20));
    KnowledgeIngestResult ingested =
        backend.ingest(kbId, writeImport("tc02-runbook.md", runbook()));
    KnowledgeGeneration first = backend.awaitGeneration(ingested.generationId());
    assertThat(first.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);

    KnowledgeSearchResult before = search(kbId, "restart the service");
    assertThat(before.hits()).isNotEmpty();
    assertThat(before.generationId()).isEqualTo(first.id());

    CountDownLatch entered = EMBEDDING.prepareBlockingFailure();
    KnowledgeGeneration rebuilding = backend.rebuild(kbId);
    assertThat(entered.await(15, TimeUnit.SECONDS)).as("重建应进入向量化阶段并阻塞在可控桩").isTrue();

    ExecutorService readers = Executors.newFixedThreadPool(4);
    List<Future<KnowledgeSearchResult>> futures = new ArrayList<>();
    try {
      for (int index = 0; index < 8; index++) {
        futures.add(readers.submit(() -> search(kbId, "restart the service")));
      }
      for (Future<KnowledgeSearchResult> future : futures) {
        KnowledgeSearchResult during = future.get(15, TimeUnit.SECONDS);
        assertThat(during.generationId()).isEqualTo(first.id());
        assertThat(during.hits()).isNotEmpty();
        assertThat(during.hits().getFirst().citation()).startsWith("[" + kbId + ":");
      }
    } finally {
      readers.shutdownNow();
    }

    EMBEDDING.releaseBlockedIndexing();
    KnowledgeGeneration failed = backend.awaitGeneration(rebuilding.id());
    assertThat(failed.status()).isEqualTo(KnowledgeGenerationStatus.FAILED);
    assertThat(failed.errorSummary()).contains("injected embedding failure");
    assertThat(backend.activeGeneration(kbId).orElseThrow().id()).isEqualTo(first.id());
    assertThat(search(kbId, "restart the service").generationId()).isEqualTo(first.id());

    EMBEDDING.reset();
    backend.retryGeneration(failed.id());
    KnowledgeGeneration newest = backend.generations(kbId).getFirst();
    assertThat(newest.id()).isNotEqualTo(failed.id());
    KnowledgeGeneration retried = backend.awaitGeneration(newest.id());
    assertThat(retried.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(retried.id()).isNotEqualTo(first.id());

    List<KnowledgeGeneration> all = backend.generations(kbId);
    assertThat(
            all.stream().filter(item -> item.status() == KnowledgeGenerationStatus.ACTIVE).count())
        .as("同一知识库任何时刻只能有一条 ACTIVE 代")
        .isEqualTo(1L);
    assertThat(
            all.stream()
                .filter(item -> item.id().equals(first.id()))
                .findFirst()
                .orElseThrow()
                .status())
        .isEqualTo(KnowledgeGenerationStatus.RETIRED);
    assertThat(search(kbId, "restart the service").generationId()).isEqualTo(retried.id());
  }

  @Test
  @DisplayName("TC-063-05：绑定隔离、只读并行、最小化审计与 409 删除保护")
  void bindingIsolationParallelAuditAndDeletionProtection() throws Exception {
    EMBEDDING.reset();
    KnowledgeBase engBase = createBase("kb_eng", "eng-kb", "deploy pipeline restart service");
    createBase("kb_hr", "hr-kb", "vacation leave policy for employees");
    assertThat(backend.activeGeneration("kb_eng")).isPresent();
    assertThat(backend.activeGeneration("kb_hr")).isPresent();

    Profile eng = profileRegistry.get("eng-agent");
    assertThat(eng).isNotNull();
    assertThat(eng.knowledgeBases()).contains("kb_eng").doesNotContain("kb_hr");

    ToolExecutionContext.setAgentName("eng-agent");
    try {
      assertThatThrownBy(() -> knowledgeTools.retrieveKnowledge("vacation policy", "kb_hr", 3))
          .isInstanceOfSatisfying(
              KnowledgeException.class,
              error -> {
                assertThat(error.code()).isEqualTo(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_BOUND);
                assertThat(error.getMessage()).doesNotContain("vacation leave policy");
              });
      String isolated = knowledgeTools.retrieveKnowledge("deploy pipeline", null, 3);
      assertThat(isolated).contains("[" + engBase.id() + ":");
      assertThat(isolated).doesNotContain("[" + "kb_hr" + ":");
    } finally {
      ToolExecutionContext.clear();
    }

    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(knowledgeTools);
    ToolExecutionAttributes attributes = registry.find("retrieve_knowledge").executionAttributes();
    assertThat(attributes.isParallelReadOnly()).isTrue();
    ToolBatchPlan plan =
        ToolBatchPlan.plan(
            List.of(
                new ToolCallRequest("a", "retrieve_knowledge", "{\"query\":\"deploy\"}"),
                new ToolCallRequest("b", "retrieve_knowledge", "{\"query\":\"restart\"}")),
            registry);
    assertThat(plan.steps()).hasSize(1);
    assertThat(plan.steps().getFirst()).isInstanceOf(ToolBatchPlan.ParallelBatch.class);

    ExecutorService parallel = Executors.newFixedThreadPool(2);
    try {
      Future<String> left =
          parallel.submit(
              () -> {
                ToolExecutionContext.setAgentName("eng-agent");
                try {
                  return knowledgeTools.retrieveKnowledge("deploy", "kb_eng", 3);
                } finally {
                  ToolExecutionContext.clear();
                }
              });
      Future<String> right =
          parallel.submit(
              () -> {
                ToolExecutionContext.setAgentName("eng-agent");
                try {
                  return knowledgeTools.retrieveKnowledge("restart", null, 3);
                } finally {
                  ToolExecutionContext.clear();
                }
              });
      assertThat(left.get(15, TimeUnit.SECONDS)).contains("[" + engBase.id() + ":");
      assertThat(right.get(15, TimeUnit.SECONDS)).contains("[" + engBase.id() + ":");
    } finally {
      parallel.shutdownNow();
    }

    String query = "highly confidential acquisition plan";
    String arguments = "{\"query\":\"" + query + "\",\"kbId\":\"kb_eng\",\"topK\":3}";
    String minimized = new ToolAuditArgumentMinimizer().minimize("retrieve_knowledge", arguments);
    assertThat(minimized).doesNotContain(query);
    assertThat(minimized)
        .contains(KnowledgeHashes.sha256Hex(query), "\"kbId\":\"kb_eng\"", "\"topK\":3");

    String sessionId = "session-kb-audit-" + System.nanoTime();
    String runId = "run-kb-audit-" + System.nanoTime();
    ProfileContext.set(eng);
    try (RunContext.Scope ignored =
        RunContext.open(
            new RunContext(runId, null, sessionId, "web", RunMode.NORMAL, null, null, null))) {
      ToolResult result =
          toolExecutor.execute(
              sessionId, new ToolCallRequest("call-kb-audit", "retrieve_knowledge", arguments));
      assertThat(result.success()).isTrue();
    } finally {
      ProfileContext.clear();
    }
    List<ToolInvocation> audit =
        toolInvocations.findBySessionIdOrderByIdDesc(sessionId, Pageable.ofSize(5));
    assertThat(audit).isNotEmpty();
    assertThat(audit.getFirst().getInputJson())
        .doesNotContain(query)
        .contains(KnowledgeHashes.sha256Hex(query), "\"kbId\":\"kb_eng\"", "\"topK\":3");

    mvc.perform(
            delete("/api/v1/knowledge-bases/kb_eng")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                .value(409))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                    "$.data.errorCode")
                .value("KNOWLEDGE_BASE_IN_USE"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                    "$.data.boundAgents[0]")
                .value("eng-agent"));
    assertThat(backend.find("kb_eng")).isPresent();

    KnowledgeBase unused = createBase("kb_unused", "unused-kb", "unused document");
    assertThat(unused.id()).isEqualTo("kb_unused");
    mvc.perform(
            delete("/api/v1/knowledge-bases/kb_unused")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    assertThat(backend.find("kb_unused")).isEmpty();
  }

  private KnowledgeBase createBase(String id, String name, String content) {
    KnowledgeBase base =
        backend.create(new KnowledgeCreateRequest(id, name, null, "it-embed", null, null, 160, 20));
    KnowledgeIngestResult result =
        backend.ingest(
            base.id(), writeImport(id + "-guide.md", "# " + name + "\n\n" + content + "\n"));
    KnowledgeGeneration generation = backend.awaitGeneration(result.generationId());
    assertThat(generation.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    return base;
  }

  private KnowledgeSearchResult search(String kbId, String query) {
    return backend.search(new KnowledgeSearchRequest(kbId, query, 3));
  }

  private static String runbook() {
    return """
        # Service runbook

        Restart the service with systemctl restart sableos and verify the health endpoint.
        """;
  }

  private static Path writeImport(String fileName, String content) {
    try {
      Files.createDirectories(IMPORT_ROOT);
      Path file = IMPORT_ROOT.resolve(fileName);
      Files.writeString(file, content, StandardCharsets.UTF_8);
      return file;
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static void writeAgent(String name, String kbId) {
    try {
      Path file = WORKSPACE.resolve("agents").resolve(name).resolve("AGENT.md");
      Files.createDirectories(file.getParent());
      Files.writeString(
          file,
          """
          ---
          name: %s
          description: 063 knowledge IT
          provider:
            name: mock
            model: mock-model
          tools: [retrieve_knowledge]
          knowledge_bases: [%s]
          settings:
            max_iterations: 4
          ---
          你是 %s。
          """
              .formatted(name, kbId, name),
          StandardCharsets.UTF_8);
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path.toRealPath();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  /** 可控离线向量桩：只记录索引线程名，不区分外部网络；reset 后完全健康。 */
  static final class ControllableEmbeddingProvider implements EmbeddingProvider {

    private static final int DIMENSION = 8;
    private static final long BLOCK_SECONDS = 20L;

    private final MockEmbeddingProvider delegate =
        new MockEmbeddingProvider("it-embed", "it-embedding", DIMENSION);
    private final AtomicBoolean blockNext = new AtomicBoolean();
    private final AtomicBoolean failNext = new AtomicBoolean();
    private volatile CountDownLatch entered = new CountDownLatch(0);
    private volatile CountDownLatch release = new CountDownLatch(1);

    ControllableEmbeddingProvider() {
      release.countDown();
    }

    CountDownLatch prepareBlockingFailure() {
      blockNext.set(true);
      failNext.set(true);
      entered = new CountDownLatch(1);
      release = new CountDownLatch(1);
      return entered;
    }

    void releaseBlockedIndexing() {
      release.countDown();
    }

    void reset() {
      CountDownLatch current = release;
      current.countDown();
      blockNext.set(false);
      failNext.set(false);
      entered = new CountDownLatch(0);
      release = new CountDownLatch(1);
      release.countDown();
    }

    @Override
    public String name() {
      return delegate.name();
    }

    @Override
    public String model() {
      return delegate.model();
    }

    @Override
    public int dimension() {
      return DIMENSION;
    }

    @Override
    public EmbeddingVector embed(String text) {
      boolean indexing = Thread.currentThread().getName().startsWith("knowledge-embed-");
      if (indexing && blockNext.compareAndSet(true, false)) {
        entered.countDown();
        try {
          if (!release.await(BLOCK_SECONDS, TimeUnit.SECONDS)) {
            throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "可控桩等待超时", true);
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new KnowledgeException(
              KnowledgeErrorCode.INDEX_BUILD_FAILED, "可控桩被中断", true, interrupted);
        }
      }
      if (indexing && failNext.getAndSet(false)) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "injected embedding failure", true);
      }
      return delegate.embed(text);
    }
  }
}
