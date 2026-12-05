# Tasks: 文件编辑保护、预览与回退（025-safe-file-changes）

**Branch**: `025-safe-file-changes` | **Spec**: [spec.md](./spec.md) | **Plan**: [plan.md](./plan.md)

> 迁移号：**V14**（`V14__file_change_records_and_workspaces.sql` 双轨）。前置：018 运行与身份、021 工具治理、022 审批、023 工单、024 共享任务（均已验收）。
>
> 硬红线：core 零依赖其他 `com.sableos.*` 模块；全链路锁用 `ReentrantLock`（禁 `synchronized` 包 I/O）；`TaskWorkspaceContext` 用普通 `ThreadLocal` 并纳入 `RuntimeContextSnapshot`；`FileTools` 全部 `@Tool` 方法首行保持 `sandbox.enforce(...)`（`ToolSandboxWiringTest` 零新增豁免）；日志用户可控值一律 `replaceAll("[\r\n]", "_")`；源码与测试禁 Java 18–21 专属语法（PMD 6.55 `targetJdk=17`）。

## Phase 1 · core 领域模型与契约（`com.sableos.core.filechange`）

- [x] T001 `FileVersion`（`exists + resolvedRealPath + sha256 + sizeBytes` 权威判据、`ABSENT_HASH`、`absent`、`hashOrAbsent`、`matches`）+ `TrackedFileVersion`
- [x] T002 `CommitProtectionLevel` / `FilesystemProtectionProbe` / `DefaultFilesystemProtectionProbe`（`FileStore.type()` 白名单 + 锁探测 + `unprotected-paths` 前缀 → `UNPROTECTED` fail-closed）
- [x] T003 `PathBoundaryChecker`（依赖倒置，解耦 core 与 `tool.Sandbox`）+ `CommitStageHook`（`NO_OP` + 两个门闩默认方法）
- [x] T004 `VersionCheckMode` / `FileOperationType` / `ApprovalBinding`（`file:<realPath>@<preHash>#<diffSha>`）/ `ContentTransformResult` / `FileCommitRequest` / `FileCommitResult` / `ProtectedFileCommitter`
- [x] T005 `FileChangeAttribution` / `RollbackStatus` / `FileChangeRecord` / `FileChangeStore` / `UncoveredChangeNotice` / `FileChangePreviewItem` / `FileChangePreview` / `RollbackItemOutcome` / `RollbackItemResult` / `RollbackReport` / `FileRollbackService`
- [x] T006 `TaskWorkspaceType` / `TaskWorkspaceStatus` / `TaskWorkspace` / `TaskWorkspaceContext`（普通 `ThreadLocal` + `Scope`）/ `CreateTaskWorkspaceCommand` / `WorkspaceCleanupResult` / `WorkspaceReferenceChecker` / `TaskWorkspaceStore` / `TaskWorkspaceService`
- [x] T007 五个领域异常：`FileVersionConflictException`(409) / `UnprotectedFilesystemException`(409) / `ApprovalTargetMismatchException`(409) / `WorkspaceCleanupBlockedException`(409) / `TaskWorkspaceBoundaryException`(403)
- [x] T008 `UnifiedDiffGenerator`（确定性统一 diff + `diffSha256`，不引第三方库）+ `FileChangeIds`（`chg_` + 24 hex，`ThreadLocalRandom`）
- [x] T009 `FileSnapshotManager`（写前快照落盘、读取、034 登记窄接口 `SnapshotArtifactRegistry` + `NoOpSnapshotArtifactRegistry` 默认实现）
- [x] T010 `FileChangePolicy`（交互 / 无人值守覆盖 / 显式版本校验 glob 的 `VersionCheckMode` 决策 + 快照与 diff 上限）
- [x] T011 `DefaultFileVersionTracker`（按会话分桶、容量上限、并发安全）
- [x] T012 `DefaultProtectedFileCommitterImpl`（锁内：保护级别核查 → `ReentrantLock` + 跨进程锁文件 `FileChannel.lock()` → `NOFOLLOW_LINKS` 实路径重解析 → `PathBoundaryChecker` 二次校验 → `FileVersion` 与 `ApprovalBinding` 复核 → 写前快照 → 内容变换 → 平台受保护物理提交 → 记录落库 + 追踪器刷新）
- [x] T013 `DefaultFileRollbackServiceImpl`（018 Run 授权、`changeSeq DESC` 逆序、冲突保留、`SNAPSHOT_EXPIRED`、`UNCONFIRMED` 跳过、双审计）
- [x] T014 `DefaultTaskWorkspaceServiceImpl`（`workspaceId` 白名单、幂等绑定、活动引用与未提交改动核查、条件式 Git worktree）
- [x] T015 `RuntimeContextSnapshot` 扩展：纳入 `TaskWorkspace` 显式跨线程传播并在 `finally` 恢复

## Phase 2 · storage（`com.sableos.storage.filechange`）

- [x] T016 Flyway **V14** 双轨迁移（`file_change_records` + `task_workspaces`，含 `uk_task_workspaces_active_root_path` 部分唯一索引）
- [x] T017 `FileChangeRecordEntity` / `FileChangeRecordRepository` / `JpaFileChangeStore`（`nextChangeSeq` 按 `runId` 单调、`updateRollbackOutcome`）
- [x] T018 `TaskWorkspaceEntity` / `TaskWorkspaceRepository` / `JpaTaskWorkspaceStore`（`findActiveByRootPath`）

## Phase 3 · tool

- [x] T019 `SandboxPathBoundaryChecker`（`Sandbox.enforce` ∩ 活动 `TaskWorkspace` 根，零放大沙箱边界）
- [x] T020 `FileTargetVersionResolver`（实现 022 `TargetVersionResolver`，产出 `ResolvedTarget` 与 025 绑定串 `targetVersion`）
- [x] T021 `FileTools` 双构造器（保留 `FileTools(Sandbox)` 向后兼容）+ 7 个 `@Tool` 方法首行 `sandbox.enforce` 不变 + 接入版本追踪与受保护提交
- [x] T022 `ShellTools` 活动 `TaskWorkspace` 存在时绑定 `ProcessBuilder.directory(...)`

## Phase 4 · web

- [x] T023 `FileChangeApiController`（`GET /runs/{runId}/file-changes`、`GET .../preview`、`POST .../rollback`）+ `FileChangeView` / `FileChangePreviewView` / `RollbackRequest` / `RollbackReportView`
- [x] T024 `TaskWorkspaceApiController`（`POST|GET|DELETE /api/v1/workspaces/tasks/{workspaceId}`）+ `CreateTaskWorkspaceRequest` / `TaskWorkspaceView`
- [x] T025 `GlobalExceptionHandler` 新增 7 个映射（`RunNotFoundException` 404 + 5×409 + `TaskWorkspaceBoundaryException` 403；`WorkspaceCleanupBlockedException` 的 409 带阻断明细 `data`），信封保持 5 字段

## Phase 5 · boot / cli 装配

- [x] T026 `FileChangeProperties`（`sableos.filechange.*` 全量键，启动期 fail-fast 校验）
- [x] T027 `FileChangeConfiguration`（`ProtectedFileCommitter` / `FileVersionTracker` / `FileRollbackService` / `TaskWorkspaceService` / `FilesystemProtectionProbe` / `PathBoundaryChecker` / `FileChangePolicy` / `FileSnapshotManager`）
- [x] T028 `SableOsRuntime` 新增 `fileChangeStore` / `taskWorkspaceStore` / `uncoveredChangeDetector` bean；`ToolConfiguration` 向 `FileTools` 注入受保护提交链路

## Phase 6 · 测试（覆盖 TC-025-01 ~ TC-025-05）

- [x] T029 `ProtectedFileCommitterConcurrencyTest`（TC-025-01 / TC-025-05：双门闩竞态、软链重指、不受保护文件系统对照、批量全有或全无）
- [x] T030 `FileRollbackServiceTest`（TC-025-03：归属回退、用户改动冲突保留、Shell 未覆盖标记、快照过期、审计）
- [x] T031 `TaskWorkspaceServiceTest`（TC-025-04：双任务隔离、未提交改动 / 活动引用拦截、条件式 Git worktree）
- [x] T032 `FileToolsProtectionTest`（TC-025-01 / TC-025-02 / TC-025-03 审批绑定；既有 `FileToolsTest` 零改动全绿）
- [x] T033 `FileChangeMigrationAndStoreTest`（Flyway V14 SQLite 迁移与仓储查询、重启留存）
- [x] T034 `FileChangeApiControllerTest` / `TaskWorkspaceApiControllerTest`（018 鉴权 401/403、预览与回退信封、409 清理阻断）
- [x] T035 `SafeFileChangesIntegrationTest`（整机 + 真实文件系统 + Bearer 身份）

## Phase 7 · 门禁与留证

- [x] T036 `mvn -B spotless:apply` → `mvn -B clean verify -Dowasp.skip=true` 全绿（含 `ArchitectureTest` / `ToolSandboxWiringTest`）
- [x] T037 `acceptance-report.md`（H0–H6、每个 TC 的测试类 / 方法证据、命令、环境、各模块测试数）
- [x] T038 `spec.md` 状态 → `Implemented`；`specs/ROADMAP-018-034.md` 第 09 项勾选；`AGENTS.md` §5 首行 / §10.B / §10.C / §10.D 同步
