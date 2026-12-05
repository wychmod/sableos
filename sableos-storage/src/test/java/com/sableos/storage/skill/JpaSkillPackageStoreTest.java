package com.sableos.storage.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.skill.SkillPackage;
import com.sableos.core.skill.SkillPackageStatus;
import com.sableos.core.skill.SkillSourceType;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 028：V16 迁移、版本登记、单 ACTIVE 唯一索引与状态迁移的 JPA 契约验收。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaSkillPackageStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-05T04:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-skill-package-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaSkillPackageStore store;
  @Autowired private SkillPackageRepository repository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("V16 迁移已应用：skill_packages 与 mcp_server_configs 建表且列齐")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("16");

    List<String> packageColumns = columnNames("skill_packages");
    assertThat(packageColumns)
        .contains(
            "id",
            "name",
            "version",
            "source_type",
            "source_ref",
            "sha256",
            "description",
            "total_bytes",
            "file_count",
            "status",
            "validation_summary",
            "imported_by",
            "imported_at",
            "activated_at",
            "updated_at");

    List<String> mcpColumns = columnNames("mcp_server_configs");
    assertThat(mcpColumns)
        .contains(
            "name",
            "transport",
            "enabled",
            "command",
            "env_json",
            "url",
            "credential_ref",
            "auth_header_name",
            "auth_scheme",
            "connect_timeout_ms",
            "read_timeout_ms",
            "created_by",
            "created_at",
            "updated_at");
  }

  @Test
  @DisplayName("save 新建后可按名取 ACTIVE，且版本可查、存在性判断为真")
  void save_thenFindActive() {
    SkillPackage saved = store.save(pkg("demo", "1.0.0", SkillPackageStatus.ACTIVE, NOW));

    assertThat(saved.id()).isPositive();
    SkillPackage active = store.findActiveByName("demo").orElseThrow();
    assertThat(active.version()).isEqualTo("1.0.0");
    assertThat(active.sha256()).isEqualTo("sha-demo-1.0.0");
    assertThat(active.sourceType()).isEqualTo(SkillSourceType.ZIP_ARCHIVE);
    assertThat(store.findByNameAndVersion("demo", "1.0.0")).isPresent();
    assertThat(store.existsByNameAndVersion("demo", "1.0.0")).isTrue();
    assertThat(store.existsByNameAndVersion("demo", "2.0.0")).isFalse();
  }

  @Test
  @DisplayName("markSuperseded 后旧版转 SUPERSEDED，新版本可置 ACTIVE")
  void markSuperseded_thenNewVersionActivates() {
    store.save(pkg("demo", "1.0.0", SkillPackageStatus.ACTIVE, NOW));

    store.markSuperseded("demo", "1.0.0", NOW.plusSeconds(1));

    assertThat(store.findActiveByName("demo")).isEmpty();
    assertThat(store.findByNameAndVersion("demo", "1.0.0").orElseThrow().status())
        .isEqualTo(SkillPackageStatus.SUPERSEDED);

    store.save(pkg("demo", "2.0.0", SkillPackageStatus.ACTIVE, NOW.plusSeconds(2)));
    assertThat(store.findActiveByName("demo").orElseThrow().version()).isEqualTo("2.0.0");
    assertThat(store.listActive()).extracting(SkillPackage::version).containsExactly("2.0.0");
  }

  @Test
  @DisplayName("replaceActive 单事务切换：旧版 SUPERSEDED、新版 ACTIVE，且不撞唯一索引")
  void replaceActive_switchesInOneTransaction() {
    store.save(pkg("demo", "1.0.0", SkillPackageStatus.ACTIVE, NOW));

    SkillPackage activated =
        store.replaceActive(
            "demo",
            "1.0.0",
            pkg("demo", "2.0.0", SkillPackageStatus.ACTIVE, NOW.plusSeconds(1)),
            NOW.plusSeconds(1));

    assertThat(activated.version()).isEqualTo("2.0.0");
    assertThat(store.findActiveByName("demo").orElseThrow().version()).isEqualTo("2.0.0");
    assertThat(store.findByNameAndVersion("demo", "1.0.0").orElseThrow().status())
        .isEqualTo(SkillPackageStatus.SUPERSEDED);
    assertThat(store.listActive()).extracting(SkillPackage::version).containsExactly("2.0.0");
    assertThat(store.listHistoryByName("demo")).hasSize(2);
  }

  @Test
  @DisplayName("markRemoved 把当前 ACTIVE 置为 REMOVED")
  void markRemoved_fromActive() {
    store.save(pkg("demo", "1.0.0", SkillPackageStatus.ACTIVE, NOW));

    store.markRemoved("demo", NOW.plusSeconds(1));

    assertThat(store.findActiveByName("demo")).isEmpty();
    assertThat(store.findByNameAndVersion("demo", "1.0.0").orElseThrow().status())
        .isEqualTo(SkillPackageStatus.REMOVED);
  }

  @Test
  @DisplayName("listHistoryByName 按导入时间倒序")
  void listHistoryByName_ordersByImportedAtDesc() {
    store.save(pkg("demo", "1.0.0", SkillPackageStatus.SUPERSEDED, NOW));
    store.save(pkg("demo", "2.0.0", SkillPackageStatus.ACTIVE, NOW.plusSeconds(60)));
    store.save(pkg("other", "9.0.0", SkillPackageStatus.ACTIVE, NOW.plusSeconds(120)));

    assertThat(store.listHistoryByName("demo"))
        .extracting(SkillPackage::version)
        .containsExactly("2.0.0", "1.0.0");
  }

  @Test
  @DisplayName("同一 name 两个 ACTIVE 触发部分唯一索引异常")
  void duplicateActive_rejectedByUniqueIndex() {
    store.save(pkg("demo", "1.0.0", SkillPackageStatus.ACTIVE, NOW));

    assertThatThrownBy(() -> store.save(pkg("demo", "2.0.0", SkillPackageStatus.ACTIVE, NOW)))
        .isInstanceOf(DataAccessException.class);
  }

  private List<String> columnNames(String table) {
    return jdbcTemplate.queryForList("pragma table_info(" + table + ")").stream()
        .map(row -> String.valueOf(row.get("name")))
        .toList();
  }

  private static SkillPackage pkg(
      String name, String version, SkillPackageStatus status, Instant importedAt) {
    return new SkillPackage(
        0L,
        name,
        version,
        SkillSourceType.ZIP_ARCHIVE,
        "upload/" + name + "-" + version + ".zip",
        "sha-" + name + "-" + version,
        "示例 Skill",
        1024L,
        3,
        status,
        "valid=true scripts=0 files=3",
        "admin-1",
        importedAt,
        importedAt,
        importedAt);
  }
}
