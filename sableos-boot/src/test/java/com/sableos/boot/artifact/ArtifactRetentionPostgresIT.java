package com.sableos.boot.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.artifact.ArtifactAvailability;
import com.sableos.core.artifact.ArtifactCategory;
import com.sableos.core.artifact.ArtifactReference;
import com.sableos.core.artifact.ArtifactStatus;
import com.sableos.core.artifact.ArtifactStore;
import com.sableos.core.artifact.DefaultTemporaryArtifactRegistry;
import com.sableos.core.artifact.ReferenceKind;
import com.sableos.core.artifact.TemporaryArtifact;
import com.sableos.storage.artifact.JpaArtifactStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 034 的 PostgreSQL 档：同一套登记、引用互斥与结算断言，在部署数据库上再跑一次（契约 §2 第 2 步的跨库证据）。
 *
 * <p>只在提供 {@code SABLEOS_TEST_POSTGRES_URL}（以及可选的 USER / PASSWORD）时执行；未配置时整类跳过，不污染默认门禁。
 * 目标库应为本次验收专用的空库：迁移会建齐 V1–V20。
 */
@EnabledIfEnvironmentVariable(named = "SABLEOS_TEST_POSTGRES_URL", matches = ".+")
@SpringBootTest(classes = SableOsRuntime.class)
class ArtifactRetentionPostgresIT {

  private static final Path WORKSPACE = tempDir("sableos-034-pg-");
  private static final Instant NOW = Instant.now();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> System.getenv("SABLEOS_TEST_POSTGRES_URL"));
    registry.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_USER", ""));
    registry.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_PASSWORD", ""));
    registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    registry.add("spring.datasource.hikari.data-source-properties", () -> java.util.Map.of());
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("file.allowed-paths[0]", WORKSPACE::toString);
  }

  @Autowired private ArtifactStore artifactStore;
  @Autowired private DefaultTemporaryArtifactRegistry registry;
  @Autowired private com.sableos.core.artifact.ArtifactFileStore artifactFileStore;
  @Autowired private com.sableos.core.run.RunStore runStore;

  @Test
  @DisplayName("TC-034-02 / 03（PostgreSQL）：迁移、引用互斥、结算与幂等在同一事务语义下成立")
  void runsTheSameProtocolOnPostgres() {
    String runId = "run-pg-" + System.nanoTime();
    runStore.insert(
        new com.sableos.core.run.RunRecord(
            runId,
            "session-pg",
            null,
            "mock-agent",
            "web",
            com.sableos.core.run.RunMode.NORMAL,
            "admin-034",
            "trace-pg",
            com.sableos.core.run.RunStatus.COMPLETED,
            "done",
            null,
            false,
            1L,
            NOW,
            NOW,
            NOW.plusSeconds(600),
            NOW,
            NOW));

    String key = "tool-result-cache/pg-" + System.nanoTime() + "/expired.bin";
    var fingerprint =
        artifactFileStore.publish(
            ArtifactCategory.TOOL_RESULT_CACHE, key, "pg-bytes".getBytes(StandardCharsets.UTF_8));
    String workspaceKey = ((JpaArtifactStore) artifactStore).workspaceKey();
    TemporaryArtifact artifact =
        artifactStore.insert(
            new TemporaryArtifact(
                com.sableos.core.artifact.ArtifactIds.newArtifactId(),
                workspaceKey,
                ArtifactCategory.TOOL_RESULT_CACHE,
                key,
                runId,
                "object-pg",
                "session-pg",
                fingerprint.sizeBytes(),
                fingerprint.sha256(),
                fingerprint.storageFingerprint(),
                NOW.minus(java.time.Duration.ofDays(40)),
                null,
                null,
                ArtifactStatus.ACTIVE,
                com.sableos.core.artifact.ArtifactObjectState.PRESENT,
                0L,
                null,
                null),
            List.of());

    assertThat(
            registry.protect(
                artifact.artifactId(),
                new ArtifactReference(ReferenceKind.READ, "read-pg", "admin-034")))
        .isEqualTo(ArtifactAvailability.AVAILABLE);
    assertThat(artifactStore.find(artifact.artifactId()).orElseThrow().version()).isEqualTo(1L);

    ArtifactStore.CleanupRunRecord run =
        artifactStore.createRun(
            "pg-" + System.nanoTime(),
            "digest",
            "admin-034",
            List.of(artifact.artifactId()),
            "trace-pg",
            "rt-pg",
            NOW);
    ArtifactStore.ClaimOutcome retained =
        artifactStore.claim(
            run.cleanupRunId(),
            artifact.artifactId(),
            "token-pg",
            NOW,
            (current, references) ->
                new com.sableos.core.artifact.ArtifactRetentionPolicy.ArtifactEligibilityResult(
                    com.sableos.core.artifact.ArtifactEligibility.ELIGIBLE,
                    List.of("RETENTION_ELAPSED"),
                    NOW.minus(java.time.Duration.ofDays(1))));
    assertThat(retained.claimed()).isFalse();
    assertThat(retained.reasonCode()).isEqualTo("PROTECTED_REFERENCE");

    registry.releaseProtection(
        artifact.artifactId(), new ArtifactReference(ReferenceKind.READ, "read-pg", "admin-034"));
    ArtifactStore.CleanupRunRecord second =
        artifactStore.createRun(
            "pg2-" + System.nanoTime(),
            "digest",
            "admin-034",
            List.of(artifact.artifactId()),
            "trace-pg",
            "rt-pg",
            NOW);
    assertThat(
            artifactStore
                .claim(
                    second.cleanupRunId(),
                    artifact.artifactId(),
                    "token-pg-2",
                    NOW,
                    (current, references) ->
                        new com.sableos.core.artifact.ArtifactRetentionPolicy
                            .ArtifactEligibilityResult(
                            com.sableos.core.artifact.ArtifactEligibility.ELIGIBLE,
                            List.of("RETENTION_ELAPSED"),
                            NOW.minus(java.time.Duration.ofDays(1))))
                .claimed())
        .isTrue();
    artifactStore.settle(
        new ArtifactStore.SettleCommand(
            second.cleanupRunId(),
            artifact.artifactId(),
            "token-pg-2",
            ArtifactStore.SettleOutcome.DELETED,
            fingerprint.sizeBytes(),
            null,
            NOW));
    artifactStore.finishRun(second.cleanupRunId(), NOW);

    assertThat(artifactStore.find(artifact.artifactId()).orElseThrow().status())
        .isEqualTo(ArtifactStatus.DELETED);
    assertThat(artifactStore.findRun(second.cleanupRunId()).orElseThrow().status())
        .isEqualTo(com.sableos.core.artifact.CleanupRunStatus.COMPLETED);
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
