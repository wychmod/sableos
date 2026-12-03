# 快速验证 · 临时产物保留与清理

下列操作在实施完成后执行。当前阶段提供设计、夹具约定与验证命令。

## 准备

- 从仓库根以 JDK 21 和 Maven 启动测试，将 `sableos.root` 指向每次新建的临时工作区。配置 018 已认证全工作区管理员、普通用户及对照的工作区外对象，使用专用受管目录和测试数据库。
- 夹具通过 019、025、030 生产端发布三种派生文件。按 [配置与管理 API](contracts/cleanup-admin-api.md) 给三类分配互异的 TTL，注入固定时钟。准备原始会话、正式通知、LLM 与 Tool 审计，以及试跑基础报告作为保留对照。
- 首轮执行 SQLite 档。PostgreSQL 夹具通过 `SABLEOS_TEST_POSTGRES_URL`、`SABLEOS_TEST_POSTGRES_USER`、`SABLEOS_TEST_POSTGRES_PASSWORD` 接入仅用于本次验收的空数据库，使用相同的存储端、门闩与断言另跑一次。

```powershell
mvn -B clean verify
mvn -B -pl sableos-boot -am "-DexcludedGroups=" "-Dgroups=integration" "-Dtest=ArtifactRetentionIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -B -pl sableos-boot -am "-DexcludedGroups=" "-Dgroups=integration" "-Dtest=ArtifactRetentionPostgresIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

核对实际运行的 Surefire XML `tests`、`failures`、`errors` 和 `skipped` 数值。前序集成用例按其各自规格命令执行。

## TC-034-01 · 分类保留与只读预览

拟实现方法 `previewsCategoriesWithoutSideEffects`。在每类登记至少一项到期、未到期、正引用、单件保留的样本，另加一项刚到到期时刻和一项活跃来源运行。以管理员调用预览，依次核对状态、比较时刻、保护原因、分页范围、逻辑字节估计、活跃运行 ID 与保护引用计数。以普通用户和未认证身份各查一次，分别断言 `403` 和 `401`。前后对比所有文件计数、指纹、资格、流水行及删除调用次数，删除为零。

## TC-034-02 · 预览后竞态与范围

拟实现方法 `rechecksProtectionAndScopeAtClaim`。预览结束后持久化某个快照的回退引用、登记某个缓存的活跃会话使用，延长另一项保留期至未来，并在受管目录外放同名样本。并发提交相同选择和幂等键，再用不同键同时选同一已到期对象。受保护及延长项文件保持，逐项记录原因。范围外同名文件与未登记文件未触及。核对物理删除次数、相同键复用，以及跨批次对同一对象的结果与释放量一致。补测目录变更、沙箱被撤销或附加路径字段时零删除。

## TC-034-03 · 部分失败及可追溯过期

拟实现方法 `journalsPartialFailureAndPreservesSourceRecords`。批次包含两项到期工具结果派生文件和一项受保护缓存。注入一项删除错误且原文件完整，另一项成功。断言逐项 `FAILED`、`DELETED`、`RETAINED`，有执行者、范围、时刻、原因和实际逻辑释放量。用新键重试失败项并核对幂等结论。通过 019 原授权读取裁剪前结果及 `FALLBACK_RAW_RECORD` 状态。核对软归档会话、正式通知和两类审计仍能按原入口查询。再分别清理允许过期的快照和试跑附件，回退查询显示 `SNAPSHOT_EXPIRED`，附件显示 `EXPIRED`，变更历史与 V18 基础报告和关联审计可查。

## TC-034-04 · 最后检查与实际删除间的竞争

拟实现方法 `serializesLeaseAgainstClaimAndRecoversInterruptedDeletes`。用独立连接和门闩固定两次时序，不依赖睡眠：

1. 清理在取得登记写资格前等待。回退先提交保护引用并确认成功，再放行清理。断言清理返回受保护、文件原样存在、释放量为零。
2. 清理提交 `CLAIMING_DELETE` 后停在物理删除前。并发发起读与回退，断言返回清理中且无保护行、无文件读取。注入明确未删除的错误后核对 `FAILED / PRESENT` 可恢复使用，释放引用后用新键重试。
3. 附加停点在物理删除完成后、终态事务前。用确定退出的旧实例证明触发启动恢复，核对只补记缺失与追溯信息，重启后的清理不重复物理操作。再模拟无法证明完整或缺失的结果，核对 `FAILED / UNKNOWN` 拒绝新引用。恢复安全核查后再试。

## 证据与完成门槛

- H0–H2 关联批准的规格及计划，保留 017 软归档、019 原始工具返回、025 回退和 030 报告的回归结果。
- H3–H4 用锁定的 SQLite 和 PostgreSQL 核验事务顺序，在目标系统验证目录句柄或专用目录能力。核对无法确认路径归属时的拒绝以及凭据、正式记录与业务权限边界。
- H5–H6 将 4 条用例的测试方法、命令、数据库档、运行报告、同提交的 CI 和 OWASP 检查，以及必要人工复验证据录入 `acceptance-report.md`。计划阶段维持待实现。
