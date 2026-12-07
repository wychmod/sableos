package com.sableos.boot.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.cli.SableOsRuntime;
import com.sableos.core.artifact.ArtifactAvailability;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactCleanupGate;
import com.sableos.core.artifact.ArtifactCleanupService;
import com.sableos.core.artifact.ArtifactContentReader;
import com.sableos.core.artifact.ArtifactFileStore;
import com.sableos.core.artifact.ArtifactObjectState;
import com.sableos.core.artifact.ArtifactReference;
import com.sableos.core.artifact.ArtifactStatus;
import com.sableos.core.artifact.ArtifactStore;
import com.sableos.core.artifact.CleanupRunStatus;
import com.sableos.core.artifact.DefaultArtifactCleanupServiceImpl;
import com.sableos.core.artifact.DefaultTemporaryArtifactRegistry;
import com.sableos.core.artifact.ReferenceKind;
import com.sableos.core.artifact.TemporaryArtifact;
import com.sableos.core.prompt.ToolResultRef;
import com.sableos.core.prompt.ToolResultRefContent;
import com.sableos.core.prompt.ToolResultRefStatus;
import com.sableos.core.prompt.ToolResultRefStore;
import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.run.RunStore;
import com.sableos.storage.artifact.JpaArtifactStore;
import com.sableos.storage.prompt.JpaToolResultRefStore;
import com.sableos.storage.prompt.ToolResultRefRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 034 / TC-034-01~04 整机验收：真 SQLite + 真 Flyway V20 + 真端口 + 真文件系统 + 018 Bearer 身份。
 *
 * <p>四个用例都以固定样本集与注入门闩驱动，不依赖睡眠：门闩只决定「谁先提交」，到期判定用样本的发布时刻表达。
 */
@SpringBootTest(
    classes = SableOsRuntime.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ArtifactRetentionIT.FixtureConfiguration.class)
class ArtifactRetentionIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path WORKSPACE = tempDir("sableos-034-ws-");
  private static final String ADMIN_TOKEN = "tok-admin-034";
  private static final String USER_TOKEN = "tok-user-034";
  private static final Instant NOW = Instant.now();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.security.tokens[0].id", () -> "admin-034");
    registry.add("sableos.security.tokens[0].token", () -> ADMIN_TOKEN);
    registry.add("sableos.security.tokens[0].type", () -> "ADMIN");
    registry.add("sableos.security.tokens[1].id", () -> "user-034");
    registry.add("sableos.security.tokens[1].token", () -> USER_TOKEN);
    registry.add("file.allowed-paths[0]", WORKSPACE::toString);
    registry.add("sableos.artifacts.retention.tool-result-cache", () -> "7d");
    registry.add("sableos.artifacts.retention.task-snapshot", () -> "30d");
    registry.add("sableos.artifacts.retention.preflight-artifact", () -> "7d");
  }

  @Autowired private TestRestTemplate rest;
  @Autowired private ArtifactFileStore artifactFileStore;
  @Autowired private ArtifactStore artifactStore;
  @Autowired private DefaultTemporaryArtifactRegistry registry;
  @Autowired private ArtifactCleanupService cleanupService;
  @Autowired private ArtifactContentReader artifactContentReader;
  @Autowired private ToolResultRefRepository toolResultRefRepository;
  @Autowired private RunStore runStore;
  @Autowired private ToolResultRefStore toolResultRefStore;
  @Autowired private TestGate gate;

  private static final AtomicReference<String> FIRST = new AtomicReference<>();
  private static final java.util.concurrent.atomic.AtomicInteger RUNTIME_TAG =
      new java.util.concurrent.atomic.AtomicInteger();

  @BeforeEach
  void resetFixtures() {
    gate.reset();
    FIRST.set("case-" + System.nanoTime());
    resetDatabase();
  }

  /** 同一 Spring 上下文 + 同一 SQLite 文件跨用例复用：每个用例前清空四张治理表与派生子目录。 */
  private void resetDatabase() {
    try (var connection =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + WORKSPACE.resolve("sableos.db"), null, null);
        var statement = connection.createStatement()) {
      statement.executeUpdate("delete from artifact_cleanup_items");
      statement.executeUpdate("delete from artifact_cleanup_runs");
      statement.executeUpdate("delete from artifact_protected_references");
      statement.executeUpdate("delete from temporary_artifacts");
      statement.executeUpdate("delete from tool_result_refs");
    } catch (java.sql.SQLException e) {
      throw new UncheckedIOException(new IOException(e));
    }
    deleteTree(WORKSPACE.resolve("artifacts"));
    deleteTree(WORKSPACE.resolve("file-change-snapshots"));
  }

  private static void deleteTree(Path root) {
    if (!Files.isDirectory(root)) {
      return;
    }
    try (Stream<Path> paths = Files.walk(root)) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        if (!path.equals(root)) {
          Files.deleteIfExists(path);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @AfterEach
  void shutdownGate() {
    gate.releaseAll();
  }

  // ---------- TC-034-01 ----------

  @Test
  @DisplayName("TC-034-01 分类保留与只读预览：四类样本归类正确、越权拒绝、预览零删除")
  void previewsCategoriesWithoutSideEffects() {
    String runId = "run-active-" + FIRST.get();
    insertActiveRun(runId);

    List<TemporaryArtifact> samples = new ArrayList<>();
    for (ArtifactCategory category : ArtifactCategory.values()) {
      samples.add(
          seed(
              category,
              key(category, "expired"),
              "expired-" + category,
              expired(category),
              null,
              terminalRunId()));
      samples.add(
          seed(
              category,
              key(category, "fresh"),
              "fresh-" + category,
              NOW.minus(Duration.ofMinutes(5)),
              null,
              terminalRunId()));
      TemporaryArtifact protectedOne =
          seed(
              category,
              key(category, "protected"),
              "protected-" + category,
              expired(category),
              null,
              terminalRunId());
      registry.protect(
          protectedOne.artifactId(),
          new ArtifactReference(ReferenceKind.READ, "read-" + systemTag(), "admin-034"));
      samples.add(protectedOne);
      samples.add(
          seed(
              category,
              key(category, "extended"),
              "extended-" + category,
              expired(category),
              NOW.plus(Duration.ofDays(45)),
              terminalRunId()));
    }
    TemporaryArtifact active =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "active-run"),
            "active-run",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            runId);
    samples.add(active);

    long filesBefore = fileCount();
    long rowsBefore = tableCount("temporary_artifacts");

    Map<String, String> labels = new java.util.HashMap<>();
    for (TemporaryArtifact sample : samples) {
      String storageKey = artifactStore.find(sample.artifactId()).orElseThrow().storageKey();
      labels.put(sample.artifactId(), labelOf(storageKey));
    }

    for (ArtifactCategory category : ArtifactCategory.values()) {
      JsonNode page = preview(category, 50, null, ADMIN_TOKEN);
      List<JsonNode> items = items(page);
      // 每类四项样本；缓存类另有活跃来源运行一项。
      assertThat(items)
          .as(category.name())
          .hasSize(category == ArtifactCategory.TOOL_RESULT_CACHE ? 5 : 4);
      long expectedReclaimable = 0;
      for (JsonNode item : items) {
        String reason = item.path("reasonCodes").get(0).asText();
        switch (labels.get(item.path("artifactId").asText())) {
          case "expired" -> {
            assertThat(item.path("eligibility").asText()).isEqualTo("ELIGIBLE");
            assertThat(reason).isEqualTo("RETENTION_ELAPSED");
            expectedReclaimable += item.path("sizeBytes").asLong();
          }
          case "fresh" -> {
            assertThat(item.path("eligibility").asText()).isEqualTo("RETAINED");
            assertThat(reason).isEqualTo("RETENTION_NOT_ELAPSED");
          }
          case "protected" -> {
            assertThat(item.path("eligibility").asText()).isEqualTo("RETAINED");
            assertThat(reason).isEqualTo("PROTECTED_REFERENCE");
            assertThat(item.path("protectedReferenceCount").asInt()).isEqualTo(1);
          }
          case "extended" -> {
            assertThat(item.path("eligibility").asText()).isEqualTo("RETAINED");
            assertThat(reason).isEqualTo("RETENTION_EXTENDED");
          }
          case "active-run" -> {
            assertThat(item.path("eligibility").asText()).isEqualTo("RETAINED");
            assertThat(reason).isEqualTo("ACTIVE_SOURCE_RUN");
            assertThat(item.path("activeSourceRun").asBoolean()).isTrue();
          }
          default ->
              throw new AssertionError(
                  "未分类样本："
                      + item.path("artifactId").asText()
                      + " key="
                      + artifactStore
                          .find(item.path("artifactId").asText())
                          .map(TemporaryArtifact::storageKey)
                          .orElse("?"));
        }
      }
      assertThat(page.path("estimatedReclaimableBytes").asLong()).isEqualTo(expectedReclaimable);
    }

    // 分页：首页 limit=2 返回 nextCursor，续页不与首页重复且范围不变。
    JsonNode firstPage = preview(ArtifactCategory.TASK_SNAPSHOT, 2, null, ADMIN_TOKEN);
    assertThat(items(firstPage)).hasSize(2);
    String cursor = firstPage.path("nextCursor").asText();
    assertThat(cursor).isNotBlank();
    JsonNode secondPage = preview(ArtifactCategory.TASK_SNAPSHOT, 2, cursor, ADMIN_TOKEN);
    assertThat(items(secondPage))
        .extracting(item -> item.path("artifactId").asText())
        .doesNotContainAnyElementsOf(
            items(firstPage).stream().map(i -> i.path("artifactId").asText()).toList());

    assertThat(
            statusOf("GET", "/api/v1/artifacts/cleanup/preview?category=TASK_SNAPSHOT", USER_TOKEN))
        .isEqualTo(403);
    assertThat(statusOf("GET", "/api/v1/artifacts/cleanup/preview?category=TASK_SNAPSHOT", null))
        .isEqualTo(401);
    assertThat(statusOf("GET", "/api/v1/artifacts/cleanup/preview?category=UNKNOWN", ADMIN_TOKEN))
        .isEqualTo(400);

    // 预览只读：文件、登记行、批次行与删除次数全部不变。
    assertThat(fileCount()).isEqualTo(filesBefore);
    assertThat(tableCount("temporary_artifacts")).isEqualTo(rowsBefore);
    assertThat(tableCount("artifact_cleanup_runs")).isZero();
    assertThat(
            samples.stream()
                .map(id -> artifactStore.find(id.artifactId()).orElseThrow())
                .allMatch(artifact -> artifact.status() == ArtifactStatus.ACTIVE))
        .isTrue();
  }

  // ---------- TC-034-02 ----------

  @Test
  @DisplayName("TC-034-02 预览后竞态与范围：引用与延长保留、范围外不动、重复请求幂等")
  void rechecksProtectionAndScopeAtClaim() {
    TemporaryArtifact snapshot =
        seed(
            ArtifactCategory.TASK_SNAPSHOT,
            key(ArtifactCategory.TASK_SNAPSHOT, "rollback"),
            "snapshot-bytes",
            expired(ArtifactCategory.TASK_SNAPSHOT),
            null,
            terminalRunId());
    TemporaryArtifact sessionUsed =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "session"),
            "session-bytes",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    TemporaryArtifact extended =
        seed(
            ArtifactCategory.PREFLIGHT_ARTIFACT,
            key(ArtifactCategory.PREFLIGHT_ARTIFACT, "extended"),
            "extended-bytes",
            expired(ArtifactCategory.PREFLIGHT_ARTIFACT),
            null,
            terminalRunId());
    TemporaryArtifact deletable =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "deletable"),
            "deletable-bytes",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    Path outside =
        WORKSPACE.resolve("outside").resolve(key(ArtifactCategory.TOOL_RESULT_CACHE, "deletable"));
    writeFile(outside, "outside-untouched");

    // 预览时四项都是 ELIGIBLE。
    JsonNode preview = preview(null, 100, null, ADMIN_TOKEN);
    assertThat(items(preview))
        .allSatisfy(item -> assertThat(item.path("eligibility").asText()).isEqualTo("ELIGIBLE"));

    // 预览之后才成立的三类保护。
    assertThat(
            registry.protect(
                snapshot.artifactId(),
                new ArtifactReference(ReferenceKind.ROLLBACK, "rb-" + systemTag(), "admin-034")))
        .isEqualTo(ArtifactAvailability.AVAILABLE);
    assertThat(
            registry.protect(
                sessionUsed.artifactId(),
                new ArtifactReference(
                    ReferenceKind.SESSION_USE, "sess-" + systemTag(), "admin-034")))
        .isEqualTo(ArtifactAvailability.AVAILABLE);
    assertThat(
            registry.extendRetention(
                extended.artifactId(), NOW.plus(Duration.ofDays(60)), "OPS_EXTEND"))
        .isTrue();

    List<String> ids =
        List.of(
            snapshot.artifactId(),
            sessionUsed.artifactId(),
            extended.artifactId(),
            deletable.artifactId());
    String key = "concurrent-" + systemTag();
    List<ResponseEntity<String>> responses = submitConcurrently(ids, key);

    assertThat(responses)
        .extracting(response -> response.getStatusCode().value())
        .containsExactlyInAnyOrder(200, 202);
    String cleanupRunId = runIdOf(readJson(responses.get(0)));
    assertThat(responses)
        .extracting(response -> runIdOf(readJson(response)))
        .containsOnly(cleanupRunId);
    JsonNode run = awaitTerminal(cleanupRunId);
    Map<String, String> states = itemStates(run);
    assertThat(states.get(snapshot.artifactId())).isEqualTo("RETAINED");
    assertThat(states.get(sessionUsed.artifactId())).isEqualTo("RETAINED");
    assertThat(states.get(extended.artifactId())).isEqualTo("RETAINED");
    assertThat(states.get(deletable.artifactId())).isEqualTo("DELETED");
    assertThat(item(run, snapshot.artifactId()).path("reasonCode").asText())
        .isEqualTo("PROTECTED_REFERENCE");
    assertThat(item(run, extended.artifactId()).path("reasonCode").asText())
        .isEqualTo("RETENTION_EXTENDED");

    assertThat(exists(snapshot)).isTrue();
    assertThat(exists(sessionUsed)).isTrue();
    assertThat(exists(extended)).isTrue();
    assertThat(exists(deletable)).isFalse();
    assertThat(Files.isRegularFile(outside)).isTrue();
    assertThat(readText(outside)).isEqualTo("outside-untouched");

    // 同键同范围重放：同一批次，无额外副作用。
    ResponseEntity<String> replay = submit(ids, key, ADMIN_TOKEN);
    assertThat(replay.getStatusCode().value()).isEqualTo(200);
    assertThat(runIdOf(readJson(replay))).isEqualTo(cleanupRunId);

    // 不同键再次选中已删除的对象：保留并标 ALREADY_EXPIRED，释放量为零。
    long filesAfterFirst = fileCount();
    ResponseEntity<String> again =
        submit(List.of(deletable.artifactId()), "again-" + systemTag(), ADMIN_TOKEN);
    assertThat(again.getStatusCode().value()).isEqualTo(202);
    JsonNode second = awaitTerminal(runIdOf(readJson(again)));
    assertThat(item(second, deletable.artifactId()).path("state").asText()).isEqualTo("RETAINED");
    assertThat(item(second, deletable.artifactId()).path("reasonCode").asText())
        .isEqualTo("ALREADY_EXPIRED");
    assertThat(second.path("releasedBytes").asLong()).isZero();
    assertThat(fileCount()).isEqualTo(filesAfterFirst);
  }

  // ---------- TC-034-03 ----------

  @Test
  @DisplayName("TC-034-03 部分失败与可追溯过期：逐项区分、019 回退原始记录、快照过期可见")
  void journalsPartialFailureAndPreservesSourceRecords() {
    TemporaryArtifact failing =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "failing"),
            "failing-content",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    TemporaryArtifact succeeding =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "succeeding"),
            "succeeding-content",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    TemporaryArtifact protectedOne =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "kept"),
            "kept-content",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    registry.protect(
        protectedOne.artifactId(),
        new ArtifactReference(ReferenceKind.SESSION_USE, "keep-" + systemTag(), "admin-034"));
    TemporaryArtifact snapshot =
        seed(
            ArtifactCategory.TASK_SNAPSHOT,
            key(ArtifactCategory.TASK_SNAPSHOT, "expiring"),
            "snapshot-content",
            expired(ArtifactCategory.TASK_SNAPSHOT),
            null,
            terminalRunId());
    TemporaryArtifact preflight =
        seed(
            ArtifactCategory.PREFLIGHT_ARTIFACT,
            key(ArtifactCategory.PREFLIGHT_ARTIFACT, "report"),
            "attachment-content",
            expired(ArtifactCategory.PREFLIGHT_ARTIFACT),
            null,
            terminalRunId());

    // 019：外置缓存引用在清理前可读，清理后回退原始记录。
    JpaToolResultRefStore refStore =
        new JpaToolResultRefStore(
            toolResultRefRepository,
            (sessionId, messageIndex) -> Optional.of("raw-tool-record-body"),
            artifactContentReader);
    var ref =
        refStore.getOrCreate(
            new com.sableos.core.prompt.ToolResultRefStore.CreateToolResultRefCommand(
                "tref_034",
                "session-034",
                "run-cache-" + systemTag(),
                null,
                "call-1",
                0,
                "read_file",
                "failing-content",
                8,
                "snippet",
                NOW.plus(Duration.ofDays(1)),
                "ARTIFACT_CACHE",
                succeeding.artifactId()));
    assertThat(refStore.readContent("session-034", ref.refId(), 0, 100).orElseThrow().content())
        .isEqualTo("succeeding-content");

    gate.armDeleteFailure(key(ArtifactCategory.TOOL_RESULT_CACHE, "failing"), "SANDBOX_DENIED");
    try {
      List<String> ids =
          List.of(
              failing.artifactId(),
              succeeding.artifactId(),
              protectedOne.artifactId(),
              snapshot.artifactId(),
              preflight.artifactId());
      ResponseEntity<String> submitted = submit(ids, "partial-" + systemTag(), ADMIN_TOKEN);
      assertThat(submitted.getStatusCode().value()).isEqualTo(202);
      JsonNode run = awaitTerminal(runIdOf(readJson(submitted)));

      assertThat(item(run, failing.artifactId()).path("state").asText()).isEqualTo("FAILED");
      assertThat(item(run, succeeding.artifactId()).path("state").asText()).isEqualTo("DELETED");
      assertThat(item(run, protectedOne.artifactId()).path("state").asText()).isEqualTo("RETAINED");
      assertThat(item(run, snapshot.artifactId()).path("state").asText()).isEqualTo("DELETED");
      assertThat(item(run, preflight.artifactId()).path("state").asText()).isEqualTo("DELETED");
      assertThat(item(run, succeeding.artifactId()).path("releasedBytes").asLong())
          .isEqualTo(succeeding.sizeBytes());
      assertThat(run.path("executedBy").asText()).isEqualTo("admin-034");
      assertThat(run.path("status").asText()).isEqualTo("PARTIAL_FAILED");
      assertThat(run.path("releasedBytes").asLong())
          .isEqualTo(succeeding.sizeBytes() + snapshot.sizeBytes() + preflight.sizeBytes());

      // 失败项原文件完好且状态可恢复读。
      assertThat(exists(failing)).isTrue();
      assertThat(artifactStore.find(failing.artifactId()).orElseThrow().status())
          .isEqualTo(ArtifactStatus.FAILED);
      assertThat(artifactStore.find(failing.artifactId()).orElseThrow().availability())
          .isEqualTo(ArtifactAvailability.AVAILABLE);

      // 019 回退：清理后读取标 FALLBACK_RAW_RECORD，原始记录仍在。
      var fallback = refStore.readContent("session-034", ref.refId(), 0, 100).orElseThrow();
      assertThat(fallback.effectiveStatus())
          .isEqualTo(com.sableos.core.prompt.ToolResultRefStatus.FALLBACK_RAW_RECORD);
      assertThat(fallback.content()).isEqualTo("raw-tool-record-body");
      assertThat(toolResultRefRepository.findBySessionIdAndRefId("session-034", ref.refId()))
          .isPresent()
          .get()
          .extracting(com.sableos.storage.prompt.ToolResultRefEntity::getStatus)
          .isEqualTo("CACHE_EXPIRED");

      // 快照清理后回退入口按既有语义报 SNAPSHOT_EXPIRED（文件不再可读）。
      assertThat(exists(snapshot)).isFalse();

      // 重试失败项：新键、清掉注入故障后可正常删除。
      gate.clearDeleteFailure();
      ResponseEntity<String> retried =
          submit(List.of(failing.artifactId()), "retry-" + systemTag(), ADMIN_TOKEN);
      assertThat(retried.getStatusCode().value()).isEqualTo(202);
      JsonNode retryRun = awaitTerminal(runIdOf(readJson(retried)));
      assertThat(item(retryRun, failing.artifactId()).path("state").asText()).isEqualTo("DELETED");
      assertThat(exists(failing)).isFalse();
    } finally {
      gate.clearDeleteFailure();
    }
  }

  // ---------- TC-034-04 ----------

  @Test
  @DisplayName("TC-034-04 最后检查与删除之间的竞争：引用成立即保留、资格期间拒绝读取、中断可对账")
  void serializesLeaseAgainstClaimAndRecoversInterruptedDeletes() {
    // 1) 清理停在取得资格前：回退先提交引用，清理必须保留。
    TemporaryArtifact leaseWins =
        seed(
            ArtifactCategory.TASK_SNAPSHOT,
            key(ArtifactCategory.TASK_SNAPSHOT, "lease"),
            "lease-bytes",
            expired(ArtifactCategory.TASK_SNAPSHOT),
            null,
            terminalRunId());
    GatePoint beforeClaim = gate.armBeforeClaim(leaseWins.artifactId());
    ResponseEntity<String> first =
        submit(List.of(leaseWins.artifactId()), "lease-" + systemTag(), ADMIN_TOKEN);
    assertThat(first.getStatusCode().value()).isEqualTo(202);
    assertThat(beforeClaim.awaitEntered(10)).isTrue();

    assertThat(
            registry
                .acquire(
                    leaseWins.artifactId(),
                    new ArtifactReference(ReferenceKind.ROLLBACK, "rb-" + systemTag(), "admin-034"))
                .availability())
        .isEqualTo(ArtifactAvailability.AVAILABLE);
    beforeClaim.release();

    JsonNode firstRun = awaitTerminal(runIdOf(readJson(first)));
    assertThat(item(firstRun, leaseWins.artifactId()).path("state").asText()).isEqualTo("RETAINED");
    assertThat(item(firstRun, leaseWins.artifactId()).path("reasonCode").asText())
        .isEqualTo("PROTECTED_REFERENCE");
    assertThat(item(firstRun, leaseWins.artifactId()).path("releasedBytes").asLong()).isZero();
    assertThat(firstRun.path("releasedBytes").asLong()).isZero();
    assertThat(exists(leaseWins)).isTrue();

    // 2) 资格已提交、物理删除前：新读取与回退一律得到清理中，且不留悬空引用。
    TemporaryArtifact claimFirst =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "claim"),
            "claim-bytes",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    GatePoint beforeDelete = gate.armBeforePhysicalDelete(claimFirst.artifactId());
    gate.armDeleteFailure(key(ArtifactCategory.TOOL_RESULT_CACHE, "claim"), "SANDBOX_DENIED");
    ResponseEntity<String> second =
        submit(List.of(claimFirst.artifactId()), "claim-" + systemTag(), ADMIN_TOKEN);
    assertThat(second.getStatusCode().value()).isEqualTo(202);
    assertThat(beforeDelete.awaitEntered(10)).isTrue();

    assertThat(registry.availability(claimFirst.artifactId()))
        .isEqualTo(ArtifactAvailability.CLEANUP_IN_PROGRESS);
    assertThat(
            registry.protect(
                claimFirst.artifactId(),
                new ArtifactReference(ReferenceKind.READ, "late-" + systemTag(), "admin-034")))
        .isEqualTo(ArtifactAvailability.CLEANUP_IN_PROGRESS);
    assertThat(artifactStore.countReferences(claimFirst.artifactId())).isZero();
    beforeDelete.release();

    JsonNode secondRun = awaitTerminal(runIdOf(readJson(second)));
    assertThat(item(secondRun, claimFirst.artifactId()).path("state").asText()).isEqualTo("FAILED");
    TemporaryArtifact failed = artifactStore.find(claimFirst.artifactId()).orElseThrow();
    assertThat(failed.status()).isEqualTo(ArtifactStatus.FAILED);
    assertThat(failed.objectState()).isEqualTo(ArtifactObjectState.PRESENT);
    assertThat(exists(claimFirst)).isTrue();

    // 恢复读取后重试：新键新批次，正常删除。
    gate.clearDeleteFailure();
    ResponseEntity<String> retry =
        submit(List.of(claimFirst.artifactId()), "claim-retry-" + systemTag(), ADMIN_TOKEN);
    JsonNode retryRun = awaitTerminal(runIdOf(readJson(retry)));
    assertThat(item(retryRun, claimFirst.artifactId()).path("state").asText()).isEqualTo("DELETED");
    assertThat(exists(claimFirst)).isFalse();

    // 3) 旧实例遗留资格：启动对账只补记，不重复物理删除。
    TemporaryArtifact crashed =
        seed(
            ArtifactCategory.TOOL_RESULT_CACHE,
            key(ArtifactCategory.TOOL_RESULT_CACHE, "crashed"),
            "crashed-bytes",
            expired(ArtifactCategory.TOOL_RESULT_CACHE),
            null,
            terminalRunId());
    ArtifactStore.CleanupRunRecord crashedRun =
        artifactStore.createRun(
            "crash-" + systemTag(),
            "digest",
            "admin-034",
            List.of(crashed.artifactId()),
            null,
            "rt-old",
            NOW);
    artifactStore.markRunning(crashedRun.cleanupRunId(), "rt-old", NOW);
    assertThat(
            artifactStore
                .claim(
                    crashedRun.cleanupRunId(),
                    crashed.artifactId(),
                    "tok-crash",
                    NOW,
                    (artifact, references) ->
                        new com.sableos.core.artifact.ArtifactRetentionPolicy
                            .ArtifactEligibilityResult(
                            com.sableos.core.artifact.ArtifactEligibility.ELIGIBLE,
                            List.of("RETENTION_ELAPSED"),
                            NOW.minus(Duration.ofDays(1))))
                .claimed())
        .isTrue();
    // 崩溃点：文件已被删除，但终态事务未提交。
    deleteFile(artifactPath(crashed));
    ((DefaultArtifactCleanupServiceImpl) cleanupService).reconcileOnStartup();

    TemporaryArtifact reconciled = artifactStore.find(crashed.artifactId()).orElseThrow();
    assertThat(reconciled.status()).isEqualTo(ArtifactStatus.DELETED);
    assertThat(reconciled.objectState()).isEqualTo(ArtifactObjectState.ABSENT);
    JsonNode crashedView = runView(crashedRun.cleanupRunId());
    assertThat(item(crashedView, crashed.artifactId()).path("state").asText())
        .isEqualTo("ALREADY_ABSENT");
    assertThat(item(crashedView, crashed.artifactId()).path("releasedBytes").asLong()).isZero();
    assertThat(crashedView.path("status").asText()).isIn("FAILED", "PARTIAL_FAILED");

    // 结果不可确认：同路径被替换 → FAILED / UNKNOWN，拒绝新引用。
    TemporaryArtifact unknown =
        seed(
            ArtifactCategory.TASK_SNAPSHOT,
            key(ArtifactCategory.TASK_SNAPSHOT, "unknown"),
            "original-bytes",
            expired(ArtifactCategory.TASK_SNAPSHOT),
            null,
            terminalRunId());
    ArtifactStore.CleanupRunRecord unknownRun =
        artifactStore.createRun(
            "unknown-" + systemTag(),
            "digest",
            "admin-034",
            List.of(unknown.artifactId()),
            null,
            "rt-old",
            NOW);
    artifactStore.markRunning(unknownRun.cleanupRunId(), "rt-old", NOW);
    artifactStore.claim(
        unknownRun.cleanupRunId(),
        unknown.artifactId(),
        "tok-unknown",
        NOW,
        (artifact, references) ->
            new com.sableos.core.artifact.ArtifactRetentionPolicy.ArtifactEligibilityResult(
                com.sableos.core.artifact.ArtifactEligibility.ELIGIBLE,
                List.of("RETENTION_ELAPSED"),
                NOW.minus(Duration.ofDays(1))));
    writeFile(artifactPath(unknown), "replaced-with-other-content");
    ((DefaultArtifactCleanupServiceImpl) cleanupService).reconcileOnStartup();

    TemporaryArtifact unknownAfter = artifactStore.find(unknown.artifactId()).orElseThrow();
    assertThat(unknownAfter.status()).isEqualTo(ArtifactStatus.FAILED);
    assertThat(unknownAfter.objectState()).isEqualTo(ArtifactObjectState.UNKNOWN);
    assertThat(registry.availability(unknown.artifactId()))
        .isEqualTo(ArtifactAvailability.UNAVAILABLE);
    assertThat(
            registry.protect(
                unknown.artifactId(),
                new ArtifactReference(ReferenceKind.READ, "after-" + systemTag(), "admin-034")))
        .isEqualTo(ArtifactAvailability.UNAVAILABLE);
    assertThat(artifactStore.countReferences(unknown.artifactId())).isZero();
  }

  @Test
  @DisplayName("019 外置缓存：超阈值结果在事务提交后登记为 TOOL_RESULT_CACHE，且可按引用读回")
  void externalizesLargeToolResultAfterCommit() {
    String session = "session-034-cache-" + systemTag();
    String runId = "run-cache-" + systemTag() + "-" + RUNTIME_TAG.incrementAndGet();
    insertActiveRun(runId);
    String content = "sableos-034-external-cache-".repeat(300);
    String refId = "tref_034_" + systemTag().replace('-', '_');

    ToolResultRef ref =
        toolResultRefStore.getOrCreate(
            new ToolResultRefStore.CreateToolResultRefCommand(
                refId,
                session,
                runId,
                null,
                "call-cache-1",
                1,
                "weather",
                content,
                1800,
                "snippet",
                Instant.now().plus(Duration.ofDays(1))));

    // 超阈值必须外置：若登记被 SQLite 写锁挡住而悄悄退回内联，这里会立即失败。
    assertThat(ref.storageKind()).isEqualTo("ARTIFACT_CACHE");
    assertThat(ref.artifactId()).isNotBlank();
    TemporaryArtifact artifact = artifactStore.find(ref.artifactId()).orElseThrow();
    assertThat(artifact.category()).isEqualTo(ArtifactCategory.TOOL_RESULT_CACHE);
    assertThat(artifact.sourceObjectId()).isEqualTo(refId);
    assertThat(artifact.sourceRunId()).isEqualTo(runId);
    assertThat(artifactFileStore.locate(ArtifactCategory.TOOL_RESULT_CACHE, artifact.storageKey()))
        .isPresent();

    ToolResultRefContent read =
        toolResultRefStore.readContent(session, refId, 0, 10_000).orElseThrow();
    assertThat(read.effectiveStatus()).isEqualTo(ToolResultRefStatus.AVAILABLE);
    assertThat(read.content()).isEqualTo(content);
    assertThat(read.totalChars()).isEqualTo(content.length());
  }

  // ---------- 夹具 ----------

  /** 门闩与故障注入：只在测试装配里存在。 */
  @TestConfiguration
  static class FixtureConfiguration {

    @Bean
    TestGate testGate() {
      return new TestGate();
    }

    @Bean
    @Primary
    ArtifactFileStore testArtifactFileStore(
        @Qualifier("artifactFileStore") ArtifactFileStore delegate, TestGate gate) {
      return gate.decorate(delegate);
    }

    @Bean
    @Primary
    ArtifactCleanupGate testCleanupGate(TestGate gate) {
      return gate;
    }
  }

  /** 可控门闩 + 删除故障注入。 */
  static final class TestGate implements ArtifactCleanupGate {

    private final Map<String, GatePoint> beforeClaim =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, GatePoint> beforeDelete =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, String> deleteFailures =
        new java.util.concurrent.ConcurrentHashMap<>();
    private volatile ArtifactFileStore delegate;
    private final ArtifactFileStore decorator = new Delegate();

    ArtifactFileStore decorate(ArtifactFileStore real) {
      this.delegate = real;
      return decorator;
    }

    void reset() {
      releaseAll();
      beforeClaim.clear();
      beforeDelete.clear();
      deleteFailures.clear();
    }

    GatePoint armBeforeClaim(String artifactId) {
      return beforeClaim.computeIfAbsent(artifactId, id -> new GatePoint());
    }

    GatePoint armBeforePhysicalDelete(String artifactId) {
      return beforeDelete.computeIfAbsent(artifactId, id -> new GatePoint());
    }

    void armDeleteFailure(String storageKey, String reasonCode) {
      deleteFailures.put(storageKey, reasonCode);
    }

    void clearDeleteFailure() {
      deleteFailures.clear();
    }

    void releaseAll() {
      beforeClaim.values().forEach(GatePoint::release);
      beforeDelete.values().forEach(GatePoint::release);
    }

    @Override
    public void beforeClaim(String cleanupRunId, String artifactId) {
      GatePoint point = beforeClaim.get(artifactId);
      if (point != null) {
        point.await();
      }
    }

    @Override
    public void beforePhysicalDelete(String cleanupRunId, String artifactId) {
      GatePoint point = beforeDelete.get(artifactId);
      if (point != null) {
        point.await();
      }
    }

    private final class Delegate implements ArtifactFileStore {

      @Override
      public FileFingerprint inspect(ArtifactCategory category, String storageKey) {
        return delegate.inspect(category, storageKey);
      }

      @Override
      public java.util.Optional<FileFingerprint> locate(
          ArtifactCategory category, String storageKey) {
        return delegate.locate(category, storageKey);
      }

      @Override
      public java.io.InputStream open(
          ArtifactCategory category, String storageKey, long expectedSizeBytes) {
        return delegate.open(category, storageKey, expectedSizeBytes);
      }

      @Override
      public FileFingerprint publish(ArtifactCategory category, String storageKey, byte[] content) {
        return delegate.publish(category, storageKey, content);
      }

      @Override
      public DeleteOutcome delete(
          ArtifactCategory category,
          String storageKey,
          long expectedSizeBytes,
          String expectedSha256) {
        String failure = deleteFailures.get(storageKey);
        if (failure != null) {
          return new DeleteOutcome(DeleteResult.FAILED, failure);
        }
        return delegate.delete(category, storageKey, expectedSizeBytes, expectedSha256);
      }
    }
  }

  /** 一次停点：进入与放行各一个门闩。 */
  static final class GatePoint {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch proceed = new CountDownLatch(1);

    void await() {
      entered.countDown();
      try {
        if (!proceed.await(20, TimeUnit.SECONDS)) {
          throw new IllegalStateException("门闩等待超时");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("门闩被中断", e);
      }
    }

    boolean awaitEntered(long seconds) {
      try {
        return entered.await(seconds, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }

    void release() {
      proceed.countDown();
    }
  }

  // ---------- 辅助 ----------

  private TemporaryArtifact seed(
      ArtifactCategory category,
      String storageKey,
      String content,
      Instant publishedAt,
      Instant retainUntil,
      String runId) {
    ArtifactFileStore.FileFingerprint fingerprint =
        artifactFileStore.publish(category, storageKey, content.getBytes(StandardCharsets.UTF_8));
    String workspaceKey = ((JpaArtifactStore) artifactStore).workspaceKey();
    TemporaryArtifact draft =
        new TemporaryArtifact(
            com.sableos.core.artifact.ArtifactIds.newArtifactId(),
            workspaceKey,
            category,
            storageKey,
            runId,
            "object-" + systemTag(),
            "session-034",
            fingerprint.sizeBytes(),
            fingerprint.sha256(),
            fingerprint.storageFingerprint(),
            publishedAt,
            retainUntil,
            retainUntil == null ? null : "OPS_EXTEND",
            ArtifactStatus.ACTIVE,
            ArtifactObjectState.PRESENT,
            0L,
            null,
            null);
    return artifactStore.insert(draft, List.of());
  }

  /** 已收敛的来源运行：只有这种来源才可能满足清理的时间条件。 */
  private String terminalRunId() {
    String runId = "run-done-" + systemTag() + "-" + RUNTIME_TAG.incrementAndGet();
    runStore.insert(
        new RunRecord(
            runId,
            "session-034",
            null,
            "mock-agent",
            "web",
            RunMode.NORMAL,
            "admin-034",
            "trace-" + systemTag(),
            RunStatus.COMPLETED,
            "done",
            null,
            false,
            1L,
            NOW,
            NOW,
            NOW.plusSeconds(600),
            NOW,
            NOW));
    return runId;
  }

  private void insertActiveRun(String runId) {
    runStore.insert(
        new RunRecord(
            runId,
            "session-034",
            null,
            "mock-agent",
            "web",
            RunMode.NORMAL,
            "admin-034",
            "trace-" + systemTag(),
            RunStatus.RUNNING,
            null,
            null,
            false,
            0L,
            NOW,
            NOW,
            NOW.plusSeconds(600),
            null,
            NOW));
  }

  private static Instant expired(ArtifactCategory category) {
    long days = category == ArtifactCategory.TASK_SNAPSHOT ? 60 : 40;
    return NOW.minus(Duration.ofDays(days));
  }

  private static String key(ArtifactCategory category, String label) {
    return category.configKey() + "/" + systemTag() + "/" + label + ".bin";
  }

  /** 从受管相对键取样本标签（目录段是本次用例的隔离标签）。 */
  private static String labelOf(String storageKey) {
    String fileName = storageKey.substring(storageKey.lastIndexOf('/') + 1);
    return fileName.replace(".bin", "");
  }

  private static String systemTag() {
    return FIRST.get();
  }

  private JsonNode preview(ArtifactCategory category, int limit, String cursor, String token) {
    StringBuilder path =
        new StringBuilder("/api/v1/artifacts/cleanup/preview?limit=").append(limit);
    if (category != null) {
      path.append("&category=").append(category.name());
    }
    if (cursor != null) {
      path.append("&cursor=").append(cursor);
    }
    ResponseEntity<String> response =
        rest.exchange(
            path.toString(), HttpMethod.GET, new HttpEntity<>(bearer(token)), String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response).path("data");
  }

  private List<ResponseEntity<String>> submitConcurrently(List<String> ids, String key) {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<java.util.concurrent.Future<ResponseEntity<String>>> futures = new ArrayList<>();
      for (int index = 0; index < 2; index++) {
        futures.add(
            pool.submit(
                () -> {
                  start.await();
                  return submit(ids, key, ADMIN_TOKEN);
                }));
      }
      start.countDown();
      List<ResponseEntity<String>> responses = new ArrayList<>();
      for (var future : futures) {
        responses.add(future.get(30, TimeUnit.SECONDS));
      }
      return responses;
    } catch (Exception e) {
      throw new IllegalStateException("并发提交失败", e);
    } finally {
      pool.shutdownNow();
    }
  }

  private ResponseEntity<String> submit(List<String> ids, String key, String token) {
    HttpHeaders headers = bearer(token);
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.set("Idempotency-Key", key);
    return rest.exchange(
        "/api/v1/artifacts/cleanup-runs",
        HttpMethod.POST,
        new HttpEntity<>(Map.of("artifactIds", ids), headers),
        String.class);
  }

  private JsonNode awaitTerminal(String cleanupRunId) {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
    while (Instant.now().isBefore(deadline)) {
      JsonNode view = runView(cleanupRunId);
      String status = view.path("status").asText();
      if (CleanupRunStatus.valueOf(status).isTerminal()) {
        return view;
      }
      try {
        Thread.sleep(25L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("等待清理收敛被中断", e);
      }
    }
    throw new AssertionError("清理批次未在超时内收敛：" + cleanupRunId);
  }

  private JsonNode runView(String cleanupRunId) {
    ResponseEntity<String> response =
        rest.exchange(
            "/api/v1/artifacts/cleanup-runs/" + cleanupRunId,
            HttpMethod.GET,
            new HttpEntity<>(bearer(ADMIN_TOKEN)),
            String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return readJson(response).path("data");
  }

  private int statusOf(String method, String path, String token) {
    ResponseEntity<String> response =
        rest.exchange(
            path,
            HttpMethod.valueOf(method),
            new HttpEntity<>(token == null ? new HttpHeaders() : bearer(token)),
            String.class);
    return response.getStatusCode().value();
  }

  private static List<JsonNode> items(JsonNode data) {
    List<JsonNode> items = new ArrayList<>();
    data.path("items").forEach(items::add);
    return items;
  }

  private static Map<String, String> itemStates(JsonNode run) {
    Map<String, String> states = new java.util.LinkedHashMap<>();
    run.path("items")
        .forEach(item -> states.put(item.path("artifactId").asText(), item.path("state").asText()));
    return states;
  }

  private static JsonNode item(JsonNode run, String artifactId) {
    for (JsonNode node : run.path("items")) {
      if (artifactId.equals(node.path("artifactId").asText())) {
        return node;
      }
    }
    throw new AssertionError("批次中没有该产物：" + artifactId);
  }

  private static String runIdOf(JsonNode envelope) {
    return envelope.path("data").path("cleanupRunId").asText();
  }

  private long tableCount(String table) {
    try (var connection =
            java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + WORKSPACE.resolve("sableos.db"), null, null);
        var statement = connection.createStatement();
        var result = statement.executeQuery("select count(*) from " + table)) {
      result.next();
      return result.getLong(1);
    } catch (java.sql.SQLException e) {
      throw new UncheckedIOException(new IOException(e));
    }
  }

  private long fileCount() {
    try (Stream<Path> files = Files.walk(WORKSPACE)) {
      return files.filter(Files::isRegularFile).count();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private boolean exists(TemporaryArtifact artifact) {
    return Files.isRegularFile(artifactPath(artifact));
  }

  private Path artifactPath(TemporaryArtifact artifact) {
    Path root =
        artifact.category() == ArtifactCategory.TASK_SNAPSHOT
            ? WORKSPACE.resolve(ArtifactCategory.TASK_SNAPSHOT.managedRelativeRoot())
            : WORKSPACE.resolve(artifact.category().managedRelativeRoot());
    return root.resolve(artifact.storageKey());
  }

  private static String readText(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void deleteFile(Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void writeFile(Path path, String content) {
    try {
      Files.createDirectories(path.getParent());
      Files.writeString(path, content, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static HttpHeaders bearer(String token) {
    HttpHeaders headers = new HttpHeaders();
    if (token != null) {
      headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    return headers;
  }

  private static JsonNode readJson(ResponseEntity<String> response) {
    try {
      return MAPPER.readTree(response.getBody());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix).toRealPath();
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
