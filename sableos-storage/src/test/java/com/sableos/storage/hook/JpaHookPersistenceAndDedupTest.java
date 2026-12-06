package com.sableos.storage.hook;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookDecision;
import com.sableos.core.hook.HookExecutionMode;
import com.sableos.core.hook.HookExecutionRecord;
import com.sableos.core.hook.HookExecutionStatus;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookRule;
import com.sableos.core.hook.HookScope;
import com.sableos.core.run.RunMode;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 029：V17 双轨迁移、规则 CRUD 与 JSON 往返、执行审计 claim/complete、{@code UNIQUE (hook_id, event_id)} 并发去重。
 *
 * <p>真 Flyway V17 + 真 SQLite；并发用例开 WAL 与 {@code busy_timeout}，两线程同时投递同一事件必须恰好一次占坑成功。 表结构与
 * data-model.md §4 一致：{@code hook_rules} 与 {@code hook_executions} 双表、时间戳 INTEGER 毫秒、{@code UNIQUE
 * (hook_id, event_id)}。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaHookPersistenceAndDedupTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-06T02:00:00Z");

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
      Path path = Files.createTempFile("sableos-hook-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaHookRuleStore ruleStore;
  @Autowired private JpaHookExecutionAuditor auditor;
  @Autowired private HookRuleRepository ruleRepository;
  @Autowired private HookExecutionRepository executionRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void clean() {
    executionRepository.deleteAll();
    ruleRepository.deleteAll();
  }

  @Test
  @DisplayName("V17 迁移已应用：hook_rules / hook_executions 建表、列齐、唯一约束与查询索引存在")
  void migrationApplied() {
    List<String> versions =
        jdbcTemplate.queryForList(
            "select version from flyway_schema_history order by installed_rank", String.class);
    assertThat(versions).contains("17");

    assertThat(columnNames("hook_rules"))
        .contains(
            "id",
            "name",
            "description",
            "hook_point",
            "priority",
            "enabled",
            "scope_profiles_json",
            "scope_tools_json",
            "allowed_input_fields_json",
            "action_type",
            "action_config_json",
            "allow_external_side_effect",
            "timeout_ms",
            "created_by",
            "updated_by",
            "created_at",
            "updated_at");

    assertThat(columnNames("hook_executions"))
        .contains(
            "id",
            "hook_id",
            "hook_name",
            "hook_point",
            "action_type",
            "event_id",
            "run_id",
            "session_id",
            "tool_call_id",
            "tool_name",
            "profile_name",
            "run_mode",
            "execution_order",
            "decision",
            "status",
            "execution_mode",
            "reason",
            "input_summary_json",
            "duration_ms",
            "trace_id",
            "created_at",
            "finished_at");

    assertThat(indexNames("hook_executions"))
        .contains(
            "idx_hook_executions_run_id",
            "idx_hook_executions_event_id",
            "idx_hook_executions_session_id",
            "idx_hook_executions_trace_id");
    assertThat(uniqueIndexNames("hook_executions")).isNotEmpty();
    assertThat(indexNames("hook_rules")).contains("idx_hook_rules_point_enabled_priority");
  }

  @Test
  @DisplayName("SQLite 与 PostgreSQL 双轨 V17 脚本都在 classpath，且都声明 hook 双表与去重约束")
  void dualTrackMigrationsPresent() {
    String sqlite = readClasspath("/db/migration/sqlite/V17__hook_rules_and_executions.sql");
    String postgres = readClasspath("/db/migration/postgresql/V17__hook_rules_and_executions.sql");

    assertThat(sqlite)
        .contains("CREATE TABLE IF NOT EXISTS hook_rules")
        .contains("CREATE TABLE IF NOT EXISTS hook_executions")
        .contains("UNIQUE (hook_id, event_id)")
        .contains("created_at                 INTEGER");
    assertThat(postgres)
        .contains("CREATE TABLE IF NOT EXISTS hook_rules")
        .contains("CREATE TABLE IF NOT EXISTS hook_executions")
        .contains("CONSTRAINT uq_hook_executions_hook_event UNIQUE (hook_id, event_id)")
        .contains("TIMESTAMPTZ");
  }

  @Test
  @DisplayName("规则保存后按 (priority ASC, createdAt ASC, id ASC) 排序，JSON 列可无损往返")
  void saveRules_roundTripAndDeterministicOrder() {
    ruleStore.save(rule("hk_low", "low", 100, true, NOW.plusSeconds(20)));
    ruleStore.save(rule("hk_high", "high", 10, true, NOW.plusSeconds(30)));
    ruleStore.save(rule("hk_tie_late", "tie-late", 50, true, NOW.plusSeconds(11)));
    ruleStore.save(rule("hk_tie_early", "tie-early", 50, true, NOW.plusSeconds(10)));
    ruleStore.save(rule("hk_disabled", "disabled", 1, false, NOW.plusSeconds(40)));

    assertThat(ruleStore.listAll())
        .extracting(HookRule::id)
        .containsExactly("hk_disabled", "hk_high", "hk_tie_early", "hk_tie_late", "hk_low");
    assertThat(ruleStore.listEnabled())
        .extracting(HookRule::id)
        .containsExactly("hk_high", "hk_tie_early", "hk_tie_late", "hk_low");
    assertThat(ruleStore.countEnabledByHookPoint(HookPoint.PRE_TOOL)).isEqualTo(4);

    HookRule loaded = ruleStore.findById("hk_high").orElseThrow();
    assertThat(loaded.name()).isEqualTo("high");
    assertThat(loaded.description()).isEqualTo("规则 high");
    assertThat(loaded.hookPoint()).isEqualTo(HookPoint.PRE_TOOL);
    assertThat(loaded.priority()).isEqualTo(10);
    assertThat(loaded.enabled()).isTrue();
    assertThat(loaded.scope().profileNames()).containsExactly("daily-report");
    assertThat(loaded.scope().toolNames()).containsExactly("notify");
    assertThat(loaded.allowedInputFields()).containsExactly("channel");
    assertThat(loaded.actionType()).isEqualTo(HookActionType.RULE_VALIDATE);
    assertThat(loaded.actionConfig())
        .isEqualTo(
            Map.of(
                "fieldDenylist",
                Map.of("channel", List.of("prod-all")),
                "maxArgumentChars",
                4096,
                "denyMessage",
                "禁止向生产渠道发送通知"));
    assertThat(loaded.allowExternalSideEffect()).isFalse();
    assertThat(loaded.timeoutMs()).isEqualTo(1500);
    assertThat(loaded.createdBy()).isEqualTo("admin-1");
    assertThat(loaded.updatedBy()).isEqualTo("admin-1");
    assertThat(loaded.createdAt()).isEqualTo(NOW);
    assertThat(loaded.updatedAt()).isEqualTo(NOW);

    HookRuleEntity row = ruleRepository.findById("hk_high").orElseThrow();
    assertThat(row.getScopeProfilesJson()).isEqualTo("[\"daily-report\"]");
    assertThat(row.getScopeToolsJson()).isEqualTo("[\"notify\"]");
    assertThat(row.getAllowedInputFieldsJson()).isEqualTo("[\"channel\"]");
    assertThat(row.getActionConfigJson()).contains("\"channel\"").contains("prod-all");

    assertThat(ruleStore.findByName("high")).isPresent();
    assertThat(ruleStore.findByName("missing")).isEmpty();
  }

  @Test
  @DisplayName("删除规则返回受影响语义：命中返回 true，重复删除返回 false")
  void deleteById_reportsExistence() {
    ruleStore.save(rule("hk_del", "del", 100, true, NOW));

    assertThat(ruleStore.deleteById("hk_del")).isTrue();
    assertThat(ruleStore.deleteById("hk_del")).isFalse();
    assertThat(ruleStore.findById("hk_del")).isEmpty();
  }

  @Test
  @DisplayName("tryClaim 插入 RUNNING 占坑，complete 第二段短事务写入终态与耗时")
  void claimThenComplete_writesTerminalState() {
    HookExecutionRecord initial = execution("pre_tool:run_1:call_1", 1);
    Optional<Long> claimed = auditor.tryClaim(initial);

    assertThat(claimed).isPresent();
    long id = claimed.orElseThrow();
    HookExecutionRecord running =
        auditor.findByHookIdAndEventId("hk_1", "pre_tool:run_1:call_1").orElseThrow();
    assertThat(running.id()).isEqualTo(id);
    assertThat(running.status()).isEqualTo(HookExecutionStatus.RUNNING);
    assertThat(running.decision()).isNull();
    assertThat(running.finishedAt()).isNull();
    assertThat(running.runMode()).isEqualTo(RunMode.NORMAL);
    assertThat(running.inputSummaryJson()).contains("argumentKeys");

    auditor.complete(
        id,
        HookDecision.ALLOW,
        HookExecutionStatus.SUCCEEDED,
        HookExecutionMode.REAL,
        "校验通过",
        12L,
        NOW.plusMillis(12));

    HookExecutionRecord done =
        auditor.findByHookIdAndEventId("hk_1", "pre_tool:run_1:call_1").orElseThrow();
    assertThat(done.status()).isEqualTo(HookExecutionStatus.SUCCEEDED);
    assertThat(done.decision()).isEqualTo(HookDecision.ALLOW);
    assertThat(done.executionMode()).isEqualTo(HookExecutionMode.REAL);
    assertThat(done.reason()).isEqualTo("校验通过");
    assertThat(done.durationMs()).isEqualTo(12L);
    assertThat(done.finishedAt()).isEqualTo(NOW.plusMillis(12));
  }

  @Test
  @DisplayName("findByRunId 只返回该次运行记录，按 (createdAt ASC, id ASC) 排序")
  void findByRunId_ordersAndIsolates() {
    auditor.tryClaim(execution("evt_2", 2, "run_1", NOW.plusSeconds(2)));
    auditor.tryClaim(execution("evt_1", 1, "run_1", NOW.plusSeconds(1)));
    auditor.tryClaim(execution("evt_other", 1, "run_2", NOW));

    assertThat(auditor.findByRunId("run_1"))
        .extracting(HookExecutionRecord::eventId)
        .containsExactly("evt_1", "evt_2");
    assertThat(auditor.findByRunId("run_2"))
        .extracting(HookExecutionRecord::eventId)
        .containsExactly("evt_other");
    assertThat(auditor.findByRunId("run_missing")).isEmpty();
  }

  @Test
  @DisplayName("重复投递相同 (hook_id, event_id)：第二次 tryClaim 返回空且不覆盖原记录")
  void duplicateClaim_isDeduplicated() {
    Optional<Long> first = auditor.tryClaim(execution("evt_dup", 1));
    Optional<Long> second = auditor.tryClaim(execution("evt_dup", 2));

    assertThat(first).isPresent();
    assertThat(second).isEmpty();
    assertThat(executionRepository.count()).isEqualTo(1);
    HookExecutionRecord stored = auditor.findByHookIdAndEventId("hk_1", "evt_dup").orElseThrow();
    assertThat(stored.executionOrder()).isEqualTo(1);
    assertThat(stored.status()).isEqualTo(HookExecutionStatus.RUNNING);
  }

  @Test
  @DisplayName("删除规则后历史执行审计仍可查（无级联删除外键）")
  void auditSurvivesRuleDeletion() {
    ruleStore.save(rule("hk_1", "rule-one", 100, true, NOW));
    auditor.tryClaim(execution("evt_keep", 1));

    assertThat(ruleStore.deleteById("hk_1")).isTrue();

    assertThat(auditor.findByHookIdAndEventId("hk_1", "evt_keep"))
        .get()
        .extracting(HookExecutionRecord::hookName)
        .isEqualTo("rule-one");
  }

  @Test
  @DisplayName("两线程并发占坑同一 (hook_id, event_id)：恰好一次成功，库中仅一行")
  void concurrentClaims_exactlyOneWins() throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Boolean>> claims = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 2; i++) {
        int order = i + 1;
        claims.add(workers.submit(() -> claimOnce(order, ready, start)));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<Boolean> winners = new ArrayList<>();
      for (Future<Boolean> claim : claims) {
        winners.add(claim.get(10, TimeUnit.SECONDS));
      }
      assertThat(winners).containsExactlyInAnyOrder(true, false);
    }

    assertThat(executionRepository.count()).isEqualTo(1);
    assertThat(auditor.findByHookIdAndEventId("hk_1", "evt_race")).isPresent();
  }

  private boolean claimOnce(int order, CountDownLatch ready, CountDownLatch start)
      throws InterruptedException {
    ready.countDown();
    if (!start.await(5, TimeUnit.SECONDS)) {
      throw new IllegalStateException("并发测试没有开始");
    }
    return auditor.tryClaim(execution("evt_race", order)).isPresent();
  }

  private List<String> columnNames(String table) {
    return jdbcTemplate.queryForList("pragma table_info(" + table + ")").stream()
        .map(row -> String.valueOf(row.get("name")))
        .toList();
  }

  private List<String> indexNames(String table) {
    return jdbcTemplate.queryForList("pragma index_list(" + table + ")").stream()
        .map(row -> String.valueOf(row.get("name")))
        .toList();
  }

  private List<String> uniqueIndexNames(String table) {
    return jdbcTemplate.queryForList("pragma index_list(" + table + ")").stream()
        .filter(row -> String.valueOf(row.get("unique")).equals("1"))
        .map(row -> String.valueOf(row.get("name")))
        .toList();
  }

  private static String readClasspath(String resource) {
    try (InputStream stream = JpaHookPersistenceAndDedupTest.class.getResourceAsStream(resource)) {
      assertThat(stream).as("classpath 资源 %s 必须存在", resource).isNotNull();
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static HookRule rule(
      String id, String name, int priority, boolean enabled, Instant createdAt) {
    return new HookRule(
        id,
        name,
        "规则 " + name,
        HookPoint.PRE_TOOL,
        priority,
        enabled,
        new HookScope(List.of("daily-report"), List.of("notify")),
        List.of("channel"),
        HookActionType.RULE_VALIDATE,
        Map.of(
            "fieldDenylist",
            Map.of("channel", List.of("prod-all")),
            "maxArgumentChars",
            4096,
            "denyMessage",
            "禁止向生产渠道发送通知"),
        false,
        1500,
        "admin-1",
        "admin-1",
        NOW,
        NOW);
  }

  private static HookExecutionRecord execution(String eventId, int order) {
    return execution(eventId, order, "run_1", NOW);
  }

  private static HookExecutionRecord execution(
      String eventId, int order, String runId, Instant createdAt) {
    return new HookExecutionRecord(
        null,
        "hk_1",
        "rule-one",
        HookPoint.PRE_TOOL,
        HookActionType.RULE_VALIDATE,
        eventId,
        runId,
        "web:user-a:daily-report",
        "call_1",
        "notify",
        "daily-report",
        RunMode.NORMAL,
        order,
        null,
        HookExecutionStatus.RUNNING,
        HookExecutionMode.REAL,
        null,
        "{\"argumentKeys\":[\"channel\"],\"inputRedacted\":false}",
        0L,
        "4bf92f3577b34da6a3ce929d0e0e4736",
        createdAt,
        null);
  }
}
