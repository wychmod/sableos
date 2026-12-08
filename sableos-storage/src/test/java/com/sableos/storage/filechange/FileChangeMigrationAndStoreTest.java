package com.sableos.storage.filechange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.filechange.CommitProtectionLevel;
import com.sableos.core.filechange.FileChangeAttribution;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileVersion;
import com.sableos.core.filechange.RollbackStatus;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceStore;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.filechange.UncoveredChangeDetector;
import com.sableos.core.filechange.UncoveredChangeNotice;
import com.sableos.core.filechange.WorkspaceConflictException;
import com.sableos.core.tool.ToolExecutionMode;
import com.sableos.core.tool.ToolInvocationAuditEntry;
import com.sableos.storage.JpaToolInvocationAuditor;
import com.sableos.storage.StorageTestApplication;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 025 / TC-025-03、TC-025-04：Flyway V14 双表、变更记录往返、序号单调、回退结果回写、跨重启留存与活动根唯一约束。
 *
 * <p>重启用两个独立 Spring 上下文指向同一临时 SQLite 文件来模拟（进程内无任何内存缓存残留）。
 */
class FileChangeMigrationAndStoreTest {

  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final String RUN_A = "run-a";
  private static final String RUN_B = "run-b";
  private static final String SESSION_ID = "web:lead:agent";
  private static final String WORKSPACE_ID = "ws-task-a";
  private static final String REAL_PATH = "/tmp/sableos/a.txt";
  private static final String PRE_HASH = "a".repeat(64);
  private static final String POST_HASH = "b".repeat(64);
  private static final String DIFF_SHA = "c".repeat(64);
  private static final String SNAPSHOT_PATH = "/tmp/sableos/.sableos/snapshots/run-a/chg_1.snap";
  private static final String ACTUAL_HASH = "d".repeat(64);
  private static final String TRACE_ID = "trace-025";
  private static final String OWNER_ID = "lead";

  @TempDir static Path tempDir;

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  private ConfigurableApplicationContext start(String dbName) {
    context =
        new SpringApplicationBuilder(StorageTestApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:sqlite:" + tempDir.resolve(dbName),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
    return context;
  }

  private static FileChangeRecord record(String changeId, String runId, int changeSeq) {
    return new FileChangeRecord(
        changeId,
        runId,
        SESSION_ID,
        WORKSPACE_ID,
        "call-1",
        "write_file",
        FileOperationType.WRITE,
        FileChangeAttribution.CONFIRMED,
        changeSeq,
        REAL_PATH,
        REAL_PATH,
        new FileVersion(REAL_PATH, true, PRE_HASH, 12L, NOW, "key-pre"),
        new FileVersion(REAL_PATH, true, POST_HASH, 20L, NOW.plusSeconds(1), "key-post"),
        DIFF_SHA,
        "--- a.txt\n+++ a.txt",
        "interaction-1",
        "artifact-1",
        SNAPSHOT_PATH,
        CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
        RollbackStatus.ACTIVE,
        null,
        null,
        null,
        null,
        null,
        TRACE_ID,
        NOW,
        NOW);
  }

  private static TaskWorkspace workspace(String workspaceId, String rootPath) {
    return new TaskWorkspace(
        workspaceId,
        "wo-1",
        RUN_A,
        SESSION_ID,
        OWNER_ID,
        TaskWorkspaceType.DIRECTORY,
        Path.of(rootPath),
        null,
        null,
        null,
        TaskWorkspaceStatus.ACTIVE,
        null,
        null,
        NOW,
        NOW,
        null);
  }

  @Test
  @DisplayName("TC-025-03：V14 迁移后变更记录全字段往返（含版本、快照、审批与保护级别）")
  void recordRoundTripsAllColumns() {
    FileChangeStore store = start("round-trip.db").getBean(FileChangeStore.class);
    store.insert(record("chg_1", RUN_A, 1));

    FileChangeRecord loaded = store.findById("chg_1").orElseThrow();

    assertThat(loaded.runId()).isEqualTo(RUN_A);
    assertThat(loaded.sessionId()).isEqualTo(SESSION_ID);
    assertThat(loaded.workspaceId()).isEqualTo(WORKSPACE_ID);
    assertThat(loaded.toolCallId()).isEqualTo("call-1");
    assertThat(loaded.toolName()).isEqualTo("write_file");
    assertThat(loaded.operationType()).isEqualTo(FileOperationType.WRITE);
    assertThat(loaded.attribution()).isEqualTo(FileChangeAttribution.CONFIRMED);
    assertThat(loaded.changeSeq()).isEqualTo(1);
    assertThat(loaded.resolvedRealPath()).isEqualTo(REAL_PATH);
    assertThat(loaded.preVersion().sha256()).isEqualTo(PRE_HASH);
    assertThat(loaded.preVersion().sizeBytes()).isEqualTo(12L);
    assertThat(loaded.preVersion().lastModifiedAt()).isEqualTo(NOW);
    assertThat(loaded.preVersion().fileKey()).isEqualTo("key-pre");
    assertThat(loaded.postVersion().sha256()).isEqualTo(POST_HASH);
    assertThat(loaded.postVersion().sizeBytes()).isEqualTo(20L);
    assertThat(loaded.diffSha256()).isEqualTo(DIFF_SHA);
    assertThat(loaded.approvalInteractionId()).isEqualTo("interaction-1");
    assertThat(loaded.snapshotArtifactId()).isEqualTo("artifact-1");
    assertThat(loaded.snapshotPath()).isEqualTo(SNAPSHOT_PATH);
    assertThat(loaded.protectionLevel()).isEqualTo(CommitProtectionLevel.FULL_LOCAL_COOPERATIVE);
    assertThat(loaded.rollbackStatus()).isEqualTo(RollbackStatus.ACTIVE);
    assertThat(loaded.traceId()).isEqualTo(TRACE_ID);
    assertThat(loaded.createdAt()).isEqualTo(NOW);
    assertThat(loaded.isRollbackCandidate()).isTrue();
  }

  @Test
  @DisplayName("TC-025-03：序号按 run 单调递增且跨 run 隔离；按工作区查询只回本工作区")
  void changeSeqIsPerRunAndWorkspaceScoped() {
    FileChangeStore store = start("seq.db").getBean(FileChangeStore.class);
    assertThat(store.nextChangeSeq(RUN_A)).isEqualTo(1);
    store.insert(record("chg_a1", RUN_A, store.nextChangeSeq(RUN_A)));
    store.insert(record("chg_a2", RUN_A, store.nextChangeSeq(RUN_A)));
    store.insert(record("chg_b1", RUN_B, store.nextChangeSeq(RUN_B)));

    assertThat(store.nextChangeSeq(RUN_A)).isEqualTo(3);
    assertThat(store.nextChangeSeq(RUN_B)).isEqualTo(2);
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_A))
        .extracting(FileChangeRecord::changeId)
        .containsExactly("chg_a1", "chg_a2");
    assertThat(store.findByRunIdOrderBySeqAsc(RUN_B))
        .extracting(FileChangeRecord::changeId)
        .containsExactly("chg_b1");
    assertThat(store.findByWorkspaceId(WORKSPACE_ID)).hasSize(3);
    assertThat(store.findByWorkspaceId("ws-other")).isEmpty();
  }

  @Test
  @DisplayName("TC-025-03：回退结果回写落审计列；未知 changeId 零行变更")
  void rollbackOutcomeIsPersisted() {
    FileChangeStore store = start("rollback.db").getBean(FileChangeStore.class);
    store.insert(record("chg_1", RUN_A, 1));
    Instant rolledBackAt = NOW.plusSeconds(60);

    store.updateRollbackOutcome(
        "chg_1",
        RollbackStatus.ROLLBACK_CONFLICT,
        "USER_MODIFIED",
        ACTUAL_HASH,
        OWNER_ID,
        rolledBackAt,
        "trace-rb");

    FileChangeRecord loaded = store.findById("chg_1").orElseThrow();
    assertThat(loaded.rollbackStatus()).isEqualTo(RollbackStatus.ROLLBACK_CONFLICT);
    assertThat(loaded.rollbackConflictReason()).isEqualTo("USER_MODIFIED");
    assertThat(loaded.rollbackActualHash()).isEqualTo(ACTUAL_HASH);
    assertThat(loaded.rolledBackBy()).isEqualTo(OWNER_ID);
    assertThat(loaded.rolledBackAt()).isEqualTo(rolledBackAt);
    assertThat(loaded.rollbackTraceId()).isEqualTo("trace-rb");
    assertThat(loaded.updatedAt()).isEqualTo(rolledBackAt);

    store.updateRollbackOutcome(
        "chg_missing", RollbackStatus.ROLLED_BACK, null, null, OWNER_ID, rolledBackAt, "trace-rb");
    assertThat(store.findById("chg_missing")).isEmpty();
  }

  @Test
  @DisplayName("TC-025-03：重启后变更记录与任务工作区完整留存（含已清理状态）")
  void restartRetainsRecordsAndWorkspaces() {
    ConfigurableApplicationContext first = start("restart.db");
    FileChangeStore changeStore = first.getBean(FileChangeStore.class);
    TaskWorkspaceStore workspaceStore = first.getBean(TaskWorkspaceStore.class);
    changeStore.insert(record("chg_1", RUN_A, 1));
    workspaceStore.insert(workspace(WORKSPACE_ID, "/tmp/sableos/ws-task-a"));
    workspaceStore.updateStatus(
        WORKSPACE_ID, TaskWorkspaceStatus.CLEANED, "CLEANED", OWNER_ID, NOW.plusSeconds(30));
    closeContext();

    ConfigurableApplicationContext second = start("restart.db");
    FileChangeRecord reloaded =
        second.getBean(FileChangeStore.class).findById("chg_1").orElseThrow();
    TaskWorkspace reloadedWorkspace =
        second.getBean(TaskWorkspaceStore.class).findById(WORKSPACE_ID).orElseThrow();

    assertThat(reloaded.postVersion().sha256()).isEqualTo(POST_HASH);
    assertThat(reloaded.snapshotPath()).isEqualTo(SNAPSHOT_PATH);
    assertThat(reloadedWorkspace.status()).isEqualTo(TaskWorkspaceStatus.CLEANED);
    assertThat(reloadedWorkspace.cleanupReason()).isEqualTo("CLEANED");
    assertThat(reloadedWorkspace.cleanedBy()).isEqualTo(OWNER_ID);
    assertThat(reloadedWorkspace.cleanedAt()).isEqualTo(NOW.plusSeconds(30));
    assertThat(reloadedWorkspace.rootPath()).isEqualTo(Path.of("/tmp/sableos/ws-task-a"));
  }

  @Test
  @DisplayName("TC-025-04：活动根路径唯一——第二个 ACTIVE 冲突翻成 409，清理后可复用同一根路径")
  void activeRootPathIsUniqueUntilCleaned() {
    TaskWorkspaceStore store = start("root-unique.db").getBean(TaskWorkspaceStore.class);
    store.insert(workspace(WORKSPACE_ID, "/tmp/sableos/shared"));
    assertThat(store.findActiveByRootPath("/tmp/sableos/shared")).isPresent();

    assertThatThrownBy(() -> store.insert(workspace("ws-task-b", "/tmp/sableos/shared")))
        .isInstanceOf(WorkspaceConflictException.class)
        .hasMessageContaining("已被其他活动配置占用");

    store.updateStatus(
        WORKSPACE_ID, TaskWorkspaceStatus.CLEANED, "CLEANED", OWNER_ID, NOW.plusSeconds(30));
    store.insert(workspace("ws-task-b", "/tmp/sableos/shared"));

    assertThat(store.findActiveByRootPath("/tmp/sableos/shared"))
        .get()
        .extracting(TaskWorkspace::workspaceId)
        .isEqualTo("ws-task-b");
  }

  @Test
  @DisplayName("TC-025-03：同一 run 的重复 change_seq 被唯一索引兜住并重新取号")
  void duplicateChangeSeqIsRetriedWithFreshNumber() {
    FileChangeStore store = start("seq-unique.db").getBean(FileChangeStore.class);
    store.insert(record("chg_1", RUN_A, 1));

    // 模拟并发：另一个条带算出同一个 seq
    store.insert(record("chg_2", RUN_A, 1));

    assertThat(store.findByRunIdOrderBySeqAsc(RUN_A))
        .extracting(FileChangeRecord::changeId)
        .containsExactly("chg_1", "chg_2");
    assertThat(store.findById("chg_2").orElseThrow().changeSeq()).isEqualTo(2);
  }

  @Test
  @DisplayName("TC-025-03：回退结论已定的记录不再被并发改判")
  void rollbackOutcomeCannotBeOverwritten() {
    FileChangeStore store = start("rollback-guard.db").getBean(FileChangeStore.class);
    store.insert(record("chg_1", RUN_A, 1));

    store.updateRollbackOutcome(
        "chg_1", RollbackStatus.ROLLED_BACK, null, null, OWNER_ID, NOW.plusSeconds(60), "t1");
    store.updateRollbackOutcome(
        "chg_1",
        RollbackStatus.ROLLBACK_CONFLICT,
        "USER_MODIFIED",
        ACTUAL_HASH,
        OWNER_ID,
        NOW.plusSeconds(120),
        "t2");

    FileChangeRecord loaded = store.findById("chg_1").orElseThrow();
    assertThat(loaded.rollbackStatus()).isEqualTo(RollbackStatus.ROLLED_BACK);
    assertThat(loaded.rollbackConflictReason()).isNull();
    assertThat(loaded.rollbackTraceId()).isEqualTo("t1");
  }

  @Test
  @DisplayName("TC-025-03：未覆盖探测只点名非文件提交器工具，受保护文件工具零提示")
  void uncoveredDetectorFlagsOnlyNonFileTools() {
    ConfigurableApplicationContext started = start("uncovered.db");
    JpaToolInvocationAuditor auditor = started.getBean(JpaToolInvocationAuditor.class);
    for (String toolName :
        List.of(
            "write_file",
            "edit_file",
            "multi_edit",
            "file_change_rollback",
            "shell",
            "mcp__filesystem__write")) {
      auditor.record(
          new ToolInvocationAuditEntry(
              SESSION_ID,
              RUN_A,
              "call-" + toolName,
              // 035：这些是外部 / shell 工具的审计行；执行方式不影响未覆盖探测，用 NOT_EXECUTED 表示非文件提交器路径。
              ToolExecutionMode.NOT_EXECUTED,
              toolName,
              "{}",
              "{}",
              true,
              null,
              1L));
    }

    List<UncoveredChangeNotice> notices =
        started.getBean(UncoveredChangeDetector.class).detect(RUN_A);

    assertThat(notices)
        .extracting(UncoveredChangeNotice::toolCallId)
        .containsExactly("call-shell", "call-mcp__filesystem__write");
    assertThat(notices)
        .extracting(UncoveredChangeNotice::source)
        .containsExactly("SHELL_TOOL", "EXTERNAL_PROCESS");
    assertThat(notices)
        .extracting(UncoveredChangeNotice::attribution)
        .containsOnly(FileChangeAttribution.UNCONFIRMED);
    assertThat(notices)
        .extracting(UncoveredChangeNotice::summary)
        .allSatisfy(summary -> assertThat(summary).doesNotContain("{}"));
    assertThat(started.getBean(UncoveredChangeDetector.class).detect(RUN_B)).isEmpty();
  }
}
