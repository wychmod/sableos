package com.sableos.storage.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.preflight.PlannedChannelView;
import com.sableos.core.preflight.PreflightConfigSource;
import com.sableos.core.preflight.PreflightDetails;
import com.sableos.core.preflight.PreflightPreview;
import com.sableos.core.preflight.PreflightRun;
import com.sableos.core.preflight.SourceStatus;
import com.sableos.core.preflight.SourceView;
import com.sableos.core.preflight.TestDeliveryResult;
import com.sableos.core.preflight.TestDeliveryStatus;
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

/**
 * 030：V18 双轨迁移、报告正文 / 安全明细往返、测试投递条件状态机与重启对账。
 *
 * <p>真 Flyway V18 + 真 SQLite：投递资格只能从 {@code NOT_REQUESTED} 取得一次；收敛只允许 {@code IN_PROGRESS}；
 * 启动对账把在途投递记 {@code UNKNOWN} 且不重发。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaPreflightStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath() + "?foreign_keys=on";
  private static final Instant NOW = Instant.parse("2026-12-06T03:00:00Z");
  private static final String PROFILE = "weather-daily";
  private static final String SESSION = "preflight:operator:weather-daily:1";

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-preflight-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaPreflightStore store;
  @Autowired private PreflightRunRepository repository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    repository.deleteAll();
    jdbcTemplate.update("delete from runs");
  }

  @Test
  @DisplayName("V18 迁移已应用：preflight_runs 建表、列齐、外键与状态扫描索引存在")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("18");

    assertThat(columnNames("preflight_runs"))
        .contains(
            "run_id",
            "config_version",
            "config_observed_at",
            "config_source",
            "policy_revision",
            "preview_text",
            "preview_truncated",
            "details_json",
            "test_delivery_status",
            "test_delivery_call_id",
            "test_delivery_target_alias",
            "test_delivery_at",
            "test_delivery_reason",
            "updated_at");

    Integer indexes =
        jdbcTemplate.queryForObject(
            "select count(*) from sqlite_master where type = 'index'"
                + " and name = 'idx_preflight_runs_delivery_status'",
            Integer.class);
    assertThat(indexes).isEqualTo(1);

    // 外键声明存在且不级联删除：SQLite 只有开启 foreign_keys pragma 才强制执行，这里校验迁移本身
    // 确实声明了指向 runs 的外键、且删除动作为 NO ACTION（审计基线不被级联清掉）。
    var foreignKeys = jdbcTemplate.queryForList("pragma foreign_key_list(preflight_runs)");
    assertThat(foreignKeys).hasSize(1);
    assertThat(foreignKeys.get(0).get("table")).isEqualTo("runs");
    assertThat(foreignKeys.get(0).get("from")).isEqualTo("run_id");
    assertThat(foreignKeys.get(0).get("to")).isEqualTo("run_id");
    assertThat(foreignKeys.get(0).get("on_delete")).isEqualTo("NO ACTION");
  }

  @Test
  @DisplayName("报告正文与安全明细往返；超长明细退化为只保留截断标志")
  void reportRoundTrip() {
    insertRun("run_roundtrip", NOW, run("run_roundtrip"));
    PreflightRun accepted = store.findByRunId("run_roundtrip").orElseThrow();
    assertThat(accepted.preview().text()).isNull();
    assertThat(accepted.testDelivery().status()).isEqualTo(TestDeliveryStatus.NOT_REQUESTED);

    PreflightDetails details =
        new PreflightDetails(
            List.of(new SourceView("read-1", "open-meteo", SourceStatus.READ)),
            List.of(new PlannedChannelView("notify-1", "lesson31-weather", "webhook")),
            false);
    store.updateReport(
        "run_roundtrip", new PreflightPreview("北京 4°C，建议穿保暖外套。", false), details, NOW);

    PreflightRun report = store.findByRunId("run_roundtrip").orElseThrow();
    assertThat(report.preview().text()).isEqualTo("北京 4°C，建议穿保暖外套。");
    assertThat(report.preview().truncated()).isFalse();
    assertThat(report.details().sources()).hasSize(1);
    assertThat(report.details().sources().get(0).source()).isEqualTo("open-meteo");
    assertThat(report.details().plannedChannels()).hasSize(1);
    assertThat(report.details().plannedChannels().get(0).channel()).isEqualTo("lesson31-weather");
    assertThat(report.details().stepsTruncated()).isFalse();

    store.updateReport(
        "run_roundtrip", new PreflightPreview("已截断正文", true), PreflightDetails.EMPTY, NOW);
    assertThat(store.findByRunId("run_roundtrip").orElseThrow().preview().truncated()).isTrue();

    PreflightDetails huge = hugeDetails();
    store.updateReport("run_roundtrip", PreflightPreview.EMPTY, huge, NOW);
    PreflightRun degraded = store.findByRunId("run_roundtrip").orElseThrow();
    assertThat(degraded.details().sources()).isEmpty();
    assertThat(degraded.details().plannedChannels()).isEmpty();
    assertThat(degraded.details().stepsTruncated()).isTrue();
  }

  @Test
  @DisplayName("投递资格只取得一次；未发送与收敛都只从合法前置状态迁移")
  void deliveryStateMachine() {
    insertRun("run_delivery", NOW, run("run_delivery"));

    assertThat(store.claimTestDelivery("run_delivery", "call-1", "weather-test", NOW)).isTrue();
    assertThat(store.claimTestDelivery("run_delivery", "call-2", "weather-test", NOW)).isFalse();
    assertThat(store.findByRunId("run_delivery").orElseThrow().testDelivery().status())
        .isEqualTo(TestDeliveryStatus.IN_PROGRESS);

    // 已在途时不能再走「未发送」路径。
    assertThat(
            store.recordTestDeliveryWithoutSend(
                "run_delivery",
                "call-1",
                new TestDeliveryResult(
                    TestDeliveryStatus.SIMULATED, "call-1", "weather-test", "x")))
        .isFalse();

    store.settleTestDelivery(
        "run_delivery",
        "call-1",
        new TestDeliveryResult(TestDeliveryStatus.DELIVERED, "call-1", "weather-test", null));
    PreflightRun settled = store.findByRunId("run_delivery").orElseThrow();
    assertThat(settled.testDelivery().status()).isEqualTo(TestDeliveryStatus.DELIVERED);
    assertThat(settled.testDelivery().targetAlias()).isEqualTo("weather-test");

    // 已收敛后再次收敛不生效。
    store.settleTestDelivery(
        "run_delivery",
        "call-1",
        new TestDeliveryResult(TestDeliveryStatus.FAILED, "call-1", "weather-test", "late"));
    assertThat(store.findByRunId("run_delivery").orElseThrow().testDelivery().status())
        .isEqualTo(TestDeliveryStatus.DELIVERED);
  }

  @Test
  @DisplayName("未发送路径只从 NOT_REQUESTED 收敛，重复调用保留首次结论")
  void withoutSendKeepsFirstConclusion() {
    insertRun("run_simulated", NOW, run("run_simulated"));
    boolean first =
        store.recordTestDeliveryWithoutSend(
            "run_simulated",
            "call-1",
            new TestDeliveryResult(
                TestDeliveryStatus.SIMULATED, "call-1", "weather-test", "TEST_DELIVERY_DISABLED"));
    boolean second =
        store.recordTestDeliveryWithoutSend(
            "run_simulated",
            "call-2",
            new TestDeliveryResult(TestDeliveryStatus.FAILED, "call-2", "weather-test", "late"));

    assertThat(first).isTrue();
    assertThat(second).isFalse();
    PreflightRun row = store.findByRunId("run_simulated").orElseThrow();
    assertThat(row.testDelivery().status()).isEqualTo(TestDeliveryStatus.SIMULATED);
    assertThat(row.testDelivery().toolCallId()).isEqualTo("call-1");
  }

  @Test
  @DisplayName("重启对账把在途投递收敛为 UNKNOWN，且不触碰已收敛结论")
  void reconcileUnfinishedDeliveries() {
    insertRun("run_inflight", NOW, run("run_inflight"));
    insertRun("run_done", NOW, run("run_done"));
    store.claimTestDelivery("run_inflight", "call-1", "weather-test", NOW);
    store.claimTestDelivery("run_done", "call-9", "weather-test", NOW);
    store.settleTestDelivery(
        "run_done",
        "call-9",
        new TestDeliveryResult(TestDeliveryStatus.DELIVERED, "call-9", "weather-test", null));

    int reconciled = store.reconcileUnfinishedDeliveries();

    assertThat(reconciled).isEqualTo(1);
    PreflightRun inflight = store.findByRunId("run_inflight").orElseThrow();
    assertThat(inflight.testDelivery().status()).isEqualTo(TestDeliveryStatus.UNKNOWN);
    assertThat(inflight.testDelivery().reason()).isEqualTo("RESTART_INTERRUPTED");
    assertThat(store.findByRunId("run_done").orElseThrow().testDelivery().status())
        .isEqualTo(TestDeliveryStatus.DELIVERED);
    // 对账后仍是终态，绝不被再次发起。
    assertThat(store.claimTestDelivery("run_inflight", "call-2", "weather-test", NOW)).isFalse();
  }

  @Test
  @DisplayName("同一运行 id 重复插入直接失败，不静默覆盖已有报告")
  void duplicateRunIdRejected() {
    insertRun("run_dup", NOW, run("run_dup"));
    boolean failed = false;
    try {
      insertRun("run_dup", NOW.plusSeconds(1), run("run_dup"));
    } catch (RuntimeException expected) {
      failed = true;
    }
    assertThat(failed).isTrue();
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("SQLite foreign_keys 已开启：孤儿扩展行与删除仍被引用的父运行都被真实约束拒绝")
  void foreignKeysEnforced() {
    assertThat(jdbcTemplate.queryForObject("pragma foreign_keys", Integer.class)).isEqualTo(1);

    assertThatThrownBy(() -> store.insert(run("run_orphan")))
        .isInstanceOf(DataAccessException.class);

    insertRun("run_fk_parent", NOW, run("run_fk_parent"));
    assertThatThrownBy(
            () -> jdbcTemplate.update("delete from runs where run_id = ?", "run_fk_parent"))
        .isInstanceOf(DataAccessException.class);
  }

  private void insertRun(String runId, Instant acceptedAt, PreflightRun extension) {
    // 实体构造器是 protected（JPA 规范）；测试用原生 SQL 落 018 运行行，只验证 V18 外键与报告状态机。
    jdbcTemplate.update(
        "insert into runs (run_id, session_id, profile_name, entry_point, mode,"
            + " owner_principal_id, status, accepted_at, deadline_at, updated_at)"
            + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        runId,
        SESSION,
        PROFILE,
        "web_preflight",
        "PREFLIGHT",
        "operator",
        "ACCEPTED",
        acceptedAt.toEpochMilli(),
        acceptedAt.plusSeconds(60).toEpochMilli(),
        acceptedAt.toEpochMilli());
    store.insert(extension);
  }

  private static PreflightRun run(String runId) {
    return new PreflightRun(
        runId,
        "cfg_1234",
        NOW,
        PreflightConfigSource.REGISTERED,
        "preflight-v1",
        PreflightPreview.EMPTY,
        PreflightDetails.EMPTY,
        TestDeliveryResult.notRequested(),
        NOW);
  }

  private static PreflightDetails hugeDetails() {
    java.util.List<SourceView> sources = new java.util.ArrayList<>();
    for (int i = 0; i < 400; i++) {
      sources.add(new SourceView("call-" + i, "来源-" + i + "-".repeat(20), SourceStatus.READ));
    }
    return new PreflightDetails(sources, List.of(), false);
  }

  private List<String> columnNames(String table) {
    return jdbcTemplate.queryForList("pragma table_info(" + table + ")").stream()
        .map(row -> String.valueOf(row.get("name")))
        .toList();
  }
}
