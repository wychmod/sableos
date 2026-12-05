package com.sableos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.filechange.ApprovalBinding;
import com.sableos.core.filechange.ApprovalBindingContext;
import com.sableos.core.filechange.ApprovalTargetMismatchException;
import com.sableos.core.filechange.CommitProtectionLevel;
import com.sableos.core.filechange.CommitStageHook;
import com.sableos.core.filechange.DefaultFileVersionTracker;
import com.sableos.core.filechange.DefaultProtectedFileCommitterImpl;
import com.sableos.core.filechange.FileChangePolicy;
import com.sableos.core.filechange.FileChangeRecord;
import com.sableos.core.filechange.FileChangeStore;
import com.sableos.core.filechange.FileOperationType;
import com.sableos.core.filechange.FileSnapshotManager;
import com.sableos.core.filechange.FileVersionConflictException;
import com.sableos.core.filechange.OversizedSnapshotBehavior;
import com.sableos.core.filechange.RollbackStatus;
import com.sableos.core.filechange.TaskWorkspace;
import com.sableos.core.filechange.TaskWorkspaceBoundaryException;
import com.sableos.core.filechange.TaskWorkspaceContext;
import com.sableos.core.filechange.TaskWorkspaceStatus;
import com.sableos.core.filechange.TaskWorkspaceType;
import com.sableos.core.interaction.ResolvedTarget;
import com.sableos.core.run.RunContext;
import com.sableos.tool.filechange.SandboxPathBoundaryChecker;
import com.sableos.tool.interaction.FileTargetVersionResolver;
import com.sableos.tool.sandbox.PermissiveSandbox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 025 / TC-025-01、TC-025-02、TC-025-03：受保护装配下的写类工具——契约零变化、先读后写版本校验、022 审批绑定锁内复核、任务工作区越界零写入。
 *
 * <p>边界校验用生产实现 {@link SandboxPathBoundaryChecker}（沙箱 ∩ 活动任务根）。
 */
class FileToolsProtectionTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String RUN_ID = "run-025";
  private static final String SESSION_ID = "web:lead:agent";
  private static final String INTERACTION_ID = "int-1";
  private static final String V1 = "line-a\nline-b";
  private static final String V2 = "line-a\nline-b\nline-c";
  private static final String USER_EDIT = "用户手改";
  private static final long MAX_SNAPSHOT_BYTES = 1_048_576L;
  private static final int MAX_DIFF_PREVIEW_BYTES = 8192;
  private static final int MAX_TRACKED_VERSIONS = 64;

  @TempDir Path tempDir;

  private RecordingFileChangeStore changeStore;
  private DefaultFileVersionTracker tracker;
  private FileTools tools;
  private Path sandboxRoot;

  @BeforeEach
  void setUp() throws IOException {
    sandboxRoot = Files.createDirectories(tempDir.toRealPath().resolve("sandbox"));
    changeStore = new RecordingFileChangeStore();
    tracker = new DefaultFileVersionTracker(MAX_TRACKED_VERSIONS, CLOCK);
    tools = buildTools(List.of(), List.of());
  }

  /** 按给定 glob 装配一套受保护工具（无运行上下文 = 无人值守入口）。 */
  private FileTools buildTools(List<String> unattendedOverwrite, List<String> versionChecked) {
    FileSnapshotManager snapshotManager =
        new FileSnapshotManager(
            tempDir.resolve("snapshots"),
            MAX_SNAPSHOT_BYTES,
            OversizedSnapshotBehavior.REJECT_WRITE,
            null,
            CLOCK);
    FileChangePolicy policy =
        new FileChangePolicy(
            true,
            unattendedOverwrite,
            versionChecked,
            List.of(),
            List.of(),
            sandboxRoot,
            MAX_SNAPSHOT_BYTES,
            OversizedSnapshotBehavior.REJECT_WRITE,
            MAX_DIFF_PREVIEW_BYTES,
            MAX_TRACKED_VERSIONS);
    DefaultProtectedFileCommitterImpl committer =
        new DefaultProtectedFileCommitterImpl(
            changeStore,
            tracker,
            target -> CommitProtectionLevel.FULL_LOCAL_COOPERATIVE,
            new SandboxPathBoundaryChecker(new PermissiveSandbox()),
            snapshotManager,
            policy,
            tempDir.resolve("locks"),
            CommitStageHook.NO_OP,
            CLOCK);
    return new FileTools(new PermissiveSandbox(), committer, tracker, policy);
  }

  private static RunContext.Scope openInteractiveRun() {
    RunContext context = new RunContext(RUN_ID, null, SESSION_ID, "web", null, null, null, null);
    context.interactiveEnabled(true);
    return RunContext.open(context);
  }

  private static String argsJson(String path, String content) throws IOException {
    return MAPPER.writeValueAsString(
        MAPPER.createObjectNode().put("path", path).put("content", content));
  }

  private ApprovalBinding approve(String path, String content) throws IOException {
    ResolvedTarget target =
        new FileTargetVersionResolver()
            .resolve("write_file", argsJson(path, content))
            .orElseThrow();
    return ApprovalBinding.fromTargetVersionToken(INTERACTION_ID, target.targetVersion())
        .orElseThrow();
  }

  @Test
  @DisplayName("TC-025-02：受保护装配下 7 个工具契约零变化——新建走 CREATE 记录且返回文案不变")
  void protectedAssemblyKeepsToolContract() throws IOException {
    Path file = sandboxRoot.resolve("note.txt");

    String written = tools.writeFile(file.toString(), V1);

    assertThat(written).isEqualTo("已写入: " + file);
    assertThat(Files.readString(file)).isEqualTo(V1);
    assertThat(changeStore.records)
        .singleElement()
        .satisfies(
            record -> {
              assertThat(record.operationType()).isEqualTo(FileOperationType.CREATE);
              assertThat(record.toolName()).isEqualTo("write_file");
              assertThat(record.runId()).isEqualTo("standalone");
              assertThat(record.preVersion().exists()).isFalse();
              assertThat(record.postVersion().sha256()).isNotBlank();
              // 新建文件没有写前快照，回退即受保护删除，因此仍是可回退候选。
              assertThat(record.rollbackStatus()).isEqualTo(RollbackStatus.ACTIVE);
              assertThat(record.isRollbackCandidate()).isTrue();
            });
    assertThat(tools.readFile(file.toString(), null, null)).startsWith("     1\tline-a");
  }

  @Test
  @DisplayName("TC-025-01：交互入口先读后写——未读直接覆盖被拒，读过再写放行，外部改过再写仍被拒")
  void interactiveWriteRequiresFreshRead() throws IOException {
    Path file = sandboxRoot.resolve("edit.txt");
    Files.writeString(file, V1);

    try (RunContext.Scope ignored = openInteractiveRun()) {
      assertThatThrownBy(() -> tools.writeFile(file.toString(), V2))
          .isInstanceOf(FileVersionConflictException.class);
      assertThat(Files.readString(file)).isEqualTo(V1);

      tools.readFile(file.toString(), null, null);
      assertThat(tools.writeFile(file.toString(), V2)).isEqualTo("已写入: " + file);
      assertThat(Files.readString(file)).isEqualTo(V2);

      Files.writeString(file, USER_EDIT);
      assertThatThrownBy(() -> tools.writeFile(file.toString(), "覆盖用户改动"))
          .isInstanceOf(FileVersionConflictException.class);
      assertThat(Files.readString(file)).isEqualTo(USER_EDIT);
    }
  }

  @Test
  @DisplayName("TC-025-03：审批绑定匹配才落盘；写前版本或 diff 漂移即 409 且零写入")
  void approvalBindingIsRecheckedInsideCriticalSection() throws IOException {
    Path file = sandboxRoot.resolve("approved.txt");
    Files.writeString(file, V1);

    ApprovalBinding binding = approve(file.toString(), V2);
    try (ApprovalBindingContext.Scope ignored = ApprovalBindingContext.open(binding)) {
      assertThat(tools.writeFile(file.toString(), V2)).isEqualTo("已写入: " + file);
    }
    assertThat(Files.readString(file)).isEqualTo(V2);
    assertThat(changeStore.records.get(0).approvalInteractionId()).isEqualTo(INTERACTION_ID);

    Files.writeString(file, V1);
    ApprovalBinding staleVersion = approve(file.toString(), V2);
    Files.writeString(file, USER_EDIT);
    try (ApprovalBindingContext.Scope ignored = ApprovalBindingContext.open(staleVersion)) {
      assertThatThrownBy(() -> tools.writeFile(file.toString(), V2))
          .isInstanceOf(ApprovalTargetMismatchException.class)
          .satisfies(
              thrown ->
                  assertThat(((ApprovalTargetMismatchException) thrown).reasonCode())
                      .isEqualTo("PRE_VERSION_CHANGED"));
    }
    assertThat(Files.readString(file)).isEqualTo(USER_EDIT);

    Files.writeString(file, V1);
    ApprovalBinding staleDiff = approve(file.toString(), V2);
    try (ApprovalBindingContext.Scope ignored = ApprovalBindingContext.open(staleDiff)) {
      assertThatThrownBy(() -> tools.writeFile(file.toString(), "与批准内容不同"))
          .isInstanceOf(ApprovalTargetMismatchException.class)
          .satisfies(
              thrown ->
                  assertThat(((ApprovalTargetMismatchException) thrown).reasonCode())
                      .isEqualTo("DIFF_CHANGED"));
    }
    assertThat(Files.readString(file)).isEqualTo(V1);
    assertThat(changeStore.records).hasSize(1);
  }

  @Test
  @DisplayName("TC-025-04：活动任务工作区之外写入零落盘（含软链改指向边界外）")
  void writesOutsideActiveTaskWorkspaceAreRejected() throws IOException {
    Path workspaceRoot = Files.createDirectories(sandboxRoot.resolve("ws-task-a"));
    Path outside = Files.createDirectories(sandboxRoot.resolve("ws-task-b"));
    Path outsideFile = outside.resolve("victim.txt");
    Files.writeString(outsideFile, "original");
    TaskWorkspace workspace =
        new TaskWorkspace(
            "ws-task-a",
            null,
            RUN_ID,
            SESSION_ID,
            "lead",
            TaskWorkspaceType.DIRECTORY,
            workspaceRoot,
            null,
            null,
            null,
            TaskWorkspaceStatus.ACTIVE,
            null,
            null,
            Instant.parse("2026-03-01T10:00:00Z"),
            Instant.parse("2026-03-01T10:00:00Z"),
            null);

    try (TaskWorkspaceContext.Scope ignored = TaskWorkspaceContext.open(workspace)) {
      assertThatThrownBy(() -> tools.writeFile(outsideFile.toString(), "越界写入"))
          .isInstanceOf(TaskWorkspaceBoundaryException.class);
      assertThat(Files.readString(outsideFile)).isEqualTo("original");

      Path link = workspaceRoot.resolve("link.txt");
      try {
        Files.createSymbolicLink(link, outsideFile);
      } catch (UnsupportedOperationException | IOException e) {
        return;
      }
      assertThatThrownBy(() -> tools.writeFile(link.toString(), "经软链越界"))
          .isInstanceOf(TaskWorkspaceBoundaryException.class);
      assertThat(Files.readString(outsideFile)).isEqualTo("original");

      Path inside = workspaceRoot.resolve("inside.txt");
      assertThat(tools.writeFile(inside.toString(), V1)).isEqualTo("已写入: " + inside);
    }
    assertThat(changeStore.records).hasSize(1);
  }

  @Test
  @DisplayName("TC-025-02：无人值守覆盖保留旧契约；显式纳入版本检查的生成路径拦截旧版本")
  void unattendedOverwriteKeepsContractUnlessExplicitlyVersionChecked() throws IOException {
    Path report = sandboxRoot.resolve("report.md");
    Files.writeString(report, V1);

    // 无运行上下文 = 无人值守入口（定时 / 后台）：既有报表覆盖按旧契约直接生效，不要求先读。
    assertThat(tools.writeFile(report.toString(), V2)).isEqualTo("已写入: " + report);
    assertThat(Files.readString(report)).isEqualTo(V2);

    FileTools strict = buildTools(List.of(), List.of("**/generated/**"));
    Path generated = Files.createDirectories(sandboxRoot.resolve("generated")).resolve("out.md");
    Files.writeString(generated, V1);

    assertThatThrownBy(() -> strict.writeFile(generated.toString(), V2))
        .isInstanceOf(FileVersionConflictException.class);
    assertThat(Files.readString(generated)).isEqualTo(V1);

    strict.readFile(generated.toString(), null, null);
    assertThat(strict.writeFile(generated.toString(), V2)).isEqualTo("已写入: " + generated);
    assertThat(Files.readString(generated)).isEqualTo(V2);

    Files.writeString(generated, USER_EDIT);
    assertThatThrownBy(() -> strict.writeFile(generated.toString(), "再次覆盖"))
        .isInstanceOf(FileVersionConflictException.class);
    assertThat(Files.readString(generated)).isEqualTo(USER_EDIT);
  }

  @Test
  @DisplayName("TC-025-01：多编辑全有或全无——第二条失败时磁盘零写入、无变更记录")
  void multiEditFailureLeavesDiskUntouched() throws IOException {
    Path file = sandboxRoot.resolve("multi.txt");
    Files.writeString(file, V1);

    assertThatThrownBy(
            () ->
                tools.multiEdit(
                    file.toString(),
                    List.of(
                        new FileTools.Edit("line-a", "line-A", null),
                        new FileTools.Edit("不存在", "x", null))))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(Files.readString(file)).isEqualTo(V1);
    assertThat(changeStore.records).isEmpty();
  }

  /** 记录型变更存储：只保留插入的记录，供断言审计与零写入。 */
  private static final class RecordingFileChangeStore implements FileChangeStore {

    private final List<FileChangeRecord> records = new ArrayList<>();

    @Override
    public void insert(FileChangeRecord record) {
      records.add(record);
    }

    @Override
    public int nextChangeSeq(String runId) {
      return (int) records.stream().filter(record -> runId.equals(record.runId())).count() + 1;
    }

    @Override
    public Optional<FileChangeRecord> findById(String changeId) {
      return records.stream().filter(record -> changeId.equals(record.changeId())).findFirst();
    }

    @Override
    public List<FileChangeRecord> findByRunIdOrderBySeqAsc(String runId) {
      return records.stream()
          .filter(record -> runId.equals(record.runId()))
          .sorted(Comparator.comparingInt(FileChangeRecord::changeSeq))
          .toList();
    }

    @Override
    public List<FileChangeRecord> findByWorkspaceId(String workspaceId) {
      return records.stream().filter(record -> workspaceId.equals(record.workspaceId())).toList();
    }

    @Override
    public void updateRollbackOutcome(
        String changeId,
        RollbackStatus status,
        String conflictReason,
        String actualHash,
        String rolledBackBy,
        Instant rolledBackAt,
        String rollbackTraceId) {
      // 本测试不覆盖回退回写路径（由 core 与 storage 两侧覆盖）。
    }
  }
}
