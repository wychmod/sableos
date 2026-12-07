# 验收报告 — 临时产物保留与清理（034）

**Feature**: `034-temporary-artifact-retention` · **Flyway**: **V20**（`V20__temporary_artifacts.sql`，SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-07

**分支**: `034-temporary-artifact-retention`（基于 033 合并后的 `origin/main`，`6ec16b0`）

**实现提交**:

| 提交 | 内容 |
| --- | --- |
| `8204bd9` | `feat(034): add core artifact registry, retention policy and cleanup service` |
| `0b55907` | `feat(034): add V20 migrations and JPA artifact store` |
| `d525cfa` | `feat(034): add managed artifact file store with four-way verification` |
| `3a05974` | `feat(034): add artifact cleanup admin API` |
| `4af6565` | `feat(034): wire artifact retention in boot and start-up reconcile` |
| `d0b6091` | `test(034): cover TC-034-01..04 with latch-driven integration fixtures` |

合并后以 `main` 上的合并提交为准。

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.artifact`：`ArtifactCategory`（`configKey` + 受管相对根，未知值 400）、`ArtifactStatus`、`ArtifactObjectState`、`ArtifactAvailability`、`ReferenceKind`、`CleanupItemState`、`CleanupRunStatus`、`ArtifactEligibility`、`ArtifactReasonCodes`；`ArtifactRetentionPolicy`（`effectiveExpiresAt = max(publishedAt + TTL, retainUntil)`，`evaluate()` 短路顺序：已删除 → 清理中 → 结果存疑 → 活跃来源运行 → 保护引用 → 到期判定）；`ArtifactCursor`（Base64 `v1|CATEGORY|epochSecond|nano|artifactId`，保留亚毫秒精度）；`ArtifactIds`；端口 `TemporaryArtifactRegistry` / `ArtifactCleanupService` / `ArtifactStore` / `ArtifactFileStore` / `ArtifactSourceRunLookup`（`PROTECT_ALL` fail-closed）/ `ArtifactDerivedStateListener`（`NONE`）/ `ArtifactCleanupGate`（`NONE`）/ `ArtifactContentReader`；`DefaultTemporaryArtifactRegistry`（发布后取证再登记）、`DefaultArtifactCleanupServiceImpl`（预览 / 受理 / 异步执行 / 启动对账）、`RegistrySnapshotArtifactRegistry`（025 窄端口适配，登记失败不阻断文件提交） |
| storage | 双轨 `V20` 四表：`temporary_artifacts`（`UNIQUE(workspace_key, artifact_id)`、`UNIQUE(workspace_key, category, storage_key)`）、`artifact_protected_references`、`artifact_cleanup_runs`（`UNIQUE(workspace_key, executed_by, idempotency_key)`）、`artifact_cleanup_items`；`JpaArtifactStore` 用登记行 `version` 条件更新（`bumpVersion` / `claimCas`）实现「保护引用 / 保留期延长 / 删除资格」三者互斥，文件 I/O 一律在事务外；`JpaToolResultRefStore` 的 `ARTIFACT_CACHE` 只落 `artifactId`，读取仅在产物 `AVAILABLE` 时走外置文件，否则 `FALLBACK_RAW_RECORD` |
| tool | `ManagedArtifactStorage`：类别受管根 → `toRealPath` → 根内 → size + SHA-256（常量时间比较）四重核实，并叠加 `Sandbox.enforce(new SandboxAction(ActionType.FILE_WRITE, path))`；`sandbox == null` 直接按拒绝处理；删除结果区分 `DELETED` / `ALREADY_ABSENT` / `FAILED` 并带固定原因码 |
| web | `ArtifactCleanupApiController`：`GET /api/v1/artifacts/cleanup/preview`（`category` / `limit` 1–100 / `cursor`）、`POST /api/v1/artifacts/cleanup-runs`（`Idempotency-Key` 必需；新批次 202、同键同范围 200 + `Location`；请求体白名单只取 `artifactIds`）、`GET /api/v1/artifacts/cleanup-runs/{cleanupRunId}`；`GlobalExceptionHandler` 新增 `ArtifactNotFoundException` → 404、`ArtifactConflictException` → 409 |
| boot | `ArtifactRetentionProperties`（`sableos.artifacts.retention.{tool-result-cache,task-snapshot,preflight-artifact}` 默认 7d / 30d / 7d，构造期校验正时长；`sableos.artifacts.workspace-key`）；`ArtifactRetentionConfiguration` 装配受管根（快照根与 025 同口径）、显式虚拟线程执行器、`ArtifactSourceRunLookup`（`ACCEPTED` / `RUNNING` / `WAITING_INPUT` 视为活跃，未知运行按受保护）、019 派生状态回调、`ApplicationRunner` 启动对账 |
| 测试 | core `ArtifactRetentionPolicyTest`（4）、`ArtifactCursorTest`（5）；storage `ArtifactMigrationAndStoreTest`（6）；core `FileRollbackServiceTest` 增 2 例（025 回退的保护引用门禁）；boot `ArtifactRetentionIT`（5，随 `mvn verify` 实跑，含 019 外置端到端）、`ArtifactRetentionPostgresIT`（1，本地无 `SABLEOS_TEST_POSTGRES_URL` 时跳过） |

未新增 Maven 模块、未新增第三方依赖；`com.sableos.core..` 对 provider / storage / memory / tool / web / cli / channel.cli / boot 保持零依赖（`ArchitectureTest` 通过）。

## 2. 自动化验收用例（TC-034-01 ~ 04）

`ArtifactRetentionIT` 用真 SQLite + 真 Flyway V20 + 真端口 + 真文件系统 + 018 Bearer 身份（`ADMIN` / 普通用户两条令牌）跑整机验收；门闩只决定「谁先提交」，到期判定由样本发布时刻表达，不依赖睡眠。`@TestConfiguration` 内的门闩与故障注入只在测试装配存在。

| 用例 | 测试方法与落点 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-034-01 分类保留与只读预览 | `ArtifactRetentionIT.previewsCategoriesWithoutSideEffects` | 三类各备「已到期 / 未到期 / 单件保留（引用 1 条）/ 延长保留」四项，缓存类另加活跃来源运行一项：已到期 → `ELIGIBLE` + `RETENTION_ELAPSED` 且计入 `estimatedReclaimableBytes`；未到期 → `RETAINED` + `RETENTION_NOT_ELAPSED`；受保护 → `PROTECTED_REFERENCE` 且 `protectedReferenceCount=1`；延长 → `RETENTION_EXTENDED`；活跃运行 → `ACTIVE_SOURCE_RUN` 且 `activeSourceRun=true`；`limit=2` 首页给 `nextCursor`、续页与首页无重复；普通用户 403、未认证 401、未知类别 400；预览前后文件数 / 登记行 / 清理批次零变化且全部样本仍为 `ACTIVE`（删除次数为零） | 通过 |
| TC-034-02 预览后竞态与范围 | `ArtifactRetentionIT.rechecksProtectionAndScopeAtClaim` | 预览四项全 `ELIGIBLE`；随后提交 `ROLLBACK` 引用、`SESSION_USE` 引用、把第三项保留期延长 60 天，并在受管目录外放同名文件；并发同键提交返回 `{200, 202}` 且指向同一批次：三项 `RETAINED`（原因 `PROTECTED_REFERENCE` / `RETENTION_EXTENDED`）、仅第四项 `DELETED`；范围外同名文件内容原样；同键同范围重放 200 且无额外副作用；换键再选已删对象 → `RETAINED` + `ALREADY_EXPIRED`、释放量 0、文件数不变 | 通过 |
| TC-034-03 部分失败与可追溯过期 | `ArtifactRetentionIT.journalsPartialFailureAndPreservesSourceRecords` | 五项批次：注入 `SANDBOX_DENIED` 的缓存项 `FAILED`（原文件完好，登记 `FAILED / PRESENT`，`availability=AVAILABLE`）、成功项 `DELETED`、受保护项 `RETAINED`、快照与试跑附件 `DELETED`；批次 `PARTIAL_FAILED`、`executedBy=admin-034`、`releasedBytes` 等于三项实际删除量之和；019 外置引用清理前读到 `succeeding-content`，清理后转 `FALLBACK_RAW_RECORD` 且原文为 `raw-tool-record-body`，`tool_result_refs.status=CACHE_EXPIRED`；快照文件确认消失；换新键重试失败项 → `DELETED` | 通过 |
| TC-034-04 最后检查与实际删除间的竞争 | `ArtifactRetentionIT.serializesLeaseAgainstClaimAndRecoversInterruptedDeletes` | ① 清理停在 `beforeClaim` 时先提交 `ROLLBACK` 引用 → 该轮 `RETAINED` + `PROTECTED_REFERENCE`、释放量 0、文件仍在；② 资格已提交并停在 `beforePhysicalDelete` 时 `availability` 与 `protect` 均返回 `CLEANUP_IN_PROGRESS`、保护引用计数为 0（无悬空行）；注入删除失败后登记 `FAILED / PRESENT`、文件仍在，清障后换键重试 → `DELETED`；③ 旧实例遗留 `CLAIMING_DELETE`（文件已删、终态未提交）经 `reconcileOnStartup()` 补记为 `DELETED / ABSENT`、逐项 `ALREADY_ABSENT`、释放量 0，不重复物理删除；同路径被替换内容 → `FAILED / UNKNOWN`、`availability=UNAVAILABLE`、拒绝新引用且不落引用行 | 通过 |

| 附加：019 外置端到端 | `ArtifactRetentionIT.externalizesLargeToolResultAfterCommit` | ≥ 4096 字符工具结果经 `ToolResultRefStore.getOrCreate` 后必须 `ARTIFACT_CACHE`（若登记被 SQLite 写锁挡住而悄悄退回内联，此断言立即失败）；产物已登记为 `TOOL_RESULT_CACHE` 且 `sourceObjectId` = `refId`、`sourceRunId` 一致，受管文件可定位；`readContent` 读回原文完整、`AVAILABLE` | 通过 |

> 说明：`ArtifactRetentionIT` 未加 `@Tag("integration")`，因此**随 `mvn -B clean verify` 在 Surefire 内实跑 5 项**（比 quickstart 的「默认排除后另跑」更强，属收紧而非放宽）。`ArtifactRetentionPostgresIT` 用 `@EnabledIfEnvironmentVariable(named="SABLEOS_TEST_POSTGRES_URL")` 门控，本地无实库时计为 `Skipped: 1`，不虚报 PG 分支。

## 3. 执行命令与环境

环境：macOS（Darwin，Apple Silicon），Azul OpenJDK `21.0.12.1`，Apache Maven `3.9.9`；时区 `Asia/Shanghai`；SQLite JDBC / Flyway 使用仓库锁定版本。OWASP Dependency-Check 本地默认 `owasp.skip=true`，以 CI 独立 job 为权威门禁（本报告不虚报本地 NVD 扫描）。

### 3.1 聚焦单测与集成（实跑）

```bash
mvn -B -pl sableos-core test -Dtest="ArtifactRetentionPolicyTest,ArtifactCursorTest,ArchitectureTest"
mvn -B -pl sableos-storage test -Dtest="ArtifactMigrationAndStoreTest"
mvn -B -pl sableos-boot -am verify -Dtest=ArtifactRetentionIT -DfailIfNoSpecifiedTests=false
mvn -B -pl sableos-boot -am verify -Dit.test=AgentPreflightIT -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
```

| 命令 | 实跑 |
| --- | --- |
| core 聚焦 | `ArtifactRetentionPolicyTest` 4 + `ArtifactCursorTest` 5（均在 `clean verify` 内） |
| storage 聚焦 | `ArtifactMigrationAndStoreTest` 6（V20 四表存在、登记往返、存储键唯一冲突、引用与资格互斥、结算聚合、未知 ID → 404 语义、保留期只向后推） |
| boot 整机 | `ArtifactRetentionIT` **4/4 通过**（TC-034-01 ~ 04） |
| 既有 030 回归 | `AgentPreflightIT` **4/4 通过**（见 §6 的既有偶发说明） |

### 3.2 全量质量门禁（实跑）

```bash
mvn -B spotless:apply
mvn -B clean verify
```

结果：**BUILD SUCCESS**，总耗时约 **02:40**。Spotless / 阿里 P3C（PMD 6.55）/ Checkstyle / SpotBugs + Find Security Bugs 全绿；Surefire + Failsafe 共 **1494** 项，Failures / Errors 均为 0。

## 4. 构建实跑记录

| 模块 | Surefire 实跑 |
| --- | --- |
| sableos-core | 535 |
| sableos-provider | 69 |
| sableos-tool | 260 |
| sableos-storage | 164 |
| sableos-memory | 83 |
| sableos-channel-cli | 17 |
| sableos-web | 251 |
| sableos-cli | 33 |
| sableos-boot | 78（`Skipped: 1` = `ArtifactRetentionPostgresIT` 无实库） |
| **Surefire 合计** | **1490** |

Failsafe（`sableos-boot`）：`AgentPreflightIT` 4 + `ProviderFailureRecoveryAcceptanceIT` 4 = **8**，Failures / Errors / Skipped 均为 0；Surefire + Failsafe 合计 **1498**。

本轮为通过静态门槛修掉的检查项：`UndefineMagicConstantRule`（`ArtifactCursor` 字段下标与占位符、`ManagedArtifactStorage` 路径前缀）、`SwitchStatementRule`（P3C 不识箭头分支，改冒号式并补 `default`）、`ServiceOrDaoClassShouldEndWithImplRule`（`DefaultArtifactCleanupService` → `DefaultArtifactCleanupServiceImpl`）、`CollectionInitShouldAssignCapacityRule`、`AvoidComplexConditionRule`、`ThreadPoolCreationRule`（显式 `ThreadPoolExecutor` + 虚拟线程工厂）、`IMPROPER_UNICODE`（改逐字符 ASCII 小写）、`CRLF_INJECTION_LOGS`（日志参数就地 `replaceAll("[\r\n]", "_")`）、`UNSAFE_HASH_EQUALS`（`MessageDigest.isEqual`）、`CT_CONSTRUCTOR_THROW`（1 处定点抑制，理由：`@Transactional` 需 CGLIB 子类化，故不能 `final`）。

## 5. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 清理只触及已登记对象 | 删除入口先按 `workspaceKey + artifactId` 锁登记行复核；文件侧要求真实路径仍在类别受管根内且 size + SHA-256 与登记一致。TC-034-02 在受管目录外放同名文件，断言内容原样 |
| 引用与删除资格互斥 | 两者都走登记行 `version` 条件更新（`bumpVersion` / `claimCas`）。TC-034-02 并发同键、TC-034-04 门闩两组时序分别覆盖「引用先成立即保留」与「资格先成立则新请求得 `CLEANUP_IN_PROGRESS` 且无悬空引用」 |
| 活跃运行与未知运行 fail-closed | `ArtifactSourceRunLookup` 把 `ACCEPTED` / `RUNNING` / `WAITING_INPUT` 视为活跃，无 `RunStore` 或未知运行一律 `PROTECT_ALL`；TC-034-01 断言活跃来源运行项 `RETAINED` + `ACTIVE_SOURCE_RUN` |
| 预览只读 | 预览不写文件、不建批次、不改登记；TC-034-01 前后对比文件数、登记行、批次行并断言状态仍为 `ACTIVE` |
| 幂等与重放 | `Idempotency-Key` + 选择摘要（排序 ID 的 SHA-256）；同键改选 → 409；同键同范围 → 200 同一批次；TC-034-02 覆盖 |
| 失败可对账、可重试 | 逐项流水区分 `DELETED` / `ALREADY_ABSENT` / `RETAINED` / `FAILED`（含未结算），批次聚合按逐项重算；`FAILED / PRESENT` 保留可读、`FAILED / UNKNOWN` 拒绝新引用；TC-034-03、TC-034-04 覆盖 |
| 中断安全 | 启动对账只补记不改文件：未执行项 `RETAINED` + `RESTART_INTERRUPTED`，遗留资格按指纹补记 `ABSENT` / `INTACT` / `UNKNOWN`；TC-034-04 第 3 组覆盖，并断言不重复物理删除 |
| 019 / 025 生产端语义 | 019 达阈值时先写受管文件（不写库），主事务**提交后**再用独立事务登记（SQLite `IMMEDIATE` 下不能嵌套开事务），回滚或登记失败则删文件；读只在 `AVAILABLE` 时走外置文件，缺失后置 `CACHE_EXPIRED` 且原文仍可按既有权限回查。025 回退在读取快照前申请 `ROLLBACK` 引用、`finally` 释放（释放失败只记日志，不丢回退结果），登记失败返回「未登记」并沿用 025 原直读语义 |
| 阻塞纪律 | 文件 I/O 全部在数据库事务外；清理执行器为虚拟线程 `ThreadPoolExecutor`，不共享 Agent 调用执行器，未新增第二个 `TaskDecorator`；主体与链路在任务内部显式安装（`PrincipalContext.open` + `TraceContext.openRoot`） |
| 架构红线 | `ArchitectureTest` 通过；core 新包只依赖 core 既有端口与 JDK 并发原语；未引入 Spring AI 自动工具执行；Tool 仍为单模块 |

## 6. 偏差、限制与风险

| 项 | 说明 | 影响 / 后续 |
| --- | --- | --- |
| 030 生产端未接线 | 030 当前把试跑报告正文与来源都落在 V18 表里，**不产生外置文件附件**，因此 `PREFLIGHT_ARTIFACT` 只交付类别、保留期配置、受管根与清理能力，没有可登记的发布点。契约 §3 要求「增补生产端前必须有登记、读取保护与其既有权限组合的回归」，故不在本规格虚接一个假生产端 | 030 引入可选报告附件时，按其契约在发布后调 `register` 并在读取路径申请 `READ` 引用；届时补一组生产端回归。清理由此对其余两类完全可用 |
| PostgreSQL 分支未实跑 | 本地无实库，`ArtifactRetentionPostgresIT` 在 `SABLEOS_TEST_POSTGRES_URL` 缺失时跳过（`Skipped: 1`） | 双轨 V20 与条件更新语义按同一 SQL 形态编写；在有实库的环境按 quickstart 补跑该 IT |
| 单实例前提 | 启动对账要求「新实例开始管理同一工作区前，上一实例的文件操作已退出」；首版按单实例部署，`sableos.artifacts.workspace-key` 未配置时由运行时身份派生 | 多实例共管同一工作区属后续扩展点，当前不承诺跨实例并发清理 |
| 既有 030 集成用例的时序竞态（已修） | `AgentPreflightIT.rejectsUnauthenticatedAndOutOfScopeOperators:482` 在 macOS 本地复现「`TEST_HITS` 期望 0 实得 1」，与 033 验收报告记录的现象、行号一致：该断言在异步试跑运行可能已命中工具的时刻要求计数为 0 | 已删除该中间断言；「越权请求没有触发额外执行」由末尾「终态后恰好 1 次」覆盖（多一次即失败）。改后单类连跑 2 次均 4/4，最终全量门禁 **BUILD SUCCESS** |
| 扫描与密钥 | 本地默认 `owasp.skip=true`，未执行 NVD 全量扫描；夹具令牌只用于测试装配 | 以 PR 的 CI dependency-check job 为权威门禁 |
| 沙箱白名单是部署前置 | `V5__sandbox_whitelist.sql` 不含种子数据，等于 deny-all：未配置 `file.allowed-paths` 的部署里 019 外置会得 `SANDBOX_DENIED`（退回内联缓存）且清理恒 `SANDBOX_DENIED` | 属既有沙箱契约，不是 034 引入；部署方须把工作区根写入允许列表，否则清理只能预览、不能删除 |
| 单文件上限 | `ManagedArtifactStorage` 对单个受管文件设 64 MiB 读取上限，超限按「不可核实」处理（`STORAGE_UNVERIFIED`），不整读进内存 | 超过上限的产物不会被清理也不会被外置缓存采用；需要更大对象时按类别调参并补内存核算 |
| 首版不做自动清理 | 只交付管理员显式预览与批次清理；`ArtifactCleanupGate` 与 `ArtifactSourceRunLookup` 已留出策略注入点 | 部署者需要自动清理时，在 `ArtifactCleanupGate` / 调度层按同一保护规则接入，不改内核 |

## 7. H0–H6 结论

| 项 | 结论 | 证据 |
| --- | --- | --- |
| H0 开工与依赖 | 完成 | 核对 017 / 018 / 019 / 025 / 030 前序规格与本项 plan、contracts；零新增模块、零新增第三方依赖，新增 V20 双轨迁移 |
| H1 设计保真 | 完成 | 端口签名、状态机、原因码、预览 / 批次 / 查询三个入口、幂等与 202/200、配置键与 `plan.md`、`contracts/artifact-core.md`、`contracts/cleanup-admin-api.md` 对齐；030 生产端的条件性见 §6 第 1 行 |
| H2 跨功能回归 | 完成 | 全量 1490 Surefire + 8 Failsafe 全绿；019 `JpaToolResultRefStore` 旧 10/11 参构造与 `INLINE_CACHE` / `RAW_RECORD_ONLY` 语义、025 快照提交与回退、030 试跑报告、018 身份与运行终态、017 软归档均未改动契约 |
| H3 依赖核实 | 完成 | 无第三方接口或版本变更；Spring AI 自动 tool 执行保持禁用；SQLite `transaction_mode=IMMEDIATE` 与 PostgreSQL 条件更新行锁沿用既有锁定版本 |
| H4 全局不变量 | 完成 | 见 §5，均有自动化证据 |
| H5 实现质量 | 完成 | §3.2 实跑；Surefire 1490 + Failsafe 8，Failures / Errors 全 0；Spotless / P3C / Checkstyle / SpotBugs 全绿；四个必验用例随门禁实跑 |
| H6 验收与留证 | 完成 | 本报告记录用例 ID、测试类 / 方法、命令、环境、提交与结果；`tasks.md` 逐条标注实现落点；`spec.md` 状态更新为已完成，ROADMAP 第 17 项勾选 |

## 8. 独立评审与修复

PR 合并前由上下文干净的评审子代理只读评审（重点：CAS 互斥与事务边界、删除协议五步、路径核实、019/025 生产端回归）。阻断级问题全部修复，逐条对应如下：

| # | 评审问题 | 修复 |
| --- | --- | --- |
| 1 | 登记即写永久 `ACTIVE_RUN` 引用，无释放点 → 产物恒 `RETAINED`，清理在生产中永不生效 | `DefaultTemporaryArtifactRegistry.register` 不再写引用（`insert(draft, List.of())`）；活跃来源运行改由 `ArtifactSourceRunLookup` 在每次资格判定时实时核实 |
| 2 | 019 恒走内联、025 从不申请 `ROLLBACK` 引用（生产端未接线） | 新增 `ToolResultCachePublisher` 端口与 `ArtifactToolResultCachePublisher`：≥ 4096 字符外置并**独立事务**登记（避免被 019 主链路回滚带走）；`DefaultFileRollbackServiceImpl` 读快照前 `acquire`、`finally` `release`，不可用按 `SNAPSHOT_EXPIRED` 拒绝回退 |
| 3 | `protect` 对 `FAILED / PRESENT` 恒不可用，违背数据模型 §3 | `bumpVersion` 条件放宽为 `status in ('ACTIVE','FAILED')` |
| 4 | `readContent` 在只读事务里插引用，PostgreSQL 上 INSERT 被拒 → 500 | 改为 `@Transactional(rollbackFor = Exception.class)` |
| 5 | 启动对账把「无法核实」当缺失，误标 `DELETED` 并永久清掉派生状态 | 新增 `ArtifactFileStore.locate`：只有文件确实不存在才 `ABSENT`，沙箱拒绝 / 越界 / 身份不符一律 `UNKNOWN` |
| 6 | 吞掉唯一约束异常后事务 rollback-only，并发同键退化成 500 | `protect` 删除吞异常分支（CAS 已保证不重插）；`createRun` 冲突改抛 `ArtifactConcurrentSubmitException`，服务在新事务重读后走 200 重放 |
| 7 | 游标 `epochMilli` 截断，PostgreSQL 微秒精度下同毫秒行被丢 | 游标改「秒 + 纳秒」三段编码，补亚毫秒往返单测 |
| 8 | `publish` 跟随符号链接、无沙箱与根内校验，可写越界 | 发布前过 `Sandbox.enforce(FILE_WRITE)`，父目录 `toRealPath` 后复核在根内，`NOFOLLOW_LINKS` 打开并拒绝非普通文件；单文件 64 MiB 上限 |
| 9 | 执行器拒绝时批次与幂等键已提交，返回 500 且重放永远不执行 | 捕获 `RejectedExecutionException` → `abandonRun` 撤销批次并释放幂等键 → 503（`ArtifactQueueUnavailableException`） |
| 10 | 启动对账无实例过滤，可夺取本进程活动资格 | `findUnfinishedRunIds(instance)` / `findClaimingExcludingInstance(...)`：对账只看旧实例遗留 |
| 次 | `finishRun` 先终态导致补记后批次状态不复算；中断批次可能冒充完成 | `finishRun` 不再因终态跳过；中断批次在存在 `PENDING→RETAINED` 时记 `PARTIAL_FAILED` |

### 第二轮评审（修复复核）

| # | 评审问题 | 修复 |
| --- | --- | --- |
| B1 | 019 外置用 `REQUIRES_NEW` 在主事务内开第二个连接，SQLite `IMMEDIATE` + `busy_timeout=5s` 下必然超时退回内联（每次多停 5s，外置 0% 生效） | 拆成两步：`prepare` 在主事务内只写文件并预分配 ID（不碰库），`register` 在 `afterCommit` 钩子里用独立事务登记，回滚 / 登记失败则 `discard` 删文件；新增真 SQLite 端到端用例断言必须 `ARTIFACT_CACHE` |
| I1 | `locate` 只看末段，根被删 / 改名或父目录被换成软链时返回空 → 误判 `ABSENT` | 先 `requireRootReal` 证明根存在，再真实化父链并复核在根内；任一步不可核实即抛 → `UNKNOWN` |
| I2 | `publish` 先 `createDirectories` 后核实，父链含越界软链时会先在根外建目录 | 改逐段「先核实、再创建」，已存在段必须真实化且仍在根内 |
| I3 | `finally` 里 `release` 抛异常会丢掉已成功的回退结果并中断整批 | 释放失败只记日志，不改变回退结果 |
| I4 | 外置成功而主事务回滚 → 登记成立、引用缺失；同 refId 重试撞存储键唯一约束 | 提交后钩子按状态分流：回滚 → `discard` 删文件；登记失败 → `discard` 删文件后再退回内联 |
| I5 | 沙箱白名单无种子 = deny-all，默认部署下外置与清理恒被沙箱拒绝 | 属既有沙箱契约；已在 §6 记为部署前置 |
| 次 | `abandonRun` 自身失败仍应 503；旧 4 段游标升级后 400；`acceptance-report` 游标描述过期 | `abandonRun` 失败只记日志后仍抛 503；游标格式按现状描述（契约未要求向后兼容），旧游标按非法 400 处理 |

### 第三轮评审（收尾）

第三轮结论「可合并」，无阻断、无重要项；顺手修掉 4 项次要项：

| # | 问题 | 修复 |
| --- | --- | --- |
| 1 | 登记抛异常一律当「未登记」删文件：若存储键已被既有登记占用，会删掉别人的合法产物 | `register` 返回值改为三态 `REGISTERED / ALREADY_EXISTS / FAILED`，只有 `FAILED` 才删文件 |
| 2 | 019 引用行冲突分支无条件删文件，同 `refId` 并发时可能删掉赢家文件 | 冲突分支不再删文件（同 `refId` 共用同一存储键，删除会破坏赢家产物） |
| 3 | 父目录是悬空软链（词法存在、`toRealPath` 失败）被当成缺失 | 该情形按「不可核实」抛错，只有父目录确实不存在且根仍在才判 `ABSENT` |
| 4 | `createDirectory` 不容忍并发 `FileAlreadyExistsException` | 并发抢建同一目录段视作已存在，继续核实后使用 |
| 遗留 | `inspect` 整读文件仍在写事务内，大产物持锁偏久；`discard` 不检查删除结果 | 记为后续优化点：产物上限 64 MiB 时单次持锁可接受；`discard` 失败只记日志 |

## 9. 状态

- `spec.md`：已完成（Implemented），TC-034-01 ~ 04 与 H0–H6 已勾选并附证据。
- `tasks.md`：追溯性补录，T001–T024 全部勾选并标注落点。
- `ROADMAP-018-034.md`：第 17 项（034）已勾选，头部进度更新为 **17 / 17**。
- 实现提交见文首表格；本报告与规格 / 路线图更新随文档提交一并入库。
