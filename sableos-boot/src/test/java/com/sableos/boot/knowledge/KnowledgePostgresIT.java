package com.sableos.boot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeHit;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.knowledge.EmbeddingProviderRegistry;
import com.sableos.knowledge.LocalKnowledgeBackend;
import com.sableos.knowledge.MockEmbeddingProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 063 T023：真实 PostgreSQL 16 的 V22→V23 迁移与检索契约对账。
 *
 * <p>只在提供 {@code SABLEOS_TEST_POSTGRES_URL}（以及可选 USER / PASSWORD）时执行；未配置时整类跳过。本 IT 使用独立库 {@code
 * sableos_kb_it}，避免与 {@code ArtifactRetentionPostgresIT} 共享 CI 库时，008 白名单播种标记互相污染。Flyway 会从 V1
 * 依次应用并在 V23 建齐知识库五表与部分唯一索引。
 */
@EnabledIfEnvironmentVariable(named = "SABLEOS_TEST_POSTGRES_URL", matches = ".+")
@SpringBootTest(classes = {SableOsRuntime.class, KnowledgePostgresIT.EmbeddingOverride.class})
class KnowledgePostgresIT {

  private static final String ISOLATED_DATABASE = "sableos_kb_it";
  private static final Path WORKSPACE = tempDir("sableos-063-pg-");
  private static final Path IMPORT_ROOT = WORKSPACE.resolve("knowledge").resolve("imports");
  private static final String JDBC_URL = isolateDatabase();

  static {
    try {
      Files.createDirectories(IMPORT_ROOT);
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> JDBC_URL);
    registry.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_USER", ""));
    registry.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_PASSWORD", ""));
    registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    registry.add("spring.datasource.hikari.data-source-properties", () -> Map.of());
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("sableos.providers[0].name", () -> "mock");
    registry.add("sableos.providers[0].type", () -> "mock");
    registry.add("sableos.security.mode", () -> "enforced");
    registry.add("sableos.knowledge.validate-bindings-on-startup", () -> "false");
    registry.add("sableos.knowledge.build-wait-timeout", () -> "30s");
    registry.add("sableos.embedding.enabled", () -> "true");
    registry.add("sableos.embedding.default-provider", () -> "pg-embed");
    registry.add("sableos.embedding.providers[pg-embed].type", () -> "mock");
    registry.add("sableos.embedding.providers[pg-embed].model", () -> "pg-embedding");
    registry.add("sableos.embedding.providers[pg-embed].dimension", () -> "8");
  }

  @TestConfiguration
  static class EmbeddingOverride {
    @Bean
    @Primary
    EmbeddingProviderRegistry pgEmbeddingProviderRegistry() {
      return new EmbeddingProviderRegistry(
          true,
          "pg-embed",
          Map.of("pg-embed", new MockEmbeddingProvider("pg-embed", "pg-embedding", 8)));
    }
  }

  @Autowired private LocalKnowledgeBackend backend;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("TC-063-06（PostgreSQL 16）：V23 已应用，检索契约与 SQLite 一致")
  void migrationAndRetrievalContractParity() {
    Integer applied =
        jdbcTemplate.queryForObject(
            "select count(*) from flyway_schema_history where version = '23' and success = true",
            Integer.class);
    assertThat(applied).as("Flyway 必须成功应用 V23").isEqualTo(1);

    Integer tables =
        jdbcTemplate.queryForObject(
            "select count(*) from information_schema.tables "
                + "where table_schema = current_schema() and table_name like 'knowledge_%'",
            Integer.class);
    assertThat(tables).as("V23 应建齐五张知识库表").isEqualTo(5);

    String suffix = String.valueOf(System.nanoTime());
    String kbId = "kb_pg_" + suffix;
    backend.create(
        new KnowledgeCreateRequest(kbId, "pg-kb-" + suffix, null, "pg-embed", null, null, 160, 20));
    Path document = writeImport("pg-guide-" + suffix + ".md", pgDocument());
    KnowledgeIngestResult ingested = backend.ingest(kbId, document);
    KnowledgeGeneration active = backend.awaitGeneration(ingested.generationId());
    assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);

    List<KnowledgeDocument> documents = backend.documents(kbId);
    assertThat(documents).hasSize(1);
    assertThat(documents.getFirst().status()).isEqualTo(KnowledgeDocumentStatus.INDEXED);
    assertThat(documents.getFirst().sha256()).isEqualTo(ingested.sha256());

    List<KnowledgeGeneration> generations = backend.generations(kbId);
    assertThat(
            generations.stream()
                .filter(item -> item.status() == KnowledgeGenerationStatus.ACTIVE)
                .count())
        .as("部分唯一索引之外，应用层也必须保证单 ACTIVE")
        .isEqualTo(1L);
    assertThat(generations.getFirst().id()).isEqualTo(active.id());

    KnowledgeSearchResult result =
        backend.search(new KnowledgeSearchRequest(kbId, "laptop battery runtime", 5));
    assertThat(result.kbId()).isEqualTo(kbId);
    assertThat(result.generationId()).isEqualTo(active.id());
    assertThat(result.degraded()).isFalse();
    assertThat(result.hits()).isNotEmpty();
    KnowledgeHit hit = result.hits().getFirst();
    assertThat(hit.citation()).startsWith("[" + kbId + ":").contains("#");
    assertThat(hit.chunk().kbId()).isEqualTo(kbId);
    assertThat(hit.chunk().generationId()).isEqualTo(active.id());
    assertThat(hit.chunk().startLine()).isGreaterThanOrEqualTo(1);
    assertThat(hit.chunk().endLine()).isGreaterThanOrEqualTo(hit.chunk().startLine());
    assertThat(hit.chunk().chunkIndex()).isGreaterThanOrEqualTo(0);
    assertThat(hit.chunk().content()).isNotBlank();
    assertThat(hit.score()).isPositive();
    assertThat(hit.keywordRank() != null || hit.vectorRank() != null).isTrue();

    KnowledgeGeneration activeFromStore = backend.activeGeneration(kbId).orElseThrow();
    assertThat(activeFromStore.id()).isEqualTo(active.id());
  }

  private static String pgDocument() {
    return """
        # Portable workstation guide

        The laptop battery runtime is eight hours under normal office load.
        Use the bundled charger and enable the power saving profile for travel.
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

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path.toRealPath();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  /**
   * CI 只有一个 PostgreSQL service。008 的播种判据是库内标记表，先启动的 IT 会把空白名单写进共享库，后启动的 {@code
   * ArtifactRetentionPostgresIT} 就会忽略自己的 {@code file.allowed-paths}。
   */
  private static String isolateDatabase() {
    String baseUrl = System.getenv("SABLEOS_TEST_POSTGRES_URL");
    if (baseUrl == null || baseUrl.isBlank()) {
      return "";
    }
    ensureDatabaseExists(baseUrl, ISOLATED_DATABASE);
    return replaceDatabaseName(baseUrl, ISOLATED_DATABASE);
  }

  private static String replaceDatabaseName(String jdbcUrl, String database) {
    int scheme = jdbcUrl.indexOf("://");
    int slash = scheme < 0 ? -1 : jdbcUrl.indexOf('/', scheme + 3);
    if (slash < 0) {
      throw new IllegalArgumentException("PostgreSQL JDBC URL 缺少数据库名");
    }
    int query = jdbcUrl.indexOf('?', slash);
    String suffix = query < 0 ? "" : jdbcUrl.substring(query);
    return jdbcUrl.substring(0, slash + 1) + database + suffix;
  }

  private static void ensureDatabaseExists(String adminUrl, String database) {
    String user = System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_USER", "");
    String password = System.getenv().getOrDefault("SABLEOS_TEST_POSTGRES_PASSWORD", "");
    try (Connection connection = DriverManager.getConnection(adminUrl, user, password);
        Statement statement = connection.createStatement()) {
      try (ResultSet existing =
          statement.executeQuery("select 1 from pg_database where datname = '" + database + "'")) {
        if (existing.next()) {
          return;
        }
      }
      statement.execute("create database " + database);
    } catch (SQLException error) {
      throw new IllegalStateException("无法为 KnowledgePostgresIT 创建隔离库 " + database, error);
    }
  }
}
