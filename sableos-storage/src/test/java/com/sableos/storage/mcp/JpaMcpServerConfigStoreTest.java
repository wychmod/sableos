package com.sableos.storage.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpTransportType;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 028：mcp_server_configs 的 JPA 契约验收——CRUD、env 往返与「读出一律 DATABASE」。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaMcpServerConfigStoreTest {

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
      Path path = Files.createTempFile("sableos-mcp-config-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaMcpServerConfigStore store;
  @Autowired private McpServerConfigRepository repository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    repository.deleteAll();
  }

  @Test
  @DisplayName("V16 迁移已应用：mcp_server_configs 列齐")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("16");

    List<String> columns =
        jdbcTemplate.queryForList("pragma table_info(mcp_server_configs)").stream()
            .map(row -> String.valueOf(row.get("name")))
            .toList();
    assertThat(columns)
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
  @DisplayName("save 后可按名查到，且 listAll 可见；读出的 source 恒为 DATABASE")
  void save_thenFindAndList() {
    store.save(httpServer("remote", Map.of("REGION", "cn")));

    McpServerDefinition found = store.findByName("remote").orElseThrow();
    assertThat(found.name()).isEqualTo("remote");
    assertThat(found.transport()).isEqualTo(McpTransportType.STREAMABLE_HTTP);
    assertThat(found.url()).isEqualTo("https://mcp.example.com/mcp");
    assertThat(found.credentialRef()).isEqualTo("env:MCP_TOKEN");
    assertThat(found.source()).isEqualTo(McpServerSource.DATABASE);

    assertThat(store.listAll()).extracting(McpServerDefinition::name).containsExactly("remote");
  }

  @Test
  @DisplayName("env Map 往返一致")
  void envRoundTrips() {
    store.save(httpServer("remote", Map.of("REGION", "cn", "DEBUG", "true")));

    McpServerDefinition found = store.findByName("remote").orElseThrow();
    assertThat(found.env())
        .containsExactlyInAnyOrderEntriesOf(Map.of("REGION", "cn", "DEBUG", "true"));
  }

  @Test
  @DisplayName("listAll 按名称升序")
  void listAll_ordersByName() {
    store.save(httpServer("zeta", Map.of()));
    store.save(httpServer("alpha", Map.of()));

    assertThat(store.listAll())
        .extracting(McpServerDefinition::name)
        .containsExactly("alpha", "zeta");
  }

  @Test
  @DisplayName("deleteByName 删除后不可查，重复删除返回 false")
  void deleteByName() {
    store.save(httpServer("remote", Map.of()));

    assertThat(store.deleteByName("remote")).isTrue();
    assertThat(store.findByName("remote")).isEmpty();
    assertThat(store.deleteByName("remote")).isFalse();
  }

  private static McpServerDefinition httpServer(String name, Map<String, String> env) {
    return new McpServerDefinition(
        name,
        McpTransportType.STREAMABLE_HTTP,
        true,
        null,
        env,
        "https://mcp.example.com/mcp",
        "env:MCP_TOKEN",
        "Authorization",
        "Bearer",
        McpServerDefinition.DEFAULT_CONNECT_TIMEOUT_MS,
        McpServerDefinition.DEFAULT_READ_TIMEOUT_MS,
        McpServerSource.YAML_FILE,
        "admin-1",
        NOW,
        NOW);
  }
}
