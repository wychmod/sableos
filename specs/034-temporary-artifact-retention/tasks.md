# Tasks — 临时产物保留与清理（034-temporary-artifact-retention）

**Status**: 全部完成

> **本文件是追溯性补录**：034 的实现先于 `tasks.md` 落地（代码在 `034-temporary-artifact-retention` 分支上完成，与文档同批提交）。
> 按 [AGENTS.md](../../AGENTS.md) 第 8 章第 7 条与 [ROADMAP](../ROADMAP-018-034.md)「单项交付检查」第 4 步，验收前必须能判断「这节到底做完没有」，
> 故按 [plan.md](./plan.md) 的模块清单与 [contracts](./contracts/) 逐条补勾，并在每条注明实现落点；2026-12-07 验收阶段补的自动化用例单列在第 5 节。

## 1. 开工与依赖（H0）

- [x] T001 核对前置规格与实际依赖：017 会话身份（`Principal` / 软归档）、018 `AccessAuthorizer.requireAdmin` 与运行终态、019 `ToolResultRefStore`、025 `SnapshotArtifactRegistry`、030 试跑报告；确认**新增 Flyway V20**（V1–V19 已发布，双轨同时交付）。
  - **落点**：`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V20__temporary_artifacts.sql`。

## 2. US1 — 查看可清理的临时产物（P1，FR-001 / FR-002）

- [x] T002 [US1] core 新增类别与策略值对象：`ArtifactCategory`（`configKey` + `managedRelativeRoot`，未知值 400）、`ArtifactRetentionPolicy`（`effectiveExpiresAt = max(publishedAt + TTL, retainUntil)`、`evaluate()` 短路顺序固定）、`ArtifactEligibility`、`ArtifactReasonCodes`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/ArtifactCategory.java`、`ArtifactRetentionPolicy.java`、`ArtifactEligibility.java`、`ArtifactReasonCodes.java`。
- [x] T003 [US1] core 新增只读预览协议：`ArtifactPreviewQuery`（category / limit 1–100 / cursor）、`ArtifactCursor`（Base64 `v1|CATEGORY|epochMilli|artifactId`，跨类别或非法一律 `IllegalArgumentException` → 400）、`ArtifactPreviewItem` / `ArtifactPreview`（含 `estimatedReleasableBytes`）。
  - **落点**：同目录 `ArtifactPreviewQuery.java`、`ArtifactCursor.java`、`ArtifactPreviewItem.java`、`ArtifactPreview.java`。
- [x] T004 [US1] storage 落地四表与查询：`temporary_artifacts`（唯一 `(workspace_key, category, storage_key)`）、`artifact_protected_references`、`artifact_cleanup_runs`、`artifact_cleanup_items`；keyset 分页 `(published_at DESC, artifact_id DESC)`、批量引用计数、`bumpVersion` / `extendRetention`。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/artifact/`（`TemporaryArtifactEntity` / `TemporaryArtifactRepository` / `ArtifactProtectedReferenceEntity` / `ArtifactProtectedReferenceRepository` / `JpaArtifactStore.java`）。
- [x] T005 [US1] web 交付 `GET /api/v1/artifacts/cleanup/preview`：`requireAdmin`（401/403）、未知 `category` 与失效游标 400、统一 `ApiResponse<T>` 信封、预览零删除。
  - **落点**：`sableos-web/src/main/java/com/sableos/web/api/ArtifactCleanupApiController.java`、`sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java`（新增 404 / 409 映射）。
- [x] T006 [US1] boot 装配三类保留期与工作区键：`sableos.artifacts.retention.{tool-result-cache,task-snapshot,preflight-artifact}`（默认 7d / 30d / 7d，构造期校验正时长）、`sableos.artifacts.workspace-key`。
  - **落点**：`sableos-boot/src/main/java/com/sableos/boot/artifact/ArtifactRetentionProperties.java`、`sableos-boot/src/main/resources/application.yaml`。

## 3. US2 — 在不影响活跃运行的前提下清理（P2，FR-003 ~ FR-006）

- [x] T007 [US2] core 新增登记与读取端口：`TemporaryArtifactRegistry`（`publish` / `protect` / `release`）、`TemporaryArtifact`（状态 × 对象状态 → `ArtifactAvailability`）、`ArtifactAcquisition` / `ArtifactLease`（`ReleaseOnCloseLease` 关闭即释放引用）、`ArtifactContentReader`；`DefaultTemporaryArtifactRegistry` 先 `fileStore.inspect` 采指纹再 `store.insert`，登记失败抛 `ArtifactStorageException`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/`（`TemporaryArtifactRegistry.java`、`TemporaryArtifact.java`、`DefaultTemporaryArtifactRegistry.java`、`ArtifactLease.java`、`ArtifactContentReader.java`）。
- [x] T008 [US2] core 新增清理编排：`ArtifactCleanupService`（`preview` / `submit` / `getRun`）与 `DefaultArtifactCleanupServiceImpl`——受理批次前做幂等键正则与选择摘要比对（同键改选 409），执行时 `gate.beforeClaim` → 事务内 `claim` 复核 → `gate.beforePhysicalDelete` → 事务外 `fileStore.delete` → `gate.afterPhysicalDelete` → 短事务 `settle`；`execute` 内 `PrincipalContext.open` + `TraceContext.openRoot`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/ArtifactCleanupService.java`、`DefaultArtifactCleanupServiceImpl.java`、`CleanupSelection.java`、`CleanupSubmitResult.java`。
- [x] T009 [US2] core 交付逐项流水与聚合：`CleanupItemState`（`PENDING` / `CLAIMED` / `DELETED` / `ALREADY_ABSENT` / `RETAINED` / `FAILED`）、`CleanupRunStatus`（`QUEUED` / `RUNNING` / `COMPLETED` / `PARTIAL_FAILED` / `FAILED`）、`CleanupItem` / `CleanupRun`（`of(...)` 按逐项重算聚合，避免批次行与逐项不一致）。
  - **落点**：同目录 `CleanupItemState.java`、`CleanupRunStatus.java`、`CleanupItem.java`、`CleanupRun.java`。
- [x] T010 [US2] 资格与引用互斥：`ArtifactStore.claim` 用登记行 `version` 条件更新（`version + status in ('ACTIVE','FAILED') + object_state='PRESENT'`），`protect` 走同一 CAS 循环；`CLEANUP_IN_PROGRESS` 时拒绝新引用且**不落**保护行；SQLite `transaction_mode=IMMEDIATE`，PostgreSQL 用条件更新行锁。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/artifact/JpaArtifactStore.java`、`TemporaryArtifactRepository.java`、`application.yaml`（`transaction_mode=IMMEDIATE`）。
- [x] T011 [US2] tool 新增受管文件适配器：类别受管根 → `toRealPath` + `isRegularFile(NOFOLLOW_LINKS)` → 根内 → size + sha256 匹配，并过 `Sandbox.enforce(new SandboxAction(FILE_WRITE, path))`；`sandbox == null` fail-closed；删除结果区分 `DELETED` / `ALREADY_ABSENT` / `FAILED` 并带固定原因码。
  - **落点**：`sableos-tool/src/main/java/com/sableos/tool/artifact/ManagedArtifactStorage.java`。
- [x] T012 [US2] web 交付批次端点：`POST /api/v1/artifacts/cleanup-runs`（`Idempotency-Key` 必需、请求体只取 `artifactIds`、202 新建 / 200 重放 + `Location`）、`GET /api/v1/artifacts/cleanup-runs/{cleanupRunId}`（缺失 404）；越权 401/403。
  - **落点**：`sableos-web/src/main/java/com/sableos/web/api/ArtifactCleanupApiController.java`。
- [x] T013 [US2] 019 生产端接线：`CreateToolResultRefCommand` 增 `storageKind` / `artifactId`（保留 10/11 参兼容构造），`JpaToolResultRefStore` 在 `ARTIFACT_CACHE` 时不写 `cachedContent` 而写 `artifactId`；`resolveOriginal` 仅在产物 `AVAILABLE` 时按 `ReferenceKind.READ` 读外置缓存，否则返回 `FALLBACK_RAW_RECORD`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/prompt/ToolResultRefStore.java`、`sableos-storage/src/main/java/com/sableos/storage/prompt/JpaToolResultRefStore.java`、`sableos-boot/src/main/java/com/sableos/boot/prompt/ContextBudgetConfiguration.java`。
- [x] T014 [US2] 025 生产端接线：`RegistrySnapshotArtifactRegistry` 实现 025 窄端口（`register` → `TASK_SNAPSHOT`、`acquire` / `release` → `ReferenceKind.ROLLBACK`）；登记失败只告警并返回 025 自己的 ID，**绝不阻断文件提交**；快照根与 `FileChangeConfiguration` 同口径。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/RegistrySnapshotArtifactRegistry.java`、`sableos-boot/src/main/java/com/sableos/boot/artifact/ArtifactRetentionConfiguration.java`。
- [x] T015 [US2] 启动对账与派生状态回调：`reconcileOnStartup()` 把中断批次逐项补成 `RETAINED` + `RESTART_INTERRUPTED`，对遗留 `CLAIMING_DELETE` 按指纹补记 `ABSENT` / `INTACT` / `UNKNOWN`；`ArtifactDerivedStateListener` 在 019 缓存确认消失时置过期标记（`ObjectProvider` 打断构造环）；boot 用 `ApplicationRunner` 在对外服务前执行。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/ArtifactDerivedStateListener.java`、`ArtifactSourceRunLookup.java`（`PROTECT_ALL` fail-closed）、`sableos-boot/src/main/java/com/sableos/boot/artifact/ArtifactRetentionConfiguration.java`。

## 4. 装配与边界

- [x] T016 全局不变量：清理只访问已登记且通过受管根核实的路径（未登记文件、范围外同名文件零删除）；活跃运行（`ACCEPTED` / `RUNNING` / `WAITING_INPUT`，未知运行一律视为活跃）与保护引用一律 `RETAINED`；`PROTECT_ALL` 在无 `RunStore` 时兜底。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/artifact/ArtifactRetentionPolicy.java`、`DefaultArtifactCleanupServiceImpl.java`、`ManagedArtifactStorage.java`。
- [x] T017 架构红线：`com.sableos.core.artifact` 只依赖 core 既有端口与 JDK 并发原语；`sableos-tool` 单模块不拆；零新增第三方依赖；禁用 Spring AI 自动 tool 执行；未用 `synchronized` 包裹阻塞 I/O。
  - **证据**：`ArchitectureTest` 通过；`mvn -B clean verify` 全绿。

## 5. 验收补齐（2026-12-07）

> 四个必验用例在实现阶段即写自动化覆盖，验收核对后按 [quickstart.md](./quickstart.md) 的「拟实现方法名」落位。

- [x] T018 [US1] TC-034-01 分类保留与只读预览：四类样本（已到期 / 未到期 / 正引用 / 单件保留）加刚到到期时刻与活跃来源运行，断言状态、到期解释、逻辑字节估计、分页、越权 401/403 与预览零删除。
  - **落点**：`sableos-boot/src/test/java/com/sableos/boot/artifact/ArtifactRetentionIT.java#previewsCategoriesWithoutSideEffects`。
- [x] T019 [US1] 保留策略与游标的纯单测：到期边界、`max(publishedAt + TTL, retainUntil)` 只向后推、关闭保护引用后可清、跨类别游标拒绝。
  - **落点**：`sableos-core/src/test/java/com/sableos/core/artifact/ArtifactRetentionPolicyTest.java`、`ArtifactCursorTest.java`。
- [x] T020 [US2] TC-034-02 预览后竞态与范围：预览后新增回退引用、活跃运行、延长保留期，并发相同键与不同键重复提交；断言受保护与延长项保留、范围外同名文件零变化、幂等重放无额外副作用。
  - **落点**：同 `ArtifactRetentionIT#rechecksProtectionAndScopeAtClaim`。
- [x] T021 [US2] TC-034-03 部分失败与可追溯过期：两项到期缓存（一项注入删除故障）+ 一项受保护缓存；断言逐项 `FAILED` / `DELETED` / `RETAINED`、执行者与释放量落库、新键重试失败项、019 原授权回查与 `FALLBACK_RAW_RECORD`。
  - **落点**：同 `ArtifactRetentionIT#journalsPartialFailureAndPreservesSourceRecords`。
- [x] T022 [US2] TC-034-04 最后检查与实际删除间的竞争：门闩分别停在 `beforeClaim` 与 `beforePhysicalDelete`；断言引用先成立即保留、取得资格后拒绝新引用且无悬空保护行、注入删除失败后 `FAILED / PRESENT` 可恢复、启动对账补记缺失。
  - **落点**：同 `ArtifactRetentionIT#serializesLeaseAgainstClaimAndRecoversInterruptedDeletes`。
- [x] T023 存储层迁移与仓储往返：V20 四表存在、登记往返、存储键唯一冲突、引用与资格互斥、结算聚合、未知 ID → `ArtifactNotFoundException`、保留期只向后推。
  - **落点**：`sableos-storage/src/test/java/com/sableos/storage/artifact/ArtifactMigrationAndStoreTest.java`。
- [x] T024 PostgreSQL 分支夹具：`SABLEOS_TEST_POSTGRES_URL` 存在时另跑同一组断言，本地无实库时 `@EnabledIfEnvironmentVariable` 跳过。
  - **落点**：`sableos-boot/src/test/java/com/sableos/boot/artifact/ArtifactRetentionPostgresIT.java`。
