package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.delegation.DelegationMode;
import com.sableos.core.delegation.WorkOrder;
import com.sableos.core.delegation.WorkOrderStatus;
import com.sableos.core.delegation.WorkOrderStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 023：work_orders 存取与单终态 CAS 验收（真 Flyway V12 + 真 SQLite）。
 *
 * <p>覆盖：幂等落单（重放返回既有行、不新增）、状态迁移条件 CAS、终态不可覆盖、父子关联与计数。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaWorkOrderStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JpaWorkOrderStore store;

  @Test
  @DisplayName("幂等落单：同 (parent_run_id, idempotency_key) 重放返回既有行且不新增")
  void createOrGetExistingIsIdempotent() {
    WorkOrder candidate = order("wo-idem-1", "run-a", "key-1", "child-run-1");
    WorkOrderStore.CreateResult first = store.createOrGetExisting(candidate);
    WorkOrderStore.CreateResult replay = store.createOrGetExisting(candidate);

    assertThat(first.created()).isTrue();
    assertThat(replay.created()).isFalse();
    assertThat(replay.workOrder().workOrderId()).isEqualTo("wo-idem-1");
    assertThat(store.countByParentRunId("run-a")).isEqualTo(1);
    assertThat(store.findByChildRunId("child-run-1")).isPresent();
  }

  @Test
  @DisplayName("状态迁移：CREATED → RUNNING → WAITING_INPUT → RUNNING，单终态 CAS 不可覆盖")
  void transitionsAndSingleTerminal() {
    WorkOrder candidate = order("wo-flow-1", "run-b", "key-flow", "child-run-flow");
    store.createOrGetExisting(candidate);

    assertThat(store.markRunning("wo-flow-1", NOW.plusSeconds(1), NOW.plusSeconds(1))).isTrue();
    assertThat(store.markRunning("wo-flow-1", NOW.plusSeconds(2), NOW.plusSeconds(2))).isFalse();

    assertThat(store.markWaitingInput("wo-flow-1", 1_000L, NOW.plusSeconds(3))).isTrue();
    assertThat(store.findById("wo-flow-1").orElseThrow().status())
        .isEqualTo(WorkOrderStatus.WAITING_INPUT);
    assertThat(store.resumeRunning("wo-flow-1", NOW.plusSeconds(4))).isTrue();

    assertThat(
            store.transitionToTerminal(
                "wo-flow-1",
                WorkOrderStatus.COMPLETED,
                "摘要",
                null,
                2_000L,
                10,
                5,
                15,
                NOW.plusSeconds(5)))
        .isTrue();
    // 迟到超时 / 重复取消：影响行数 0，原终态不被覆盖。
    assertThat(
            store.transitionToTerminal(
                "wo-flow-1",
                WorkOrderStatus.TIMED_OUT,
                null,
                "迟到",
                9_000L,
                null,
                null,
                null,
                NOW.plusSeconds(6)))
        .isFalse();

    WorkOrder finished = store.findById("wo-flow-1").orElseThrow();
    assertThat(finished.status()).isEqualTo(WorkOrderStatus.COMPLETED);
    assertThat(finished.resultSummary()).isEqualTo("摘要");
    assertThat(finished.activeDurationMs()).isEqualTo(2_000L);
    assertThat(finished.totalTokens()).isEqualTo(15);
    assertThat(finished.finishedAt()).isEqualTo(NOW.plusSeconds(5));
  }

  @Test
  @DisplayName("按父运行列出与计数：只含本父运行的工单")
  void listAndCountByParentRun() {
    store.createOrGetExisting(order("wo-list-1", "run-c", "k1", "child-list-1"));
    store.createOrGetExisting(order("wo-list-2", "run-c", "k2", "child-list-2"));
    store.createOrGetExisting(order("wo-list-3", "run-d", "k3", "child-list-3"));

    List<WorkOrder> orders = store.findByParentRunId("run-c");
    assertThat(orders).hasSize(2);
    assertThat(orders).allMatch(order -> "run-c".equals(order.parentRunId()));
    assertThat(store.countByParentRunId("run-c")).isEqualTo(2);
    assertThat(store.countByParentRunId("run-d")).isEqualTo(1);
  }

  @Test
  @DisplayName("transitionToTerminal 拒绝非终态入参")
  void terminalTransitionRejectsNonTerminalStatus() {
    store.createOrGetExisting(order("wo-guard-1", "run-e", "k1", "child-guard-1"));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                store.transitionToTerminal(
                    "wo-guard-1", WorkOrderStatus.RUNNING, null, null, 0L, null, null, null, NOW))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("只接受终态");
    assertThat(store.findById("wo-guard-1").orElseThrow().status())
        .isEqualTo(WorkOrderStatus.CREATED);
  }

  private static WorkOrder order(
      String workOrderId, String parentRunId, String idempotencyKey, String childRunId) {
    return new WorkOrder(
        workOrderId,
        parentRunId,
        "web:u:agent",
        childRunId,
        "child-session-" + workOrderId,
        idempotencyKey,
        "fingerprint-" + idempotencyKey,
        "agent",
        "agent",
        DelegationMode.SYNC,
        1,
        "u1",
        "trace-1",
        "工单标题",
        "{\"prompt\":\"检索\",\"data\":{}}",
        List.of("grep", "read_file"),
        null,
        60_000L,
        WorkOrderStatus.CREATED,
        null,
        null,
        0L,
        null,
        null,
        null,
        NOW,
        null,
        null,
        NOW);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-work-orders-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
