# Core Contracts: `com.sableos.core.filechange.*`

> 本契约定义 `025-safe-file-changes` 在 `sableos-core` 中对外暴露的核心领域模型、受保护提交协议、预览与归属回退接口、任务隔离工作区接口以及跨模块适配边界。所有类型严格遵守 `ArchitectureTest` 红线（零依赖 `tool`/`storage`/`web`/`boot`）与 PMD 6.55 `targetJdk=17` 语法边界。

---

## 1. 文件版本与会话级读取追踪

```java
package com.sableos.core.filechange;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * 某一时刻文件目标的可验证版本快照。
 *
 * <p>内容一致性以 {@code exists + resolvedRealPath + sha256 + sizeBytes} 为权威判据，避免 Windows/POSIX
 * 粗粒度 mtime 导致的同毫秒漏检；{@code lastModifiedAt} 与 {@code fileKey} 用于变更诊断与 inode 替换识别。
 */
public record FileVersion(
    String resolvedRealPath,
    boolean exists,
    String sha256,
    long sizeBytes,
    Instant lastModifiedAt,
    String fileKey) {

  public static final String ABSENT_HASH = "ABSENT";

  public static FileVersion absent(String resolvedRealPath) {
    return new FileVersion(resolvedRealPath, false, null, -1L, null, null);
  }

  /** 用于 022 审批绑定与审计展示的稳定哈希串（不存在时固定返回 "ABSENT"）。 */
  public String hashOrAbsent() {
    return exists && sha256 != null ? sha256 : ABSENT_HASH;
  }

  /** 权威版本匹配：存在性、真实路径、内容摘要与字节数须全部一致。 */
  public boolean matches(FileVersion other) {
    if (other == null) {
      return false;
    }
    if (this.exists != other.exists) {
      return false;
    }
    if (!Objects.equals(this.resolvedRealPath, other.resolvedRealPath)) {
      return false;
    }
    if (!this.exists) {
      return true;
    }
    return this.sizeBytes == other.sizeBytes && Objects.equals(this.sha256, other.sha256);
  }
}

public record TrackedFileVersion(
    String sessionId,
    String runId,
    FileVersion version,
    Instant recordedAt) {}

/**
 * 会话级已读/已提交文件版本追踪器（内存有界分桶，严禁跨会话共享）。
 */
public interface FileVersionTracker {

  /** 记录或刷新当前会话对某真实路径看到的最新版本（read_file 或提交成功后调用）。 */
  void record(String sessionId, String runId, FileVersion version);

  /** 查询当前会话针对该规范真实路径已记录的版本。 */
  Optional<TrackedFileVersion> find(String sessionId, Path resolvedRealPath);

  /** 清理会话内存桶（如会话归档/关闭时可选调用）。 */
  void clearSession(String sessionId);
}
```

---

## 2. 受并发保护提交协议与依赖倒置边界

```java
package com.sableos.core.filechange;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;

/** 当前路径所在文件系统可提供的并发提交保护级别。 */
public enum CommitProtectionLevel {
  /** Windows 本地 NTFS / ReFS：进程内 ReentrantLock + 跨进程锁文件 + 目标文件句柄强制排他 FileLock。 */
  FULL_LOCAL_MANDATORY,
  /** Linux / macOS 本地受支持文件系统：进程内 ReentrantLock + 跨进程锁文件 + 同目录临时文件 ATOMIC_MOVE。 */
  FULL_LOCAL_COOPERATIVE,
  /** 网络/分布式/FUSE 共享挂载、锁探测失败或配置标记的受限共享路径：fail-closed 拒绝提交。 */
  UNPROTECTED
}

/** 探测目标路径所在文件系统的并发保护级别（可注入测试替身以确定性覆盖 TC-025-05 对照组）。 */
@FunctionalInterface
public interface FilesystemProtectionProbe {
  CommitProtectionLevel probe(Path targetOrExistingAncestor);
}

/**
 * 依赖倒置边界校验接口：解耦 sableos-core 与 sableos-tool 的 Sandbox。
 *
 * <p>生产实现位于 {@code com.sableos.tool.filechange.SandboxPathBoundaryChecker}，内部同时执行：
 * (1) {@code sandbox.enforce(FILE_READ/FILE_WRITE, requested)} 与 {@code resolvedReal}；
 * (2) 若 {@code TaskWorkspaceContext.current()} 非空，强制交集落在活动任务目录内。
 */
public interface PathBoundaryChecker {
  void verifyRead(Path requestedPath, Path resolvedRealPath);
  void verifyWrite(Path requestedPath, Path resolvedRealPath);
}

/**
 * 受控测试门闩钩子（生产默认 NO_OP，专供 TC-025-05 在两处竞态窗口精准暂停验证）。
 */
public interface CommitStageHook {
  CommitStageHook NO_OP = new CommitStageHook() {};

  /** 门闩 1：预校验/审批通过后、进入 ProtectedFileCommitter 加锁之前。 */
  default void afterPrecheckBeforeLock(Path requestedPath) {}

  /** 门闩 2：临界区锁已持有、最终实路径/沙箱/版本复核全部通过后、物理落盘之前。 */
  default void afterFinalCheckBeforeCommit(Path resolvedRealPath) {}
}

public enum VersionCheckMode {
  /** 存量文件交互编辑与显式启用版本校验的生成路径：必须提供 expectedVersion 且与锁内实盘匹配。 */
  REQUIRE_VERSION_MATCH,
  /** 默认新建文件：锁内必须确认目标仍不存在（NOFOLLOW_LINKS），并发已创建则拒。 */
  MUST_NOT_EXIST,
  /** 无人值守/已配置覆盖路径（未命中显式版本校验时）：保留既有覆盖约定，仍执行沙箱与原子提交。 */
  UNATTENDED_OVERWRITE
}

public enum FileOperationType {
  CREATE,
  WRITE,
  EDIT,
  MULTI_EDIT,
  ROLLBACK_RESTORE,
  ROLLBACK_DELETE
}

/**
 * 022 审批绑定三元组：在临界区锁内与当前实路径、当前文件基准版本及重算 diff 摘要逐一比对。
 */
public record ApprovalBinding(
    String interactionId,
    String approvedRealPath,
    String approvedPreVersionHash,
    String approvedDiffSha256) {

  /** 规范目标版本绑定串：file:<resolvedRealPath>@<preVersionHash>#<diffSha256> */
  public String toTargetVersionToken() {
    return "file:" + approvedRealPath + "@" + approvedPreVersionHash + "#" + approvedDiffSha256;
  }
}

/** 纯内存内容转换结果（edit_file / multi_edit 在写盘前全有或全无执行）。 */
public record ContentTransformResult(String newContent, String summaryMessage) {}

/** 一次受保护提交请求。 */
public record FileCommitRequest(
    String runId,
    String sessionId,
    String workspaceId,
    String toolCallId,
    String toolName,
    FileOperationType operationType,
    Path requestedPath,
    VersionCheckMode versionCheckMode,
    FileVersion expectedVersion,                // REQUIRE_VERSION_MATCH 时必填；其他模式可空
    ApprovalBinding approvalBinding,            // 022 审批触发时必填；未启审批为 null
    boolean deleteTarget,                       // true 仅用于 ROLLBACK_DELETE（新建文件的回退删除）
    Function<String, ContentTransformResult> contentTransformer) {}

/** 受保护提交完成结果。 */
public record FileCommitResult(
    FileChangeRecord record,
    FileVersion preVersion,
    FileVersion postVersion,
    CommitProtectionLevel protectionLevel,
    String summaryMessage) {}

/**
 * 受并发保护的单操作文件提交器（FR-001 核心执行器）。
 *
 * <p>锁内一次性完成：保护级别核查 -> 规范路径双层加锁（ReentrantLock + OS FileLock）->
 * NOFOLLOW_LINKS 实路径重解析 -> PathBoundaryChecker 二次校验 -> FileVersion & ApprovalBinding 复核 ->
 * 写前快照捕获与 034 登记 -> 内容变换校验 -> 平台受保护物理提交 -> FileChangeRecord 落库与追踪器刷新。
 * 全链路严禁使用 synchronized 包裹任何 I/O 或等待。
 */
public interface ProtectedFileCommitter {
  /** 读取当前磁盘权威 FileVersion（经 NOFOLLOW_LINKS + 祖先 toRealPath 解析）。 */
  FileVersion inspect(Path requestedPath);

  /** 执行受并发保护的单操作提交或受保护删除。 */
  FileCommitResult commit(FileCommitRequest request);
}
```

---

## 3. 变更记录、预览与确认归属回退

```java
package com.sableos.core.filechange;

import com.sableos.core.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public enum FileChangeAttribution {
  /** 经由 FileTools + ProtectedFileCommitter 提交并留存版本快照，可进入安全回退候选集。 */
  CONFIRMED,
  /** 通过 Shell 或外部进程产生的未确认变更：仅在预览与报告中提示未覆盖，绝不自动回退。 */
  UNCONFIRMED
}

public enum RollbackStatus {
  ACTIVE,
  ROLLED_BACK,
  ROLLBACK_CONFLICT,
  ROLLBACK_BLOCKED,
  SNAPSHOT_EXPIRED,
  NOT_APPLICABLE
}

public record FileChangeRecord(
    String changeId,
    String runId,
    String sessionId,
    String workspaceId,
    String toolCallId,
    String toolName,
    FileOperationType operationType,
    FileChangeAttribution attribution,
    int changeSeq,
    String requestedPath,
    String resolvedRealPath,
    FileVersion preVersion,
    FileVersion postVersion,
    String diffSha256,
    String diffPreview,
    String approvalInteractionId,
    String snapshotArtifactId,
    String snapshotPath,
    CommitProtectionLevel protectionLevel,
    RollbackStatus rollbackStatus,
    String rollbackConflictReason,
    String rollbackActualHash,
    String rolledBackBy,
    Instant rolledBackAt,
    String rollbackTraceId,
    String traceId,
    Instant createdAt,
    Instant updatedAt) {}

/** core 层变更存储接口（由 sableos-storage JpaFileChangeStore 实现）。 */
public interface FileChangeStore {
  void insert(FileChangeRecord record);
  int nextChangeSeq(String runId);
  Optional<FileChangeRecord> findById(String changeId);
  List<FileChangeRecord> findByRunIdOrderBySeqAsc(String runId);
  List<FileChangeRecord> findByWorkspaceId(String workspaceId);
  void updateRollbackOutcome(
      String changeId,
      RollbackStatus status,
      String conflictReason,
      String actualHash,
      String rolledBackBy,
      Instant rolledBackAt,
      String rollbackTraceId);
}

/** 预览与回退报告中关于非文件工具（如 Shell）或外部进程的覆盖范围提示。 */
public record UncoveredChangeNotice(
    String source,           // 例如 "SHELL_TOOL" | "EXTERNAL_PROCESS"
    String toolCallId,       // 若来自 Shell 工具调用则关联 tool_invocations.tool_call_id
    String summary,          // 脱敏摘要
    FileChangeAttribution attribution) {}

public record FileChangePreviewItem(
    FileChangeRecord record,
    boolean currentVersionMatchesPost,
    String currentDiskHash,
    boolean rollbackEligible,
    String ineligibleReason) {}

public record FileChangePreview(
    String runId,
    String sessionId,
    List<FileChangePreviewItem> confirmedChanges,
    List<UncoveredChangeNotice> uncoveredNotices,
    int rollbackableCount,
    int conflictedCount,
    int uncoveredCount) {}

public enum RollbackItemOutcome {
  ROLLED_BACK,
  ALREADY_ROLLED_BACK,
  CONFLICT_PRESERVED,
  BLOCKED_BY_SANDBOX_OR_FS,
  SNAPSHOT_EXPIRED,
  SKIPPED_UNCONFIRMED,
  NOT_APPLICABLE
}

public record RollbackItemResult(
    String changeId,
    String resolvedRealPath,
    RollbackItemOutcome outcome,
    String expectedPostVersionHash,
    String actualCurrentVersionHash,
    String restoredVersionHash,
    String detail) {}

public record RollbackReport(
    String runId,
    String rollbackTraceId,
    String operatorPrincipalId,
    Instant executedAt,
    List<RollbackItemResult> results,
    List<UncoveredChangeNotice> uncoveredNotices,
    int restoredCount,
    int conflictCount,
    int blockedCount,
    int skippedCount) {}

/**
 * 变更查询、只读预览与确认归属回退编排服务。
 */
public interface FileRollbackService {
  /** 校验 018 Run READ 权限后返回按序变更清单。 */
  List<FileChangeRecord> listChanges(String runId, Principal principal);

  /** 校验 018 Run READ 权限后返回只读预览（含磁盘当前版本匹配状态与 Shell 未覆盖提示）。 */
  FileChangePreview preview(String runId, Principal principal);

  /**
   * 校验 018 Run 写/回退权限后，按 changeSeq DESC 逆序对指定（或全部）CONFIRMED 变更执行受保护回退。
   * 每次回退均经 ProtectedFileCommitter 并写入 file_change_records 与 tool_invocations 双审计。
   */
  RollbackReport rollback(String runId, List<String> changeIds, Principal principal);
}
```

---

## 4. 任务隔离工作区与条件式 Git Worktree

```java
package com.sableos.core.filechange;

import com.sableos.core.security.Principal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public enum TaskWorkspaceType {
  DIRECTORY,
  GIT_WORKTREE
}

public enum TaskWorkspaceStatus {
  ACTIVE,
  CLEANED,
  CLEANUP_FAILED
}

public record TaskWorkspace(
    String workspaceId,
    String workOrderId,
    String runId,
    String sessionId,
    String ownerPrincipalId,
    TaskWorkspaceType type,
    Path rootPath,
    Path sourceRepoPath,
    String baseRef,
    String branchName,
    TaskWorkspaceStatus status,
    String cleanupReason,
    String cleanedBy,
    Instant createdAt,
    Instant updatedAt,
    Instant cleanedAt) {}

/**
 * 活动任务工作区线程上下文（普通 ThreadLocal，严禁 InheritableThreadLocal；
 * 由 018 RuntimeContextSnapshot 跨虚拟线程显式捕获、安装并在 finally 恢复）。
 */
public final class TaskWorkspaceContext {
  public static TaskWorkspace current();
  public static Scope open(TaskWorkspace workspace);
  public static void clear();

  public interface Scope extends AutoCloseable {
    @Override void close();
  }
}

public record CreateTaskWorkspaceCommand(
    String workspaceId,       // [A-Za-z0-9][A-Za-z0-9_.-]{0,63}
    String workOrderId,
    String runId,
    String sessionId,
    TaskWorkspaceType requestedType, // DIRECTORY 或 GIT_WORKTREE（需配置启用且源仓库合法）
    String sourceRepoPath,           // GIT_WORKTREE 时必填
    String baseRef) {}               // GIT_WORKTREE 时可选，默认 HEAD

public record WorkspaceCleanupResult(
    String workspaceId,
    TaskWorkspaceStatus status,
    boolean cleaned,
    List<String> activeReferenceIds,
    List<String> uncommittedFiles,
    int unmergedCommitCount,
    String detail) {}

/** 引用核查接口（检查是否存在其他未终结运行/工单仍绑定该工作区）。 */
@FunctionalInterface
public interface WorkspaceReferenceChecker {
  List<String> findActiveReferences(String workspaceId, String excludeRunId);
}

public interface TaskWorkspaceStore {
  void insert(TaskWorkspace workspace);
  Optional<TaskWorkspace> findById(String workspaceId);
  Optional<TaskWorkspace> findActiveByRootPath(String normalizedRootPath);
  void updateStatus(
      String workspaceId,
      TaskWorkspaceStatus status,
      String cleanupReason,
      String cleanedBy,
      Instant cleanedAt);
}

public interface TaskWorkspaceService {
  /** 创建隔离目录或条件式 Git worktree；若同 workspaceId 已存在且参数一致则幂等返回，冲突抛 409。 */
  TaskWorkspace createOrBind(CreateTaskWorkspaceCommand command, Principal principal);

  Optional<TaskWorkspace> get(String workspaceId, Principal principal);

  /**
   * 清理前依次检查：
   * (1) 其他任务/运行的活动引用（非空即拒，抛 WorkspaceCleanupBlockedException）；
   * (2) 未提交改动/未合入提交（force=false 时非空即拒，返回完整脏文件清单；force=true 才执行强制清理并审计）。
   */
  WorkspaceCleanupResult cleanup(String workspaceId, boolean force, Principal principal);
}
```

---

## 5. 核心领域异常

| 异常类（`com.sableos.core.filechange`） | 语义 | Web HTTP 映射 |
| --- | --- | --- |
| `FileVersionConflictException` | 文件已读版本与当前磁盘不匹配，或新建目标已被并发创建（提示重新读取） | `409 Conflict` |
| `UnprotectedFilesystemException` | 目标所在文件系统或共享路径无法提供受并发保护的提交（FR-001） | `409 Conflict` |
| `ApprovalTargetMismatchException` | 022 批准后的实际目标、基准版本或 diff 已发生变化，原批准失效（FR-004） | `409 Conflict` |
| `WorkspaceCleanupBlockedException` | 任务工作区存在其他活动引用或未提交改动，拒绝无确认清理（FR-006） | `409 Conflict` |
| `TaskWorkspaceBoundaryException` | 文件或目录访问试图越出当前活动任务工作区边界（FR-006） | `403 Forbidden` |

---

## 6. `FileTools` 与 `022 TargetVersionResolver` 接线契约（`sableos-tool`）

1. **`FileTools` 双构造器**：
   - `public FileTools(Sandbox sandbox)`：保持既有签名与语义兼容，不破坏 `FileToolsTest`。
   - `public FileTools(Sandbox sandbox, FileVersionTracker versionTracker, ProtectedFileCommitter committer, FileChangePolicy policy, FileTargetVersionResolver targetVersionResolver)`：生产装配入口。
2. **首行沙箱红线不变**：`FileTools` 的 7 个 `@Tool` 方法第一条可执行语句均保持 `sandbox.enforce(new SandboxAction(...))`，确保 `ToolSandboxWiringTest` 零豁免通过。
3. **活动任务工作区解析**：当 `TaskWorkspaceContext.current()` 非空时，`FileTools` 在 `sandbox.enforce` 之后将相对路径解析到 `workspace.rootPath()`，并对解析后的规范真实路径校验 `resolvedReal.startsWith(workspace.rootPath())` 及二次 `sandbox.enforce`；`ShellTools` 在构造 `ProcessBuilder` 时设置 `.directory(workspace.rootPath().toFile())`。
4. **`FileTargetVersionResolver`**（实现 022 `com.sableos.core.interaction.TargetVersionResolver`）：
   - 针对 `write_file` / `edit_file` / `multi_edit`，返回 `ResolvedTargetVersion(resolvedRealPath, preVersion.hashOrAbsent(), diffSha256, targetVersionToken, sanitizedDiffPreview)`；
   - 审批通过恢复执行时，向 `FileTools` 传递 `ApprovalBinding`，最终由 `ProtectedFileCommitter` 在临界区锁内做原子二次验签。
