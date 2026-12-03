# Implementation Plan: 文件编辑保护、预览与回退

**Branch**: `025-safe-file-changes` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/025-safe-file-changes/spec.md`

## Summary

在既有 `FileTools` + `WhitelistSandbox` 之上补齐**受并发保护的文件写入与编辑闭环**、**按运行归属的变更预览与 022 审批目标版本绑定**、**仅回退可确认归属变更的安全回退**，以及**受沙箱约束的任务隔离工作区与条件式 Git worktree 生命周期**。

技术路径：
1. 在 `sableos-core` 新增 `com.sableos.core.filechange` 包，承载 `FileVersion`、`FileVersionTracker`、`ProtectedFileCommitter`、`FileChangeStore`、`FileRollbackService`、`TaskWorkspace`、`TaskWorkspaceContext`、`TaskWorkspaceService` 与依赖倒置边界接口 `PathBoundaryChecker`、`FilesystemProtectionProbe`、`CommitStageHook`，零反向依赖 `tool`/`storage`/`web`。
2. 在 `sableos-tool` 增强 `FileTools`（保留首行 `sandbox.enforce(...)` 红线与单参构造器向后兼容）与 `ShellTools`（绑定活动任务工作目录），实现 `SandboxPathBoundaryChecker`（串联 `Sandbox.enforce` 与 `TaskWorkspaceContext` 交集）及 022 `FileTargetVersionResolver`。
3. 在 `sableos-storage` 通过 Flyway 双轨脚本 `V14__file_change_records_and_workspaces.sql` 落地 `file_change_records` 与 `task_workspaces` 两张表及对应 JPA 仓储实现；写前快照以 `TASK_SNAPSHOT` 类别接入 034 `TemporaryArtifactRegistry`。
4. 在 `sableos-web` 新增 `FileChangeApiController` 与 `TaskWorkspaceApiController`（全部接入 018 身份与对象授权，固定 5 字段 `ApiResponse` 信封），并在 `sableos-boot` 新增 `FileChangeConfiguration` 统一装配。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；遵循 PMD 6.55 `targetJdk=17` 语法约束（禁用 Java 18–21 语法如 record patterns、pattern switch；`record` 与 `sealed` 允许）。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 过渡线，本规格不升 Boot 4）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（仅用 Provider 抽象与 `@Tool` schema，禁用自动 tool 执行）、Spring Data JPA + Flyway、SQLite JDBC `3.53.4.0` / PostgreSQL `42.7.12`、springdoc `2.8.17` / swagger-ui `5.32.13`。不引入新增第三方依赖（快照哈希用 JDK `MessageDigest("SHA-256")`，统一 diff 在 `sableos-core` 轻量自实现，Git worktree 通过 `ProcessBuilder` argv 数组调用本机 `git`）。

**Storage**: Flyway 双轨迁移 `V14__file_change_records_and_workspaces.sql`（同时维护 `sableos-storage/src/main/resources/db/migration/sqlite/` 与 `postgresql/`，`ddl-auto=none`）：新增 `file_change_records`（变更审计、前后版本、归属与回退状态、034 快照产物引用）与 `task_workspaces`（隔离任务目录、工作树分支与引用状态）。写前快照字节存 `<workspaceRoot>/.sableos/snapshots/<runId>/<changeId>.snap`；跨进程锁文件存 `<workspaceRoot>/.sableos/locks/<sha256(realPath)>.lock`（不污染目标项目目录或 Git 状态）。

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvcBuilders.standaloneSetup` + `@TempDir`（真实本地文件系统 + 符号链接 + `CountDownLatch` 竞态门闩 + 临时 Git 仓库夹具）。`ToolSandboxWiringTest` 与 `ArchitectureTest` 作为必过门禁；集成测试打 `@Tag("integration")`。

**Target Platform & OS Filesystem Concurrency Boundaries**:
- **支持并放行受保护提交的本地文件系统**：
  - **Windows（`NTFS` / `ReFS`）**：`CommitProtectionLevel.FULL_LOCAL_MANDATORY`。通过「进程内按规范路径 `ReentrantLock` + 锁文件 `FileChannel.lock()` + 对存量目标文件句柄直接持有 Windows 强制排他 `FileChannel.lock()`」实现句柄级校验与提交合一；新建文件通过内核原子 `StandardOpenOption.CREATE_NEW` 拦截并发创建。
  - **Linux / macOS（`ext4` / `ext3` / `xfs` / `btrfs` / `zfs` / `tmpfs` / `apfs` / `hfs`）**：`CommitProtectionLevel.FULL_LOCAL_COOPERATIVE`。通过「进程内按规范路径 `ReentrantLock` + 跨进程锁文件 `FileChannel.lock()` + 锁内 `NOFOLLOW_LINKS` 实路径复核 + 版本复核 + 同目录临时文件 `fsync` + `ATOMIC_MOVE` / `REPLACE_EXISTING`」保护所有经由 SableOS / 协同锁协议发起的并发写入与回退。
- **协同写入边界与显式拒绝范围（满足 FR-001 与 Assumptions）**：
  - 网络与分布式文件系统（`nfs` / `nfs4` / `cifs` / `smb` / `smb2` / `smb3` / `smbfs` / `webdav` / `fuse.sshfs` / `fuse.s3fs` / `fuse.gcsfuse` / `9p` / `vboxsf` / 未显式信任的 `virtiofs`）、`FileChannel.lock()` 探测失败的挂载点、以及部署者配置 `sableos.filechange.unprotected-paths` 命中的共享路径，一律判为 `CommitProtectionLevel.UNPROTECTED`，**fail-closed 拒绝写入**，要求切换至受保护的本地工作区或任务隔离目录。
  - POSIX 平台 OS 锁默认是建议锁（advisory lock）：若同一本地共享目录上存在绕过 SableOS 且不遵守锁协议的外部进程，在预校验后、锁获取前的修改会被锁内版本核对拦截；若要求杜绝外部非协同进程在提交瞬间插队，部署应使用独立 `TaskWorkspace` 或 Windows NTFS 强制锁目录，或在配置中将共享挂载标记为受限路径。

**Project Type**: Maven 9 模块单体应用（不新增 Maven 模块）。

**Performance Goals**: 单次受保护提交（含 SHA-256 计算、锁获取、写前快照与原子替换，1 MB 以内文本文件）本地磁盘 < 20ms；预览/回退端点响应 < 200ms（不含 022 人工审批等待）。

**Constraints**:
- `com.sableos.core..` 严禁依赖其他 `com.sableos.*` 模块（`ArchitectureTest.CORE_MUST_NOT_DEPEND_ON_OTHER_MODULES`）。
- 严禁在 `synchronized` 块内执行任何阻塞 I/O、锁等待或门闩等待（JDK 21 虚拟线程钉住红线）；全链路锁一律用 `ReentrantLock`。
- 严禁使用 `InheritableThreadLocal`；`TaskWorkspaceContext` 使用普通 `ThreadLocal` 并纳入 018 `RuntimeContextSnapshot` 跨线程显式传播并在 `finally` 恢复原值。
- `FileTools` 全部 `@Tool` 方法首行保持 `sandbox.enforce(...)`（满足 `ToolSandboxWiringTest` 零新增豁免）。
- 响应体严格保持 5 字段 `ApiResponse`（无 `@JsonInclude(NON_NULL)`）；日志中所有用户可控路径与标识必须以 `String.replaceAll("[\r\n]", "_")` 净化（满足 findsecbugs）。
- 不新增第二个 `TaskDecorator`；JPA 扫描归属维持 `SableOsRuntime` 唯一声明。
- 条件式 Git worktree 仅在 `sableos.filechange.git-worktree.enabled=true` 且目标目录是合法本地 Git 仓库且本机可执行 `git` 时启用；否则使用独立受沙箱约束的任务目录（`TaskWorkspaceType.DIRECTORY`），并在结果与验收报告中明确适用状态。

**Scale/Scope**: 6 个 REST 端点（含预览、回退与任务工作区生命周期）；2 张 Flyway V14 新表；0 个新增 Maven 模块；覆盖 5 个必验用例（`TC-025-01` ~ `TC-025-05`）。

## Constitution Check

*GATE: Evaluated before Phase 0 research and re-checked after Phase 1 design.*

| 原则 | Phase 0 前判定 | Phase 1 后复核 | 依据 |
| --- | --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | ✅ PASS | 锁定 JDK 21 与 Spring Boot 3.5.16，遵循 PMD `targetJdk=17` 语法边界；不新增 Maven 模块；并发控制全部采用 `ReentrantLock` 适配虚拟线程 |
| II. 自实现 ReAct 循环 | ✅ PASS | ✅ PASS | 不引入 Spring AI Agent 抽象；文件版本校验与审批拦截自然挂载在既有 `ReActLoop` → `ToolExecutor` → `FileTools` 链路内 |
| III. Spring AI 只用一半 | ✅ PASS | ✅ PASS | `internalToolExecutionEnabled(false)` 不变；`FileTools` 仍仅使用 `@Tool` schema 生成，执行权与回退审计完全在 SableOS 侧 |
| IV. Provider 显式映射 | ✅ PASS | ✅ PASS | 不涉及 Provider 注册与发现机制 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | ✅ PASS | `FileTools`、`ShellTools`、`SandboxPathBoundaryChecker`、`FileTargetVersionResolver` 均留在唯一模块 `sableos-tool`；核心协议与 `TaskWorkspace` 接口在 `sableos-core` |
| VI. 审计 day one 落库 | ✅ PASS | ✅ PASS | 每次受保护文件写入与每次回退均同步持久化至 SQLite/PostgreSQL（`file_change_records` + `tool_invocations`），带 `run_id`、`trace_id` 与版本摘要 |
| VII. Sandbox 接口先行 | ✅ PASS | ✅ PASS | 完整保留 `Sandbox` 接口与 `WhitelistSandbox` 实现；**严禁使用 `SecurityManager`**；`FileTools` 首行 `sandbox.enforce(...)` 零豁免；`ProtectedFileCommitter` 锁内二次执行 `Sandbox.enforce` 并与 `TaskWorkspace` 根取交集，绝不放大沙箱边界 |
| VIII. 范围收敛 | ✅ PASS | ✅ PASS | 只交付文件工具可确认归属的保护、预览、回退与单机任务隔离目录/可选 worktree；Shell 自动恢复、OS 容器级进程隔离与企业治理留给后续扩展阶段 |
| IX. 每个 US 可演示 | ✅ PASS | ✅ PASS | US1（防覆盖 + 批量全有或全无 + 报表兼容）与 US2（预览 + 审批绑定 + 归属回退 + 隔离工作区）均具备独立自动化与 CLI/REST 演示路径（见 `quickstart.md`） |

**Verdict**: **PASS**（Phase 0 与 Phase 1 均无违宪项）。

## Project Structure

### Documentation (this feature)

```text
specs/025-safe-file-changes/
├── spec.md                       # 已定稿规格（不修改）
├── plan.md                       # 本文件：实施计划与架构门禁
├── research.md                   # Phase 0 技术决策 D-01 ~ D-09
├── data-model.md                 # Flyway V14 双轨 DDL、实体与状态机
├── quickstart.md                 # TC-025-01 ~ TC-025-05 验证步骤与命令
└── contracts/
    ├── filechange-core.md        # com.sableos.core.filechange.* 契约
    └── filechange-api.md         # REST API、018/022 集成与配置契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── filechange/
│   ├── FileVersion.java                    # 文件版本快照（realPath / exists / sha256 / size / mtime / fileKey）
│   ├── TrackedFileVersion.java             # 会话已读版本记录（含读取时间、runId）
│   ├── FileVersionTracker.java             # 会话级文件版本追踪器（有界并发安全）
│   ├── CommitProtectionLevel.java          # FULL_LOCAL_MANDATORY / FULL_LOCAL_COOPERATIVE / UNPROTECTED
│   ├── FilesystemProtectionProbe.java      # 文件系统保护级别探测接口（可测试替换）
│   ├── DefaultFilesystemProtectionProbe.java # 基于 FileStore.type() 与锁探测的默认实现
│   ├── PathBoundaryChecker.java            # 依赖倒置边界校验接口（解耦 core 与 tool.Sandbox）
│   ├── CommitStageHook.java                # 并发门闩测试钩子接口（默认 NO_OP，服务 TC-025-05）
│   ├── VersionCheckMode.java               # REQUIRE_VERSION_MATCH / MUST_NOT_EXIST / UNATTENDED_OVERWRITE
│   ├── ApprovalBinding.java                # 022 审批目标版本绑定值对象（realPath + preVersionHash + diffSha256）
│   ├── FileOperationType.java              # CREATE / WRITE / EDIT / MULTI_EDIT / ROLLBACK_RESTORE / ROLLBACK_DELETE
│   ├── FileCommitRequest.java              # 受保护提交请求
│   ├── FileCommitResult.java               # 受保护提交结果（含新版本、快照路径、统一 diff）
│   ├── ProtectedFileCommitter.java         # 受并发保护的单操作提交器（双层锁 + 实路径/沙箱/版本复核 + 原子提交）
│   ├── FileSnapshotManager.java            # 写前快照捕获、读取与 034 TemporaryArtifactRegistry 登记
│   ├── UnifiedDiffGenerator.java           # 轻量确定性统一 diff 与 diffSha256 计算
│   ├── FileChangeAttribution.java          # CONFIRMED / UNCONFIRMED
│   ├── RollbackStatus.java                 # ACTIVE / ROLLED_BACK / ROLLBACK_CONFLICT / ROLLBACK_BLOCKED / SNAPSHOT_EXPIRED / NOT_APPLICABLE
│   ├── FileChangeRecord.java               # 文件变更记录领域值对象
│   ├── FileChangeStore.java                # 变更记录存储接口（core 契约）
│   ├── UncoveredChangeNotice.java          # Shell / 外部未确认变更提示
│   ├── FileChangePreview.java              # 按运行聚合的变更预览与覆盖范围视图
│   ├── RollbackItemResult.java             # 单条变更回退结果（恢复 / 冲突 / 跳过 / 阻断）
│   ├── RollbackReport.java                 # 一次回退请求的可追溯报告
│   ├── FileRollbackService.java            # 预览、归属回退与审计编排服务
│   ├── TaskWorkspaceType.java              # DIRECTORY / GIT_WORKTREE
│   ├── TaskWorkspaceStatus.java            # ACTIVE / CLEANED / CLEANUP_FAILED
│   ├── TaskWorkspace.java                  # 任务工作区领域对象
│   ├── TaskWorkspaceContext.java           # 普通 ThreadLocal（严禁 InheritableThreadLocal）
│   ├── TaskWorkspaceStore.java             # 任务工作区存储接口（core 契约）
│   ├── WorkspaceCleanupResult.java         # 清理核查与处置结果（引用 / 未提交改动）
│   ├── TaskWorkspaceService.java           # 任务目录创建、可选 Git worktree 编排与安全清理
│   ├── FileChangePolicy.java               # 交互/无人值守/显式版本校验路径与快照上限策略
│   ├── FileVersionConflictException.java   # 版本不匹配或新建路径已并发存在（-> 409）
│   ├── UnprotectedFilesystemException.java # 不受保护文件系统/共享路径拒绝提交（-> 409）
│   ├── ApprovalTargetMismatchException.java# 审批目标/基准版本/diff 已变化（-> 409）
│   ├── TaskWorkspaceBoundaryException.java # 越出活动任务工作目录边界（-> 403）
│   └── WorkspaceCleanupBlockedException.java # 含未提交改动或活动引用阻止清理（-> 409）
└── run/
    └── RuntimeContextSnapshot.java         # 扩展：纳入 TaskWorkspaceContext 显式跨线程传播与 finally 恢复

sableos-tool/src/main/java/com/sableos/tool/
├── builtin/
│   ├── FileTools.java                      # 修改：保持首行 sandbox.enforce 与单参构造器兼容；接入版本追踪、受保护提交与任务目录边界
│   └── ShellTools.java                     # 修改：活动 TaskWorkspace 存在时绑定 ProcessBuilder.directory(...)
├── filechange/
│   ├── SandboxPathBoundaryChecker.java     # 新增：实现 PathBoundaryChecker（Sandbox.enforce ∩ TaskWorkspace 根）
│   └── FileTargetVersionResolver.java      # 新增：实现 022 TargetVersionResolver（生成与复核 file:<realPath>@<preHash>#<diffHash>）
└── sandbox/
    └── WhitelistPolicy.java                # 复用既有 resolveRealPath（可提升为 public 或包内适配，不改变匹配语义）

sableos-storage/src/main/
├── java/com/sableos/storage/filechange/
│   ├── FileChangeRecordEntity.java         # JPA 实体 -> file_change_records
│   ├── FileChangeRecordRepository.java     # Spring Data JPA 仓储
│   ├── JpaFileChangeStore.java             # 实现 core FileChangeStore
│   ├── TaskWorkspaceEntity.java            # JPA 实体 -> task_workspaces
│   ├── TaskWorkspaceRepository.java        # Spring Data JPA 仓储
│   └── JpaTaskWorkspaceStore.java          # 实现 core TaskWorkspaceStore
└── resources/db/migration/
    ├── sqlite/V14__file_change_records_and_workspaces.sql
    └── postgresql/V14__file_change_records_and_workspaces.sql

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java             # 修改：映射 025 领域异常至 403/409 统一 5 字段信封
└── api/
    ├── FileChangeApiController.java        # 新增：GET file-changes / GET preview / POST rollback
    ├── TaskWorkspaceApiController.java     # 新增：POST/GET/DELETE /api/v1/workspaces/tasks/{workspaceId}
    └── dto/
        ├── FileChangeView.java
        ├── FileChangePreviewView.java
        ├── RollbackRequest.java
        ├── RollbackReportView.java
        ├── CreateTaskWorkspaceRequest.java
        └── TaskWorkspaceView.java

sableos-boot/src/main/java/com/sableos/boot/
├── filechange/
│   ├── FileChangeProperties.java           # @ConfigurationProperties("sableos.filechange")
│   └── FileChangeConfiguration.java        # 装配 ProtectedFileCommitter / FileVersionTracker / FileRollbackService / TaskWorkspaceService
└── tool/
    └── ToolConfiguration.java              # 修改：向 FileTools 注入受保护提交、版本追踪、变更记录与策略

sableos-core/src/test/java/com/sableos/core/filechange/
├── ProtectedFileCommitterConcurrencyTest.java  # 覆盖 TC-025-01、TC-025-05（双门闩 + 软链重指 + 不受保护文件系统对照）
├── FileRollbackServiceTest.java                # 覆盖 TC-025-03（归属回退、用户改动冲突保留、Shell 未覆盖标记、审计）
└── TaskWorkspaceServiceTest.java               # 覆盖 TC-025-04（双任务隔离、未提交改动/引用拦截、条件式 Git worktree）

sableos-tool/src/test/java/com/sableos/tool/builtin/
├── FileToolsTest.java                          # 既有回归保持全绿
└── FileToolsProtectionTest.java                # 覆盖 TC-025-01、TC-025-02、TC-025-03 审批绑定

sableos-storage/src/test/java/com/sableos/storage/filechange/
└── FileChangeMigrationAndStoreTest.java        # 验证 Flyway V14 SQLite 迁移与仓储查询

sableos-web/src/test/java/com/sableos/web/api/
├── FileChangeApiControllerTest.java            # 覆盖 018 鉴权 401/403、预览与回退信封
└── TaskWorkspaceApiControllerTest.java         # 覆盖任务工作区创建、查询与 409 清理阻断
```

**Structure Decision**: 严格落在现有 9 个 Maven 模块内，不新增任何模块。通过 `com.sableos.core.filechange.PathBoundaryChecker` 接口做依赖倒置，使 `sableos-core` 零依赖 `sableos-tool`（守护 `ArchitectureTest`）；同时 `FileTools` 全部 `@Tool` 方法首行保持 `sandbox.enforce(...)`（守护 `ToolSandboxWiringTest` 零豁免）。

## Complexity Tracking

| Item | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| 跨平台双提交策略（POSIX 临时文件 `ATOMIC_MOVE` vs Windows NTFS 句柄排他 `FileChannel.lock()`） | Windows NTFS 不允许覆盖一个已被 `FileChannel` 打开加锁的目标文件（`ATOMIC_MOVE` 会抛 `AccessDeniedException`），而 POSIX `rename(2)` 允许原子替换且 `flock` 仅是建议锁。区分两种本地策略才能在 Windows 与 Linux CI 上同时通过 `TC-025-05` 且零虚报 | 仅做 `Files.writeString`：无并发保护且崩溃会留半截文件；仅做 POSIX `ATOMIC_MOVE` 不锁目标句柄：Windows 上无法阻断非协同写入且与并发句柄冲突 |
| 条件式 Git worktree（默认 `DIRECTORY` + 按配置与仓库条件启用 `GIT_WORKTREE`） | 非 Git 工作区或未安装 `git` 的单机部署仍需支持隔离任务目录（FR-006）；而研发仓库场景需要独立分支与 `git status` 未提交改动核查 | 强制要求 Git：阻塞无 Git 环境；不做 worktree：无法满足研发场景独立工作树核查与清理 |
| 跨进程锁文件置于 `<workspaceRoot>/.sableos/locks/` 而非目标同目录 | 在用户 Git 仓库内放 `.foo.sableos.lock` 会污染 `git status` 并在进程异常退出时留下未跟踪垃圾文件 | 同目录放锁文件会导致 `git status --porcelain` 误报未提交改动，破坏 `TC-025-04` 清理判定 |
