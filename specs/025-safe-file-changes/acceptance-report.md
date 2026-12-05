# 验收报告 — 文件编辑保护、预览与回退（025-safe-file-changes）

**Feature**: `025-safe-file-changes` · **验收日期**: 2026-12-05 · **分支**: `025-safe-file-changes`

**结论**：**全部必验用例实跑通过，H0–H6 有据可查。** 干净上下文只读评审后完成整改，最终 `mvn -B clean verify` 全绿（**1125 项测试，0 失败 0 错误 0 跳过**，9 个模块 SpotBugs `BugInstance size is 0`）。

## H0 开工与依赖

| 核对项 | 结论 |
| --- | --- |
| PRD / 技术方案 / 宪章 | 已读 `docs/DemandAnalysis.md`（阶段一待办第 8 项）、`docs/TechnicalSolution.md`、`AGENTS.md` 第 5 章、`.specify/memory/constitution.md` v1.0.1 |
| 前序规格 | 018 运行与可信身份、021 工具治理、022 审批、023 工单、024 共享任务 —— 均已验收 |
| 实际依赖 | core `security`（`Principal` / `PrincipalContext` / `AccessAuthorizer` / `RunAction`）、core `run`（`RunStore` 只读 + `RunContext` + `RuntimeContextSnapshot`）、core `tool`（`ToolInvocationAuditor`）、`ToolRegistry` / `Sandbox` |
| 交付范围 | US-1 预防覆盖外部修改（P1）+ US-2 预览与回退（P2）+ FR-006 任务隔离工作区；Flyway **V14**；零新增模块、零新增第三方依赖 |
| 明确不做 | Shell 改动的自动恢复（按 Assumptions 第 1 条，只做「未覆盖」提示）；进程级隔离（治理能力负责）；034 产物保留与清理（只留窄端口 `SnapshotArtifactRegistry`） |

## H1 设计保真

对照 `spec.md` / `plan.md` / `data-model.md` / `contracts/` 逐项核对交付入口、配置与契约：

| 契约 | 落地 |
| --- | --- |
| 版本与追踪 | `FileVersion`（`resolvedRealPath + exists + sha256 + sizeBytes + lastModifiedAt + fileKey`）、`TrackedFileVersion`、`FileVersionTracker` + `DefaultFileVersionTracker`（按会话分桶、LRU 上限、`ReentrantLock`） |
| 保护级别与边界 | `CommitProtectionLevel` / `FilesystemProtectionProbe` + `DefaultFilesystemProtectionProbe`、`PathBoundaryChecker`（依赖倒置）、`CommitStageHook`（两道门闩） |
| 提交契约 | `VersionCheckMode` / `FileOperationType` / `ApprovalBinding`（`file:<realPath>@<preHash>#<diffSha>`）/ `ApprovalBindingContext` / `ContentTransformResult` / `FileCommitRequest` / `FileCommitResult` / `ProtectedFileCommitter` |
| 回退契约 | `FileChangeAttribution` / `RollbackStatus` / `FileChangeRecord`（31 组件）/ `FileChangeStore` / `UncoveredChangeNotice` / `FileChangePreview(Item)` / `RollbackItemOutcome` / `RollbackItemResult` / `RollbackReport` / `FileRollbackService` |
| 任务工作区 | `TaskWorkspaceType` / `TaskWorkspaceStatus` / `TaskWorkspace` / `TaskWorkspaceContext`（普通 `ThreadLocal`）/ `CreateTaskWorkspaceCommand` / `WorkspaceCleanupResult` / `WorkspaceReferenceChecker` / `TaskWorkspaceStore` / `TaskWorkspaceService` / `GitWorktreeOperations` |
| 异常 | `FileVersionConflictException`(409) / `UnprotectedFilesystemException`(409) / `ApprovalTargetMismatchException`(409) / `WorkspaceCleanupBlockedException`(409 带明细) / `WorkspaceConflictException`(409) / `TaskWorkspaceBoundaryException`(403) / `RunNotFoundException`(404) |
| 工具与 diff | `UnifiedDiffGenerator`（LCS 上限 100 万格、超限退化全量替换）、`FileChangeIds`（`chg_` + 24 hex）、`FileEditTransformer`（写 / 精确替换 / 批量替换的唯一变换实现） |
| Flyway V14 双轨 | `db/migration/{sqlite,postgresql}/V14__file_change_records_and_workspaces.sql`（`file_change_records` + `task_workspaces`，含 `uk_task_workspaces_active_root_path` 部分唯一索引 `WHERE status='ACTIVE'`） |
| 存储适配 | `com.sableos.storage.filechange`：`FileChangeRecordEntity` / `TaskWorkspaceEntity` + 两仓储 + `JpaFileChangeStore` / `JpaTaskWorkspaceStore` / `JpaUncoveredChangeDetector` |
| 工具层 | `SandboxPathBoundaryChecker`（`Sandbox.enforce` ∩ 活动任务根）、`FileTools` 双构造器（7 个 `@Tool` 名 / 参数 / 文案零变化）、`ShellTools` 绑定任务根、`FileTargetVersionResolver` 升级为 025 绑定串 |
| REST | `FileChangeApiController`（3 端点）+ `TaskWorkspaceApiController`（3 端点）+ 10 个 DTO；`GlobalExceptionHandler` 新增 7 个映射 |
| 装配 | `FileChangeProperties`（`sableos.filechange.*`）+ `FileChangeConfiguration`（8 个 bean）；`SableOsRuntime` 新增 `fileChangeStore` / `taskWorkspaceStore` / `uncoveredChangeDetector`；`ToolConfiguration` 向 `FileTools` 注入受保护提交链路 |

**规格同步（三处）**：

1. 新增 `WorkspaceConflictException`(409) 与 `RunNotFoundException`(404)：`data-model.md` 只列了 5 个异常，但「同 `workspaceId` 绑定参数不同」与「按 `runId` 定位」在 HTTP 契约里必须可表达。
2. `ApiResponse` 新增 `error(int, String, T data)` 重载：025 的清理阻断 409 必须把引用清单 / 脏文件清单放进 `data`，原「错误时 `data` 恒为 null」的口径相应更新（信封仍是 5 字段）。
3. `FileTargetVersionResolver` 的 `targetVersion` 从 022 的版本串升级为 025 的 `file:<realPath>@<preHash>#<diffSha>` 三元组，`ApprovalBinding.fromTargetVersionToken` 是唯一反解点（用 `lastIndexOf('@')` / `lastIndexOf('#')`，路径里含 `@` / `#` 也不会错切）。

## H2 跨功能回归

| 回归面 | 证据 |
| --- | --- |
| 既有 `FileToolsTest` | 35 项全绿，**未改一行**（`FileTools(Sandbox)` 遗留构造保留，无提交器时走 `legacyWrite` 直写） |
| 021 工具治理 | `ToolSandboxWiringTest`（零新增豁免，7 个 `@Tool` 方法首行仍 `sandbox.enforce`）、`ToolAttributesClassificationTest` 全绿 |
| 022 审批 | `ToolExecutor.executeApproved` 把已批准三元组经 `ApprovalBindingContext` 带进提交临界区；`ToolExecutorApprovalTest` / `DefaultInteractionServiceTest` 等全绿 |
| 023 委派 | 工单与子运行零改动；`DefaultDelegationServiceTest` / `JpaWorkOrderStoreTest` 等全绿 |
| 018 运行与身份 | 本规格只用 `RunStore` 只读 + `RunAction.READ` / `CANCEL`；`RuntimeContextSnapshot` 扩第 6 份 `TaskWorkspace`（保留 5 参兼容构造器）；`RunCoordinatorTest` / `AccessAuthorizerTest` 全绿 |
| 024 共享任务 | 零改动，全绿 |
| 架构红线 | `ArchitectureTest` 全绿（`com.sableos.core..` 零反向依赖；`PathBoundaryChecker` 把 `Sandbox` 挡在 core 之外） |

## H3 依赖核实

**无新增第三方依赖**（`git diff pom.xml` 为空）。锁版本下核对过的现有 API：

- `FileChannel.lock()` + `NOFOLLOW_LINKS` 实路径重解析：macOS `/var` → `/private/var` 与 Windows 8.3 短名都靠 `FilePaths.resolveRealPath` 与 24 节 `WhitelistPolicy` 同一函数收敛（两侧任一不解析就误判越界）。
- `ProcessBuilder` argv 数组 + 虚拟线程读管道：`GitWorktreeOperations` 不拼 shell 字符串，`COMMAND_INJECTION` 做了带理由的方法级定点抑制。
- Spring Boot 对 `sableos.filechange.git-worktree.*` 的嵌套类绑定：由 `TaskWorkspaceServiceTest`（启用 / 未启用两态）与整机测试实跑证明。
- SQLite 部分唯一索引 `WHERE status='ACTIVE'`：并发第二个 ACTIVE 冲突由 `JpaTaskWorkspaceStore` 翻成 409（沿用 024 `isDuplicate` 判定口径）。

## H4 全局不变量

| 不变量（`AGENTS.md` §5） | 本规格落实 |
| --- | --- |
| 自实现 ReAct、Spring AI 只用一半 | 不触碰 `ReActLoop`；工具仍由 `ToolExecutor` 调度 |
| Tool 单模块 | `SandboxPathBoundaryChecker` / `FileEditTransformer` / `FileTargetVersionResolver` 都在唯一 `sableos-tool` 模块 |
| 审计 day one 落库 | 每次受保护提交落 `file_change_records`（含 `trace_id` / `change_seq` / 前后版本 / diff 指纹 / 保护级别）；回退结果回写 `rollback_status` / `rollback_conflict_reason` / `rollback_actual_hash` / `rolled_back_by` / `rolled_back_at` / `rollback_trace_id`；回退本身也落一条 `ROLLBACK_RESTORE` 记录 |
| `synchronized` 内禁阻塞 | 进程内用按规范路径哈希分条的 256 条 `ReentrantLock`，跨进程用 `FileChannel.lock()` 锁文件；全链路无 `synchronized` |
| 禁 `InheritableThreadLocal` / 唯一 `TaskDecorator` | `TaskWorkspaceContext` 与 `ApprovalBindingContext` 都是普通 `ThreadLocal`；跨线程传播只走 `RuntimeContextSnapshot`（第 6 份，`finally` 恢复目标线程原值），**未新增任何 `TaskDecorator`** |
| 禁 `UUID.randomUUID()` | `FileChangeIds` 用 `ThreadLocalRandom` 生成 `chg_` + 24 hex，并带方法级 `PREDICTABLE_RANDOM` 定点抑制与理由 |
| 表结构唯一权威是 Flyway 双轨 | V14 双轨脚本 + `ddl-auto=none` |
| 5 字段信封 | 6 个端点恒返回 `code`/`message`/`data`/`timestamp`/`traceId`；`traceId` 为 null 时也输出 |
| CRLF 净化 | 所有日志参数先 `replaceAll("[\r\n]", "_")`（findsecbugs 只认字面量写法，故净化助手一律用字面量） |
| 真实路径始终受沙箱约束 | 锁内 `NOFOLLOW_LINKS` 重解析后 `PathBoundaryChecker` 二次校验；生产实现 `SandboxPathBoundaryChecker` 对「请求路径」与「实路径」各 enforce 一次，再与活动任务根求交集，零放大沙箱边界 |
| 校验与写入的并发窗口有证据 | `CommitStageHook` 两道门闩分别卡「预校验后 / 加锁前」与「最终校验后 / 落盘前」，`ProtectedFileCommitterConcurrencyTest` 逐个钉死 |

## H5 实现质量

每个可由机器判定的必验断言都有纳入门禁的自动化测试（无人工复验项）。门禁命令：

```bash
mvn -B spotless:apply
mvn -B clean verify -Dowasp.skip=true
```

实跑结果：**BUILD SUCCESS，10 个模块全绿，1125 项测试**（0 失败 / 0 错误 / 0 跳过），Spotless / Checkstyle（0 违规）/ PMD（8 个 `ali-*` ruleset）/ SpotBugs+findsecbugs 全部 `BugInstance size is 0`。本规格没有新增 `@Tag("integration")` 用例，默认构建即覆盖全部必验断言。独立 OWASP Dependency-Check job 由 CI 强制执行（本地按 `AGENTS.md` §5.3 结论默认 `-Dowasp.skip=true`）。

门禁过程中实跑发现并修掉的实现问题（均已进本 PR）：

- **`ToolConfiguration` 三个 025 参数的 `@Lazy` 导致启动失败**：`FileChangePolicy` 是 `final` 类，延迟注入要 CGLIB 代理 → `Cannot subclass final class`。三者与 `ToolRegistry` 并无构造期环，已去掉 `@Lazy`（保留 023 的 `DelegationService` 那一个）。
- **`JpaTaskWorkspaceStore` 并发唯一冲突漏成 500**：Hibernate 6 + SQLite 方言把唯一索引冲突包成 `JpaSystemException` 而非 `DataIntegrityViolationException`，已按 024 口径判定后翻成 `WorkspaceConflictException`(409)。
- **回退目标把回退记录自己也选中**：空 `changeIds` 时会撤销上一次回退，已过滤 `!operationType.isRollback()`，预览对回退记录返回 `ROLLBACK_ORIGINATED`。
- **门闩二（最终校验后）此前没有用例**：`ProtectedFileCommitterConcurrencyTest` 补「竞争者插不进来、锁释放后按新版本判 409」。
- **TC-025-02 的无人值守覆盖此前没有用例**：补 `FileChangePolicyTest`（决策矩阵）与 `FileToolsProtectionTest` 的报表覆盖用例。

## H6 验收与留证

### 必验用例证据

| 用例 | 断言 | 测试类 / 方法 |
| --- | --- | --- |
| TC-025-01 | 交互入口先读后写：未读直接覆盖被拒、读过再写放行、外部改过再写仍被拒 | `FileToolsProtectionTest.interactiveWriteRequiresFreshRead` |
| TC-025-01 | 同版本并发写同一文件：恰好一次成功，另一次 409 且零写入 | `ProtectedFileCommitterConcurrencyTest.concurrentSameVersionExactlyOneWins` |
| TC-025-01 | 新建目标已被并发创建：`MUST_NOT_EXIST` 拒绝且原文件不被改写 | `createMustNotExistRejectsWhenTargetAppeared` |
| TC-025-01 | 多编辑全有或全无：第二条失败时磁盘零写入、无变更记录 | `transformerFailureLeavesDiskUntouched` / `FileToolsProtectionTest.multiEditFailureLeavesDiskUntouched` |
| TC-025-01 | 交互 / 无人值守的版本校验模式决策（含空配置安全） | `FileChangePolicyTest`（7 项） |
| TC-025-02 | 受保护装配下 7 个工具契约零变化（新建走 `CREATE` 记录、返回文案不变） | `FileToolsProtectionTest.protectedAssemblyKeepsToolContract` + 既有 `FileToolsTest`（35 项未改一行） |
| TC-025-02 | 既有报表覆盖按旧契约直接生效；显式纳入版本检查的生成路径拦截旧版本 | `FileToolsProtectionTest.unattendedOverwriteKeepsContractUnlessExplicitlyVersionChecked` / `FileChangePolicyTest.versionCheckedGeneratedPathWinsOverUnattendedOverwrite` |
| TC-025-02 | 软链改指向边界之外：锁内重解析后拒绝，零写入 | `ProtectedFileCommitterConcurrencyTest.symlinkRepointedOutsideBoundaryIsRejectedWithZeroWrites` / `FileToolsProtectionTest.writesOutsideActiveTaskWorkspaceAreRejected` |
| TC-025-03 | 审批绑定三元组在锁内复核：路径 / 基准版本 / diff 任一不符即 409 且零写入 | `ProtectedFileCommitterConcurrencyTest.approvalBindingIsRecheckedInsideLock` / `FileToolsProtectionTest.approvalBindingIsRecheckedInsideCriticalSection` |
| TC-025-03 | 归属确认的变更回退成功：内容恢复为写前版本，审计落双份 | `FileRollbackServiceTest.confirmedChangeRollsBackToPreVersion` |
| TC-025-03 | 用户改过文件则保留冲突：零写入，实盘哈希记入 `rollback_actual_hash` | `userModifiedFileIsPreservedAsConflict` |
| TC-025-03 | Shell 未覆盖提示随预览与报告返回，且永远不进入自动回退 | `shellChangesAreOnlyNoticed` / `FileChangeMigrationAndStoreTest.uncoveredDetectorFlagsOnlyNonFileTools` |
| TC-025-03 | 快照已被清理：标记 `SNAPSHOT_EXPIRED`，零写入 | `expiredSnapshotIsReportedWithoutWriting` |
| TC-025-03 | 重复回退幂等：第二次返回 `ALREADY_ROLLED_BACK` 且零磁盘写入 | `repeatedRollbackIsIdempotent` |
| TC-025-03 | 回退按 `changeSeq` 逆序处理（后做的先撤） | `rollbackProcessesInReverseOrder` |
| TC-025-03 | 鉴权：非运行发起人 403、运行不存在 404、`changeIds` 越出该运行 400；预览与清单都要 018 运行级 READ | `authorizationAndValidation` / `previewRequiresRunReadAccess` |
| TC-025-03 | V14 迁移后变更记录全字段往返、序号按 run 单调且跨 run 隔离、回退结果回写、重启留存 | `FileChangeMigrationAndStoreTest`（8 项，两个独立 Spring 上下文模拟重启） |
| TC-025-03 | HTTP：清单 / 预览 / 回退三端点 5 字段信封、401 / 403 / 404 | `FileChangeApiControllerTest`（6 项） |
| TC-025-03 | 整机：受保护提交落库后经 HTTP 可查、可预览、可回退，文件回到写前内容 | `SafeFileChangesIntegrationTest.fileChangesPreviewAndRollbackOverHttp` |
| TC-025-04 | 双任务目录隔离：各自只写获准目录，跨目录写入零落盘 | `TaskWorkspaceServiceTest.twoTaskWorkspacesStayIsolated` / `FileToolsProtectionTest.writesOutsideActiveTaskWorkspaceAreRejected` |
| TC-025-04 | 其他活动运行仍引用工作区：`force=false` 与 `force=true` 均 409 且目录完整保留 | `activeReferenceBlocksCleanupEvenWhenForced` |
| TC-025-04 | Git worktree 未提交改动：`force=false` 409 保留改动，`force=true` 才干净移除并审计 | `uncommittedChangesBlockCleanupUntilForced`（真 `git` + 临时仓库） |
| TC-025-04 | Git worktree 未启用 / 源目录非仓库：直接 400 且零登记、零目录 | `gitWorktreeDisabledIsRejected` / `nonRepositorySourceIsRejected` |
| TC-025-04 | 清理幂等、同 `workspaceId` 幂等重绑与参数冲突 409、属主 403 / 匿名 401 / 管理员放行、越界标识 400 | `directoryCleanupRemovesTreeAndIsIdempotent` / `rebindIsIdempotentAndRejectsDifferentBinding` / `ownershipIsEnforced` / `unsafeWorkspaceIdIsRejected` |
| TC-025-04 | 新建文件回退即受保护删除 | `FileRollbackServiceTest.createdFileRollsBackByProtectedDelete` |
| TC-025-04 | HTTP：创建 / 查询 / 清理三端点、409 带阻断明细、401 / 403 / 404 | `TaskWorkspaceApiControllerTest`（6 项）+ `SafeFileChangesIntegrationTest.taskWorkspaceLifecycleOverHttp` |
| TC-025-05 | 第一道门闩（预校验后、加锁前）：竞争者更新版本 / 改软链后，原提交零写入 | `ProtectedFileCommitterConcurrencyTest`（软链、不受保护、审批复核三项） |
| TC-025-05 | 第二道门闩（最终校验后、落盘前）：竞争者插不进来，锁释放后按新版本判 409 | `competingCommitCannotInsertBeforeProtectedCommit` |
| TC-025-05 | 不受保护的文件系统：直接拒绝提交，零写入、无变更记录 | `unprotectedFilesystemIsRejected` / `FileChangePolicyTest.unprotectedPrefixMatchesOnlyItselfAndDescendants` |
| TC-025-05 | 提交成功后落一条 `CONFIRMED` 记录、写前快照存在、追踪器刷新到写后版本 | `commitPersistsRecordSnapshotAndRefreshesTracker` |

### 额外加固用例

- **预览判定**：磁盘版本仍等于写后版本才标可回退，用户改动后给出原因码（`previewReportsEligibility`）。
- **活动根唯一**：并发第二个 ACTIVE 冲突翻成 409，清理后同一根路径可复用（`activeRootPathIsUniqueUntilCleaned`）。
- **装配**：025 两个存储端口都是 JPA 实现，7 个文件工具注册不变（`wiringUsesPersistentImplementations`）。
- **空配置**：glob / 前缀为 null 时不抛异常，退化为空集合。

### 评审整改新增证据

| 断言 | 测试类 / 方法 |
| --- | --- |
| 生产侧工作区绑定：运行绑定工作区时工具看到它、无绑定时不收紧、外层绑定不被覆盖（FR-006 在生产上成立） | `ToolExecutorTaskWorkspaceTest`（3 项） |
| 生产 `WorkspaceReferenceChecker`：属主运行处于 `ACCEPTED` / `RUNNING` / `WAITING_INPUT` 时 `force=false` 与 `force=true` 均 409 且 `activeReferenceIds` 含 runId，转终态后放行 | `SafeFileChangesIntegrationTest.productionReferenceCheckerBlocksCleanupWhileRunIsActive` |
| Git worktree 源仓库白名单：白名单外仓库 400、空白名单全拒、`baseRef` 选项注入（`-` 开头）400 | `TaskWorkspaceServiceTest.sourceRepoOutsideAllowlistIsRejected` / `emptyAllowlistDeniesEveryRepository` / `baseRefOptionInjectionIsRejected` |
| 快照内容与 `preVersion.sha256()` 不一致时拒绝恢复（恢复错版本比不恢复更糟） | `FileRollbackServiceTest.tamperedSnapshotIsRejected` |
| `ROLLBACK_*` 记录显式点名也不可回退（否则撤销上一次恢复） | `FileRollbackServiceTest.explicitRollbackOfRollbackRecordIsRejected` |
| 同 run 并发提交撞 `(run_id, change_seq)` 唯一索引后换独立事务重取号成功 | `FileChangeMigrationAndStoreTest.duplicateChangeSeqIsRetriedWithFreshNumber` |
| 已定回退结论（`ROLLED_BACK` / `CONFLICT` / `SNAPSHOT_EXPIRED`）不被并发回退改写 | `FileChangeMigrationAndStoreTest.rollbackOutcomeCannotBeOverwritten` |
| 保护开关关闭时 `FileTools` 退回直写且不记版本；目标超过 32 MiB 被拒 | `FileChangePolicyTest.protectionSwitchAndTargetSizeCap` + `FileToolsProtectionTest` |

### 各模块测试数

| 模块 | 025 前 | 025 后（含评审整改） | 新增 |
| --- | --- | --- | --- |
| sableos-core | 350 | **393** | +43 |
| sableos-provider | 43 | 43 | 0 |
| sableos-tool | 240 | **246** | +6 |
| sableos-storage | 112 | **120** | +8 |
| sableos-memory | 44 | 44 | 0 |
| sableos-channel-cli | 17 | 17 | 0 |
| sableos-web | 169 | **181** | +12 |
| sableos-cli | 14 | 14 | 0 |
| sableos-boot | 63 | **67** | +4 |
| **合计** | **1052** | **1125** | **+73** |

### 环境与提交

- **环境**：macOS（darwin 25.5.0）、JDK 21.0.12.1、Maven 3.9.9、Spring Boot 3.5.16、SQLite JDBC 3.53.4.0（默认档）；Git worktree 用例需要本机可执行 `git`（不可用时按 `assumeTrue` 跳过）。
- **命令**：`mvn -B spotless:apply` → `mvn -B clean verify -Dowasp.skip=true`（约 7 分钟）。
- **提交**：见本 PR 的 commit 链；`spec.md` 状态 `Implemented`，`ROADMAP-018-034.md` 进度 **9 / 17**。

### 评审整改

首版实现开 PR 后，由**上下文干净的只读子代理**评审（只读 diff + `AGENTS.md` §5/§8/§10 口径，禁止改文件与任何 git/gh 写操作）。评审结论：**4 条阻断 + 12 条重要 + 3 条建议**，全部处置完毕；逐条处置同时贴在 PR 评论里。

#### 阻断（4 条，全部修复）

| # | 问题 | 处置 | 证据 |
| --- | --- | --- | --- |
| B1 | `TaskWorkspaceContext` 在生产链路里**从未 `open`**——FR-006 的任务目录隔离在生产上不成立（只有测试手动绑定才生效） | `ToolExecutor.withAgentContext` 改为实例方法，按 `RunContext.current().runId()` 查 `TaskWorkspaceStore.findActiveByRunId` 后用 `TaskWorkspaceContext.open(...)` 包住执行；外层已绑定时不覆盖 | `ToolExecutorTaskWorkspaceTest`（3 项） |
| B2 | 没有生产 `WorkspaceReferenceChecker` bean，清理落到「零引用」默认实现 —— 等于允许删掉**运行中**的任务目录 | `FileChangeConfiguration` 新增生产 bean：工作区绑定的运行处于 `ACCEPTED` / `RUNNING` / `WAITING_INPUT` 即返回引用，**不排除属主运行**；无 `RunStore` 时 fail-closed 返回 runId | `SafeFileChangesIntegrationTest.productionReferenceCheckerBlocksCleanupWhileRunIsActive` |
| B3 | `FileTargetVersionResolver` 对 >1 MiB 文件返回 `null` 哈希（与提交器整读摘要口径不一致）→ 大文件 022 审批绑定必然失败 | 哈希口径单点化为流式 `FilePaths.sha256(Path)`（64 KiB 缓冲），解析器与提交器共用；超 `FileChangePolicy.maxTargetBytes()`（32 MiB）解析器返回 `UNRESOLVABLE`、提交器 400 | `FileChangePolicyTest.protectionSwitchAndTargetSizeCap`、`FileToolsProtectionTest` |
| B4 | `sourceRepoPath` 完全未校验 —— `git worktree add` 以该仓库为 cwd 并触发其 `post-checkout` 钩子，任意路径等于**主机 RCE**；`baseRef` 作为独立 argv token 未挡选项注入 | 新增 `sableos.filechange.git-worktree.allowed-repo-roots`（**空列表 = 全部拒绝**）+ `BASE_REF = [A-Za-z0-9][A-Za-z0-9._/+-]{0,127}` 格式校验 | `TaskWorkspaceServiceTest` 新增 3 项 |

#### 重要（12 条，全部修复）

| # | 问题 | 处置 |
| --- | --- | --- |
| I1 | 保护级别在**锁外**探测（TOCTOU：探测后、取锁前把软链改指向网络盘即可绕过） | 探测移入 `commitLocked`，按锁内重解析的实路径 `probeProtection(resolvedReal)` |
| I2 | 条带键与跨进程锁键取**请求路径**——同实文件经不同请求路径进来落不同条带，同 JVM 抢同一把 `FileChannel` 锁抛 `OverlappingFileLockException` | 两处键统一改 `FilePaths.resolveRealPath(...)`；`OverlappingFileLockException` 单独捕获翻成 `UnprotectedFilesystemException("LOCK_CONTENTION_IN_JVM")` |
| I3 | 回退未校验快照内容与 `preVersion.sha256()` 一致，可能恢复错版本 | `rollbackActive` 复核 `snapshotMatchesPreVersion`，不一致返回 `SNAPSHOT_MISMATCH` 且状态落 `SNAPSHOT_EXPIRED`（`tamperedSnapshotIsRejected`） |
| I4 | `ROLLBACK_*` 记录可被显式 `changeIds` 回退 → 撤销上一次恢复 | 自动与显式两条路径都拒，返回 `INELIGIBLE_ROLLBACK_ORIGINATED`（`explicitRollbackOfRollbackRecordIsRejected`） |
| I5 | `(run_id, change_seq)` 只有普通索引，且同事务内重试必然再撞（EntityManager 已 rollback-only） | V14 双轨改为 **UNIQUE** 索引；`JpaFileChangeStore.insert` 改 `TransactionTemplate`，撞唯一约束后用 `REQUIRES_NEW` 独立事务重取 `findMaxChangeSeq + 1` 重试 |
| I6 | 回退结论 `update` 无状态前置条件 → 并发回退会改写已定结论 | `updateRollbackOutcome` 的 `where` 增加 `rollback_status in ('ACTIVE','NOT_APPLICABLE')` |
| I7 | `git status` / `rev-list` 读不到状态时按「干净」处理（fail-open） | 新增 `runOrThrow`，非零退出或 IO 异常一律抛 `IllegalStateException`（fail-closed）；`isGitRepository` 改 `"true".equals(...)` |
| I8 | 会话版本桶无界增长 | `DefaultFileVersionTracker` 改 `BoundedSessionMap`（静态嵌套、按访问序淘汰、`DEFAULT_MAX_SESSIONS = 512`）+ 新增 3 参构造器 |
| I9 | 快照目录从不清理 | `FileSnapshotManager` 新增 `pruneExpired()`（按 7 天保留期删过期快照）与 `maybePrune()`（1 小时节流），`capture` 入口触发 |
| I10 | 落盘丢失 POSIX 权限（可执行位被抹掉） | `writeCooperative` 成功后 `copyPosixPermissions` 保留原权限 |
| I11 | 死配置 `sableos.filechange.approval-required-tools`（与 022 重复且无人读）+ `enabled` 不是真开关 | 删除该配置与 `FileChangePolicy.requiresApproval()`；新增 `FileTools.protectionEnabled()`，关闭时退回 `legacyWrite` 且不记版本 |
| I12 | `MultiEditResult` 直接暴露内部 `int[]`（`EI_EXPOSE_REP` / `EI_EXPOSE_REP2`） | 紧凑构造器与 `counts()` 两侧都 `clone()` |

#### 建议（3 条：1 条采纳、2 条保留并写明理由）

| # | 建议 | 处置 |
| --- | --- | --- |
| S1 | `FileChangeApiController.rollback` 的 javadoc 与实际「恒 200、只有鉴权 / 404 / 400 才是错误状态」不符 | 采纳，已改 javadoc |
| S2 | `TaskWorkspaceApiController` 先 `get` 再 `cleanup` 存在 TOCTOU | **保留**：`cleanup` 内部会重新校验引用与脏改动，前置 `get` 只用于 404 与鉴权，不构成放行路径 |
| S3 | `TaskWorkspaceView` 回显服务器绝对 `rootPath` | **保留**：管理端需要用绝对路径定位任务目录，且该端点已受 018 身份 + 属主 / 管理员授权约束 |

#### 整改后门禁

`mvn -B spotless:apply` → `mvn -B clean verify -Dowasp.skip=true`：**BUILD SUCCESS**，10 个模块全绿，**1125 项测试**（0 失败 / 0 错误 / 0 跳过），Spotless / Checkstyle / PMD / SpotBugs+findsecbugs 全部 `BugInstance size is 0`。整改涉及的硬约定已同步进 `AGENTS.md` §10.C「文件保护与任务工作区（025）」（15 条）。
