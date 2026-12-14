package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStatus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 054：V21 双轨迁移在真 SQLite + 真 Flyway 上的验收。
 *
 * <p>三个关键点：① 从「V12 建表、V21 重建」的完整链路升级（不是空库直接跑 V21）；② {@code child_session_id} 的唯一性被去掉、{@code
 * child_run_id} 与 {@code (parent_run_id, idempotency_key)} 的唯一性仍在；③ {@code source_work_order_id}
 * 可空、可读回、有索引。PostgreSQL 侧本机无服务时按既有 {@code assumeTrue} 语义跳过（见 {@code
 * ArtifactRetentionPostgresIT}），本测试只做静态核对。
 */
class WorkOrderContinuationMigrationTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String SESSION = "web:u1:agent";

  @TempDir static Path tempDir;

  private static final java.util.concurrent.atomic.AtomicInteger DB_SEQ =
      new java.util.concurrent.atomic.AtomicInteger();

  private ConfigurableApplicationContext context;
  private JdbcTemplate jdbc;
  private JpaWorkOrderStore store;

  @BeforeEach
  void setUp() {
    // 每个用例一个独立库：本类断言的是「某个 parent_run / parent_session 下」的集合，跨用例共享会串数据。
    context = boot(tempDir.resolve("v21-" + DB_SEQ.incrementAndGet() + ".db"));
    jdbc = context.getBean(JdbcTemplate.class);
    store = new JpaWorkOrderStore(context.getBean(WorkOrderRepository.class));
  }

  @AfterEach
  void tearDown() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  private static ConfigurableApplicationContext boot(Path db) {
    return new SpringApplicationBuilder(StorageTestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.datasource.url=jdbc:sqlite:" + db,
            "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
            "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
            "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
            "spring.flyway.locations=classpath:db/migration/{vendor}",
            "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
        .run();
  }

  @Test
  @DisplayName("V21 在 V20 之上跑通：历史表已应用 21，work_orders 含 source_work_order_id")
  void migratesToV21() {
    List<String> versions =
        jdbc.queryForList(
            "select version from flyway_schema_history where success = 1 order by installed_rank",
            String.class);
    // 不断言「最后一条是 21」：更高版本（如 057 的 V22、后续 feature 的迁移）合法地排在它后面。
    // 这条用例要证明的是「V21 在既有链路上真的跑过」，而不是「V21 永远是最高版本」。
    assertThat(versions).contains("21");
    assertThat(versions).startsWith("1", "2", "3");

    List<String> columns =
        jdbc.queryForList("select name from pragma_table_info('work_orders')", String.class);
    assertThat(columns).contains("source_work_order_id", "child_session_id", "child_run_id");
  }

  @Test
  @DisplayName("child_session_id 唯一约束已移除：同一子会话可落多张工单")
  void childSessionIdIsNoLongerUnique() {
    String childSessionId = "web:u1:agent:wo-wo-054";
    store.createOrGetExisting(order("wo-a", "run-a", "k1", "child-run-a", childSessionId, null));
    store.createOrGetExisting(order("wo-b", "run-b", "k2", "child-run-b", childSessionId, "wo-a"));

    List<WorkOrder> chain = store.findByChildSessionId(childSessionId);
    assertThat(chain).hasSize(2);
    assertThat(chain.get(1).sourceWorkOrderId()).isEqualTo("wo-a");
    assertThat(chain.get(1).status()).isEqualTo(WorkOrderStatus.COMPLETED);
    // 续派沿用来源工单的会话，但工单 / 子运行标识各自独立。
    assertThat(chain.get(1).workOrderId()).isNotEqualTo(chain.get(0).workOrderId());
    assertThat(chain.get(1).childRunId()).isNotEqualTo(chain.get(0).childRunId());
  }

  @Test
  @DisplayName("child_run_id 唯一性仍在：同一子运行不能对应两张工单")
  void childRunIdStillUnique() {
    String childSessionId = "web:u1:agent:wo-wo-054-dupe";
    store.createOrGetExisting(order("wo-c", "run-c", "k3", "child-run-c", childSessionId, null));
    // 不同幂等键、但子运行标识重复：由库级唯一约束拦下，落单感知为「已存在」。
    WorkOrder duplicate =
        order("wo-d", "run-d", "k4", "child-run-c", "web:u1:agent:wo-wo-other", null);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.createOrGetExisting(duplicate))
        .isInstanceOf(RuntimeException.class);
    assertThat(store.findByChildRunId("child-run-c")).isPresent();
  }

  @Test
  @DisplayName("同一个 parent_run 的幂等键唯一性仍在")
  void parentRunIdempotencyStillUnique() {
    String firstSession = "web:u1:agent:wo-wo-idem-1";
    store.createOrGetExisting(
        order("wo-e", "run-e", "same-key", "child-run-e", firstSession, null));
    WorkOrder replay =
        store
            .createOrGetExisting(
                order(
                    "wo-f", "run-e", "same-key", "child-run-f", "web:u1:agent:wo-wo-idem-2", null))
            .workOrder();
    assertThat(replay.workOrderId()).isEqualTo("wo-e");
    assertThat(store.countByParentRunId("run-e")).isEqualTo(1);
  }

  @Test
  @DisplayName("按父会话列举：含续派链，按创建时间倒序；历史行的 source 保持 NULL（不回填）")
  void listByParentSessionKeepsHistoryAndOrder() {
    store.createOrGetExisting(
        order("wo-g", "run-g", "k7", "child-run-g", "web:u1:agent:wo-wo-054-chain", null));
    store.createOrGetExisting(
        order("wo-h", "run-h", "k8", "child-run-h", "web:u1:agent:wo-wo-054-chain", "wo-g"));

    List<WorkOrder> bySession = store.findByParentSessionId(SESSION);
    assertThat(bySession).hasSize(2);
    // 两行的 created_at 相同（测试夹具固定 NOW），倒序的次序由数据库决定；
    // 这里只断言集合内容与「首次为空 / 续派指向来源」的映射关系，不钉具体次序。
    WorkOrder first =
        bySession.stream()
            .filter(order -> "wo-g".equals(order.workOrderId()))
            .findFirst()
            .orElseThrow();
    WorkOrder second =
        bySession.stream()
            .filter(order -> "wo-h".equals(order.workOrderId()))
            .findFirst()
            .orElseThrow();
    assertThat(first.sourceWorkOrderId()).isNull();
    assertThat(second.sourceWorkOrderId()).isEqualTo("wo-g");
  }

  @Test
  @DisplayName("V21 可重跑：脚本幂等（临时表先 DROP，重建不炸）")
  void migrationScriptIsRepeatable() {
    // Flyway 正常只会跑一次；这里手工重放脚本正文，验证「临时表残留 / 重跑」不会失败。
    String script = readMigrationScript();
    for (int i = 0; i < 2; i++) {
      executeScript(script);
    }
    Integer rows = jdbc.queryForObject("select count(*) from work_orders", Integer.class);
    assertThat(rows).isNotNull();
    List<String> columns =
        jdbc.queryForList("select name from pragma_table_info('work_orders')", String.class);
    assertThat(columns).contains("source_work_order_id");
  }

  @Test
  @DisplayName("PostgreSQL 脚本静态核对：DROP CONSTRAINT + ADD COLUMN IF NOT EXISTS + 两条新索引")
  void postgresScriptHasExpectedStatements() {
    String pg = readResource("db/migration/postgresql/V21__work_order_continuations.sql");
    assertThat(pg)
        .contains(
            "ALTER TABLE work_orders DROP CONSTRAINT IF EXISTS work_orders_child_session_id_key")
        .contains("ADD COLUMN IF NOT EXISTS source_work_order_id")
        .contains("idx_work_orders_parent_child_session")
        .contains("idx_work_orders_source");
    // 不删 child_run_id 的唯一约束：PostgreSQL 侧本就没写它的 DROP。
    assertThat(pg).doesNotContain("child_run_id_key");
  }

  // ---------------------------------------------------------------- 辅助

  private static String readMigrationScript() {
    return readResource("db/migration/sqlite/V21__work_order_continuations.sql");
  }

  private static String readResource(String path) {
    try (var stream =
        WorkOrderContinuationMigrationTest.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("资源不存在：" + path);
      }
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 逐条执行 SQL 脚本（去注释、按分号切分；脚本里无存储过程，够用）。 */
  private void executeScript(String script) {
    StringBuilder builder = new StringBuilder();
    for (String line : script.split("\n")) {
      String trimmed = line.strip();
      if (trimmed.startsWith("--")) {
        continue;
      }
      builder.append(line).append('\n');
    }
    for (String statement : builder.toString().split(";")) {
      if (!statement.isBlank()) {
        jdbc.execute(statement);
      }
    }
  }

  private static WorkOrder order(
      String workOrderId,
      String parentRunId,
      String idempotencyKey,
      String childRunId,
      String childSessionId,
      String sourceWorkOrderId) {
    return new WorkOrder(
        workOrderId,
        parentRunId,
        SESSION,
        childRunId,
        childSessionId,
        idempotencyKey,
        "fp-" + idempotencyKey,
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "u1",
        "trace",
        "工单 " + workOrderId,
        "{\"prompt\":\"p\",\"data\":{}}",
        List.of("read_file"),
        null,
        60_000L,
        WorkOrderStatus.COMPLETED,
        "摘要",
        null,
        0L,
        null,
        null,
        null,
        NOW,
        NOW,
        NOW,
        NOW,
        sourceWorkOrderId);
  }
}
