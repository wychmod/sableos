package com.sableos.storage.task;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.task.TaskScopeType;
import com.sableos.core.task.TeamTask;
import com.sableos.core.task.TeamTaskAuditEntry;
import com.sableos.core.task.TeamTaskDependency;
import com.sableos.core.task.TeamTaskStatus;
import com.sableos.core.task.TeamTaskStore;
import com.sableos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 024 / TC-024-02~04：共享任务的条件版本 CAS、依赖边替换、幂等键唯一约束与并发更新。
 *
 * <p>真 Flyway V13 + 真 SQLite；并发用例开 WAL 与 {@code busy_timeout}，两线程同时写不同行必须零丢写。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaTeamTaskStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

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

  @Autowired private TeamTaskStore store;

  @Test
  @DisplayName("创建：任务、依赖边与 CREATED 审计同事务落库，读取带回 dependsOnTaskIds")
  void createPersistsTaskDependenciesAndAudit() {
    String scope = "wo_create";
    TeamTask first = task("tsk_a", scope, "检索资料");
    store.create(
        first,
        List.of(),
        audit("tsk_a", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));
    TeamTask second = task("tsk_b", scope, "汇总结果");
    store.create(
        second,
        List.of(new TeamTaskDependency("tsk_b", "tsk_a", scope, NOW)),
        audit("tsk_b", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));

    assertThat(store.findById("tsk_b")).isPresent();
    assertThat(store.findById("tsk_b").orElseThrow().dependsOnTaskIds()).containsExactly("tsk_a");
    assertThat(store.findByScopeId(scope))
        .extracting(TeamTask::taskId)
        .containsExactlyInAnyOrder("tsk_a", "tsk_b");
    assertThat(store.findDependenciesByScopeId(scope)).hasSize(1);
    assertThat(store.findAuditByTaskId("tsk_b"))
        .singleElement()
        .satisfies(entry -> assertThat(entry.action()).isEqualTo("CREATED"));
  }

  @Test
  @DisplayName("条件 CAS：期望版本命中才更新，命中 0 行返回空且版本不变")
  void compareAndUpdateRejectsStaleVersion() {
    String scope = "wo_cas";
    TeamTask created = task("tsk_cas", scope, "初始");
    store.create(
        created,
        List.of(),
        audit("tsk_cas", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));

    TeamTask updated =
        created.withMutation(
            "改名",
            null,
            TeamTaskStatus.CLAIMED,
            "member-a",
            null,
            null,
            List.of(),
            NOW.plusSeconds(1),
            null);
    TeamTaskStore.UpdateResult hit =
        store.compareAndUpdate(
            "tsk_cas",
            1L,
            updated,
            null,
            audit(
                "tsk_cas",
                scope,
                "CLAIMED",
                TeamTaskStatus.PENDING,
                TeamTaskStatus.CLAIMED,
                1L,
                2L,
                null));
    assertThat(hit.updated()).isTrue();
    assertThat(hit.task().version()).isEqualTo(2L);
    assertThat(hit.task().title()).isEqualTo("改名");

    TeamTaskStore.UpdateResult miss =
        store.compareAndUpdate(
            "tsk_cas",
            1L,
            updated,
            null,
            audit(
                "tsk_cas",
                scope,
                "UPDATED",
                TeamTaskStatus.CLAIMED,
                TeamTaskStatus.CLAIMED,
                1L,
                2L,
                null));
    assertThat(miss.updated()).isFalse();
    assertThat(miss.conflictingAudit()).isNull();
    assertThat(store.findById("tsk_cas").orElseThrow().version()).isEqualTo(2L);
    assertThat(store.findAuditByTaskId("tsk_cas")).hasSize(2);
  }

  @Test
  @DisplayName("依赖替换：CAS 命中时同事务整体替换依赖边，未命中时不脏写")
  void compareAndUpdateReplacesDependenciesAtomically() {
    String scope = "wo_deps";
    store.create(
        task("tsk_d1", scope, "前置一"),
        List.of(),
        audit("tsk_d1", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));
    store.create(
        task("tsk_d2", scope, "前置二"),
        List.of(),
        audit("tsk_d2", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));
    TeamTask main = task("tsk_main", scope, "主任务");
    store.create(
        main,
        List.of(new TeamTaskDependency("tsk_main", "tsk_d1", scope, NOW)),
        audit("tsk_main", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));

    TeamTask updated =
        main.withMutation(
            main.title(),
            null,
            TeamTaskStatus.PENDING,
            null,
            null,
            null,
            List.of("tsk_d2"),
            NOW.plusSeconds(1),
            null);
    TeamTaskStore.UpdateResult result =
        store.compareAndUpdate(
            "tsk_main",
            1L,
            updated,
            List.of(new TeamTaskDependency("tsk_main", "tsk_d2", scope, NOW.plusSeconds(1))),
            audit(
                "tsk_main",
                scope,
                "DEPENDENCIES_UPDATED",
                TeamTaskStatus.PENDING,
                TeamTaskStatus.PENDING,
                1L,
                2L,
                null));

    assertThat(result.updated()).isTrue();
    assertThat(store.findById("tsk_main").orElseThrow().dependsOnTaskIds())
        .containsExactly("tsk_d2");

    TeamTaskStore.UpdateResult stale =
        store.compareAndUpdate(
            "tsk_main",
            1L,
            updated,
            List.of(new TeamTaskDependency("tsk_main", "tsk_d1", scope, NOW.plusSeconds(2))),
            audit(
                "tsk_main",
                scope,
                "DEPENDENCIES_UPDATED",
                TeamTaskStatus.PENDING,
                TeamTaskStatus.PENDING,
                1L,
                2L,
                null));
    assertThat(stale.updated()).isFalse();
    assertThat(store.findById("tsk_main").orElseThrow().dependsOnTaskIds())
        .containsExactly("tsk_d2");
  }

  @Test
  @DisplayName("幂等键：同 (scopeId, key) 第二次创建被唯一索引拦下并回查既有审计行")
  void duplicateIdempotencyKeyReturnsConflictingAudit() {
    String scope = "wo_idem";
    TeamTask first = task("tsk_i1", scope, "首次");
    TeamTaskStore.CreateResult created =
        store.create(
            first,
            List.of(),
            audit("tsk_i1", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, "key-1"));
    assertThat(created.created()).isTrue();

    TeamTask duplicate = task("tsk_i2", scope, "重试");
    TeamTaskStore.CreateResult replay =
        store.create(
            duplicate,
            List.of(),
            audit("tsk_i2", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, "key-1"));

    assertThat(replay.created()).isFalse();
    assertThat(replay.conflictingAudit()).isNotNull();
    assertThat(replay.conflictingAudit().taskId()).isEqualTo("tsk_i1");
    assertThat(store.findByScopeId(scope)).hasSize(1);
    assertThat(store.findAuditByIdempotencyKey(scope, "key-1")).isPresent();
  }

  @Test
  @DisplayName("TC-024-03：两条线程并发更新不同任务，两次变更全部保留")
  void concurrentUpdatesOnDifferentTasksBothSurvive() throws Exception {
    String scope = "wo_concurrent";
    TeamTask left = task("tsk_l", scope, "左");
    TeamTask right = task("tsk_r", scope, "右");
    store.create(
        left,
        List.of(),
        audit("tsk_l", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));
    store.create(
        right,
        List.of(),
        audit("tsk_r", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<TeamTaskStore.UpdateResult>> results = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      results.add(workers.submit(() -> updateOne(left, "左改", scope, ready, start)));
      results.add(workers.submit(() -> updateOne(right, "右改", scope, ready, start)));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<TeamTaskStore.UpdateResult> future : results) {
        assertThat(future.get(10, TimeUnit.SECONDS).updated()).isTrue();
      }
    }

    assertThat(store.findById("tsk_l").orElseThrow().title()).isEqualTo("左改");
    assertThat(store.findById("tsk_r").orElseThrow().title()).isEqualTo("右改");
    assertThat(store.findById("tsk_l").orElseThrow().version()).isEqualTo(2L);
    assertThat(store.findById("tsk_r").orElseThrow().version()).isEqualTo(2L);
  }

  @Test
  @DisplayName("TC-024-03：两条线程基于同一版本更新同一任务，恰好一方成功")
  void concurrentUpdatesOnSameVersionExactlyOneWins() throws Exception {
    String scope = "wo_race";
    TeamTask task = task("tsk_race", scope, "竞争");
    store.create(
        task,
        List.of(),
        audit("tsk_race", scope, "CREATED", null, TeamTaskStatus.PENDING, null, 1L, null));

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<TeamTaskStore.UpdateResult>> results = new ArrayList<>();
    List<Boolean> winners = new ArrayList<>();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      results.add(workers.submit(() -> updateOne(task, "甲改", scope, ready, start)));
      results.add(workers.submit(() -> updateOne(task, "乙改", scope, ready, start)));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<TeamTaskStore.UpdateResult> future : results) {
        winners.add(future.get(10, TimeUnit.SECONDS).updated());
      }
    }

    assertThat(winners).containsExactlyInAnyOrder(true, false);
    assertThat(store.findById("tsk_race").orElseThrow().version()).isEqualTo(2L);
    assertThat(store.findAuditByTaskId("tsk_race")).hasSize(2);
  }

  private TeamTaskStore.UpdateResult updateOne(
      TeamTask task, String nextTitle, String scope, CountDownLatch ready, CountDownLatch start)
      throws InterruptedException {
    ready.countDown();
    if (!start.await(5, TimeUnit.SECONDS)) {
      throw new IllegalStateException("并发测试没有开始");
    }
    TeamTask updated =
        task.withMutation(
            nextTitle,
            null,
            TeamTaskStatus.PENDING,
            null,
            null,
            null,
            List.of(),
            NOW.plusSeconds(1),
            null);
    return store.compareAndUpdate(
        task.taskId(),
        1L,
        updated,
        null,
        audit(
            task.taskId(),
            scope,
            "UPDATED",
            TeamTaskStatus.PENDING,
            TeamTaskStatus.PENDING,
            1L,
            2L,
            null));
  }

  private static TeamTask task(String taskId, String scopeId, String title) {
    return new TeamTask(
        taskId,
        scopeId,
        TaskScopeType.WORK_ORDER,
        scopeId,
        null,
        null,
        title,
        null,
        TeamTaskStatus.PENDING,
        null,
        "lead-a",
        null,
        1L,
        List.of(),
        NOW,
        NOW,
        null);
  }

  private static TeamTaskAuditEntry audit(
      String taskId,
      String scopeId,
      String action,
      TeamTaskStatus fromStatus,
      TeamTaskStatus toStatus,
      Long fromVersion,
      long toVersion,
      String idempotencyKey) {
    return new TeamTaskAuditEntry(
        0L,
        taskId,
        scopeId,
        action,
        "lead-a",
        fromStatus,
        toStatus,
        fromVersion,
        toVersion,
        Map.of("note", action),
        idempotencyKey,
        idempotencyKey == null ? null : "fp-" + idempotencyKey,
        "trace-1",
        NOW);
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("sableos-team-tasks-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
