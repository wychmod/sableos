# 验收报告 — CLI 非交互单次执行（033）

**Feature**: `033-cli-single-run` · **Flyway**: `无新增迁移` · **验收日期**: 2026-12-07

**分支**: `033-cli-single-run`（基于 032 合并后的 `origin/main`，`fb768121718cebef44dfdc5feed02e04c36bd6c2`）

**实现提交**:

| 提交 | 内容 |
| --- | --- |
| `3709ce0` | `feat(033): add core SingleRunService and channel cli-run` |
| `56216a8` | `feat(033): add sableos run CLI with stdout isolation and shutdown hook` |
| `1b84866` | `feat(033): wire unattended interaction and boot SingleRunService` |
| `0de8022` | `test(033): add fat-jar integration coverage for TC-033-01..03` |
| `05e51d1` | `docs(033): acceptance report and mark roadmap item complete` |
| `7ccdff7` | `fix(033): align runtime failure status/exit and unattended tool events` |

以上 SHA 为分支顶端 `7ccdff7` 时的实际历史（早前版本曾记录 rebase 前的短号，已按实际提交更正）；合并后以 `main` 上的合并提交为准。

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.run`：`SingleRunOutputFormat` / `SingleRunExitCode` / `SingleRunRequest` / `SingleRunError` / `SingleRunUsage` / `SingleRunOutput` / `UnattendedInteractionException` / `SingleRunService` / `DefaultSingleRunService`；`TraceContext.CHANNEL_CLI_RUN="cli-run"`；`RunCoordinator` 新增无人值守原因映射与 `REASON_INTERNAL_ERROR` 常量；`ToolExecutor` 在 `cli_run` 或 `sableos.interaction.unattended=true` 时对 `ask_user` / 审批工具快速失败并先落失败审计，绝不进入 `WAITING_INPUT` |
| storage | `JpaRunAuditReader` 回读缓存读写字段，使 `SingleRunUsage` 能区分 `cacheReadTokens` / `cacheWriteTokens` 的显式零与缺失。零新增表、零新增列、零新增 Flyway 迁移 |
| cli | `SableOsCli` 注册 `run`；`RunCommand` 实现阶段 A 零 Spring 校验、`--stdin` 有界读取、stdout 捕获与 `System.out -> System.err` 隔离、Banner OFF、`registerShutdownHook(false)`、`sableos.interaction.unattended=true` 注入、SIGINT/SIGTERM 有界收尾；`SingleRunOutputWriter`（text/json/jsonl，JSON 固定 12 字段、无 `NON_NULL`、JSONL 行级 flush 与唯一终态）；`SingleRunShutdownHook`（`CountDownLatch` + `AtomicBoolean` + `halt(130)`） |
| boot | `AgentConfiguration` 装配 `SingleRunService`；`ToolConfiguration` 支持 `sableos.interaction.unattended` 且保留单参 `resolveUserInteraction(boolean)`；`application.yaml` 登记 `sableos.interaction.unattended` 与 `sableos.cli.run.{default-timeout,max-timeout,shutdown-grace}`；`logback-spring.xml` 的 CONSOLE/JSON appender 增加 `${SABLEOS_LOG_TARGET:-System.out}` |
| 测试 | core `DefaultSingleRunServiceTest`（7）与 `SingleRunUsageAggregatorTest`（5）；cli `RunCommandTest`（9）、`SingleRunOutputWriterTest`（4）、`SingleRunShutdownHookTest`（4）；boot `ToolConfigurationTest`（2）与 `UserInteractionWiringTest`（3）；真实 fat JAR 无 TTY 子进程 `CliSingleRunIntegrationTest`（8，`@Tag("integration")`，覆盖 TC-033-01 ~ 03） |

未新增 Maven 模块、未新增第三方依赖、未新增 Flyway 迁移；`com.sableos.core..` 对 provider / storage / memory / tool / web / cli / channel.cli / boot 保持零依赖（`ArchitectureTest` 通过）。

## 2. 自动化验收用例（TC-033-01 ~ 03）

`CliSingleRunIntegrationTest` 使用真实 `sableos-boot/target/sableos-boot-0.1.0-SNAPSHOT.jar`、真实 Spring 运行时、真实 SQLite + 既有 V1–V19 迁移、真实 `RunCoordinator` / `ReActLoop` / `ToolExecutor` / 审计表；模型由测试进程内本地 OpenAI 兼容 SSE 桩提供，标准输入关闭（无 TTY），stdout / stderr / 退出码分别捕获并直查 SQLite。

| 用例 | 测试方法与落点 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-033-01 无终端单次运行与审计对账 | `CliSingleRunIntegrationTest.tc03301SuccessJsonAndAudit` | 退出码 0；stdout 为单个可解析 JSON 且无日志混入；`status=COMPLETED`、`runId` / `sessionId` / 32 位 `traceId` 非空、`usage.llmCallCount=2`；`runs` 恰好 1 行且 `entry_point=cli_run`、`trace_id` 一致；`sessions.channel=cli-run`、`profile_name=agent`；`llm_calls` 2 行、`tool_invocations` 1 行均按 `runId` / `traceId` 对账；stderr 含运行终态诊断 | 通过 |
| TC-033-02 可选事件流与三态缺失用量 | `CliSingleRunIntegrationTest.tc03302JsonlAndThreeStateUsage`；`SingleRunOutputWriterTest`；`SingleRunUsageAggregatorTest` | JSONL 每行独立可解析、8 个统一信封键、相同 `runId` / `sessionId` / `traceId`、`seq=1..N`、首行 `RUN_ACCEPTED`、含 `TOOL_STARTED` / `TOOL_FINISHED` 与两条 `TEXT_DELTA`、`RUN_TERMINAL` 恰好一次且为最后一行；`promptTokens=90`、`totalTokens=90`、`cacheReadTokens=0` 且不在 `missingFields`、`completionTokens=null` 与 `cacheWriteTokens=null` 且在 `missingFields`；缓存不重复计入 prompt/total | 通过 |
| TC-033-03A 成功与 3B 前置拒绝 | `CliSingleRunIntegrationTest.tc03303StageAAndStageBRejectionsLeaveZeroRows` | 空输入 / 互斥参数 / 未知 Agent / 不存在 Session 均退出码 2；`status=REJECTED`、`runId=null`、`sessionId=null`；`EMPTY_INPUT` / `INVALID_ARGUMENT` / `AGENT_NOT_FOUND` / `SESSION_NOT_FOUND`；阶段 A 空输入时 `sableos.db` 根本未创建，阶段 B 拒绝后 `sessions` / `runs` / `llm_calls` / `tool_invocations` 新增均为 0 | 通过 |
| TC-033-03C 执行失败与脱敏 | `CliSingleRunIntegrationTest.tc03303ProviderFailureIsFailedAndSanitized` | 上游 401 → 退出码 1、`status=FAILED`、`error.code=PROVIDER_FAILURE`、错误消息不含测试密钥；`runs(FAILED)` 1 行、`llm_calls(success=0)` 1 行归属该 `runId` | 通过 |
| TC-033-03D 无人值守问答 / 审批 | `CliSingleRunIntegrationTest.tc03303AskUserFailsFast` / `tc03303ApprovalFailsFast` | `ask_user` 与审批工具（`notify`）均退出码 1、`status=FAILED`、`error.code=UNATTENDED_INTERACTION_UNSUPPORTED`；进程毫秒级退出不挂起；失败工具记入 `tool_invocations(success=0)`；`runs` 无 `WAITING_INPUT` | 通过 |
| TC-033-03E 超时 | `CliSingleRunIntegrationTest.tc03303TimeoutReturns124AndStopsNewTools` | `--timeout 2` 在第二次模型请求阻塞时退出码 124、`status=TIMED_OUT`、`error.code=RUN_TIMED_OUT`、`runId` 非空；`runs(TIMED_OUT)` 1 行；超时前完成的 1 个工具保留在 `tool_invocations`，超时后无新工具 | 通过 |
| TC-033-03F SIGTERM 取消 | `CliSingleRunIntegrationTest.tc03303SigtermReturns130AndStopsNewTools` | 第二次请求阻塞时发送 SIGTERM → 退出码 130、`status=CANCELLED`、`error.code=RUN_CANCELLED`、`runId` 非空；`runs(CANCELLED)` 1 行；取消前工具留证，取消后无新工具 | 通过 |

> 计时说明：超时/取消夹具都先等待“第二次模型请求已开始”的门闩，再触发预算到期或 SIGTERM，避免机器启动抖动影响断言；`RUNNING` 旧快照竞态由 `DefaultSingleRunService.settleTerminal` 在收敛前清理 worker 中断标记修复，并已由上述集成用例实跑验证。

## 3. 执行命令与环境（H5）

环境：Linux x86_64（无头容器），OpenJDK `21.0.13.1`（Debian build），Apache Maven `3.9.9`；时区 `Asia/Shanghai`；SQLite JDBC / Flyway 使用仓库锁定版本。OWASP Dependency-Check 本地默认 `owasp.skip=true`，以 CI 独立 job 为权威门禁（本报告不虚报本地 NVD 扫描）。

### 3.1 聚焦单测（实跑）

```bash
mvn -B -pl sableos-core test -Dtest="DefaultSingleRunServiceTest,SingleRunUsageAggregatorTest"
# Tests run: 12, Failures: 0, Errors: 0, Skipped: 0

mvn -B -pl sableos-cli test -Dtest="RunCommandTest,SingleRunOutputWriterTest,SingleRunShutdownHookTest"
# Tests run: 17, Failures: 0, Errors: 0, Skipped: 0

mvn -B -pl sableos-boot test -Dtest="ToolConfigurationTest,ArchitectureTest,UserInteractionWiringTest"
# Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
```

### 3.2 真实 fat JAR 无 TTY 集成验收（实跑）

```bash
mvn -B -DskipTests package
mvn -B -pl sableos-boot test \
  -DexcludedGroups= \
  -Dgroups=integration \
  -Dtest=CliSingleRunIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false
# Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.sableos.boot.cli.CliSingleRunIntegrationTest
```

该测试类不在默认 failsafe 的 `includes` 内，必须按 H5 显式清除 `excludedGroups` 并指定 `integration` 组另跑；本次实跑 Surefire 报告用例数为 **8**，非 0。

### 3.3 全量质量门禁（实跑）

```bash
mvn -B spotless:apply
mvn -B clean verify
```

结果：**BUILD SUCCESS**，总耗时约 05:02。Spotless / 阿里 P3C（PMD 6.55）/ Checkstyle / SpotBugs + Find Security Bugs 全绿；Surefire + Failsafe 共 **1468** 项，Failures / Errors / Skipped 均为 0。

## 4. 构建实跑记录

`mvn -B clean verify`：**BUILD SUCCESS**。

| 模块 | Surefire 实跑 |
| --- | --- |
| sableos-core | 519 |
| sableos-provider | 69 |
| sableos-tool | 260 |
| sableos-storage | 158 |
| sableos-memory | 83 |
| sableos-channel-cli | 17 |
| sableos-web | 251 |
| sableos-cli | 31 |
| sableos-boot | 72 |
| **Surefire 合计** | **1460** |

Failsafe（`sableos-boot`）：`AgentPreflightIT` 4 + `ProviderFailureRecoveryAcceptanceIT` 4 = **8**，Failures / Errors / Skipped 均为 0；Surefire + Failsafe 合计 **1468**。

## 5. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 阶段 A / B 拒绝零副作用 | 阶段 A 在 Spring 启动前返回；空输入用例断言 `sableos.db` 不存在。阶段 B 在 `SessionManager.openOwned` 与 `RunCoordinator.accept` 之前校验未知 Agent / 缺失会话 / Agent 不匹配，集成用例断言四张审计表新增行数为 0 |
| 独立会话与审计关联 | 新建会话固定 `cli-run:<operator>:<agent>:<instance>`、`channel=cli-run`；`runs.entry_point=cli_run`；`llm_calls` / `tool_invocations` 均按实际 `runId` 与 `traceId` 落库；未覆盖交互 chat 的 `cli:<user>:<agent>` 粘性行 |
| 机器输出与诊断隔离 | `RunCommand` 先捕获原始 `System.out` 为 `machineOut`，再把 `System.out` 指向 `System.err`；Logback 通过 `SABLEOS_LOG_TARGET=System.err` 路由所有 SLF4J 日志；集成用例断言 stdout 可整体解析且 stderr 含诊断 |
| 唯一终态 | `SingleRunOutputWriter` 拒绝重复 `RUN_TERMINAL`；`DefaultSingleRunService` 用 `AtomicBoolean` 保证 enriched 终态在正常与异常收尾中只转发一次；JSONL TC-033-02 断言终态恰好 1 行且为最后一行 |
| 三态用量 | `SingleRunUsage` 保留 `null` 与 `0`；`missingFields` 固定字段顺序；聚合只对成功调用求和、失败尝试只计入 `llmCallCount`；缓存字段不重复加到 prompt/total |
| 无人值守 | `ToolConfiguration` 在 `unattended=true` 或 Servlet Web 下装配 `UnsupportedUserInteraction`；`ToolExecutor` 在 `cli_run` / 系统属性开启时对 `ask_user` 与命中审批策略的工具先记失败审计再抛 `UnattendedInteractionException`，不进入 `WAITING_INPUT` |
| 超时与取消边界 | 超时使用 `RunCoordinator` 的固定 `deadlineAt` 与看门狗；SIGTERM 钩子取消令牌、等待宽限后 `halt(130)`。两者均断言“已有工具留证、后续新工具为 0” |
| 上下文与信号护栏 | 新增代码未使用 `synchronized` 包裹阻塞 I/O / wait；信号与写入串行化使用 `ReentrantLock` / `CountDownLatch` / `AtomicBoolean`；未引入 `InheritableThreadLocal` |
| 架构红线 | `ArchitectureTest` 通过；core 新包只依赖 core 端口与 JDK 并发原语 |
| 既有路径 | 全量 `clean verify` 覆盖 017 会话、018 运行/事件、026 交互 chat、032 恢复与既有 REST / SSE；未修改 `sableos-channel-cli` 与 `sableos-web` 契约 |

## 6. 偏差、限制与风险

| 项 | 说明 | 影响 / 后续 |
| --- | --- | --- |
| 阶段 A 配置读取时机 | 阶段 A 在 Spring 启动前执行，`--timeout` 缺省使用内置 `60s`、上限 `3600s`、信号宽限 `3s`；`application.yaml` 的 `sableos.cli.run.*` 与契约默认值一致并为后续绑定登记。若部署需要不同阶段 A 预算，当前需显式传 `--timeout` | 默认口径满足契约；若要动态化阶段 A 预算，可另立小任务接入无 Spring 的配置读取 |
| 集成测试不在默认 failsafe | `CliSingleRunIntegrationTest` 依 H5 以 `-DexcludedGroups= -Dgroups=integration` 显式运行；默认 `clean verify` 不包含这 8 项 | 已在 §3.2 记录实际命令与 8 项实跑结果；CI 可另行增加显式集成 job |
| 超时 / 信号用例的时序性 | 用例以“第二次模型请求已开始”门闩同步夹具；不依赖固定 sleep。若本地机器极端卡顿，仍建议优先重跑该测试类确认 | 本次 8/8 稳定通过；`settleTerminal` 已消除 `RUNNING` 旧快照竞态 |
| 既有 SQLite 并发测试偶发 | 中间一次全量运行中，既有 `JpaSessionTodoStoreTest.concurrentFirstWriteConvergesToSingleRow` 出现 `SQLITE_BUSY_SNAPSHOT`；单独重跑与最终全量门禁均 6/6 通过。该测试与 033 无代码交集 | 属既有存储层并发夹具的偶发性，不阻塞本规格；如需彻底消除应另立存储任务 |
| 既有 030 集成用例在 macOS 本地偶发 | 本地全量门禁中 `AgentPreflightIT.rejectsUnauthenticatedAndOutOfScopeOperators`（第 482 行断言 `TEST_HITS` 为 0）偶发失败；在**同一基线提交 `fb76812`（不含 033 代码）**上复现同一行、同一耗时 0.326 s，单类重跑 4/4 通过，GitHub CI 亦通过 | 该断言与仍在执行的试跑运行存在时序竞态，非 033 引入；本规格不改该用例，建议另立任务改为先等试跑终态再断言 |
| OWASP / CI | 本地默认 `owasp.skip=true`，未执行 NVD 全量扫描 | 以 PR 的独立 CI dependency-check job 为权威门禁 |
| PostgreSQL | 033 零新增迁移，未单独启动 PostgreSQL 实库 | 仅复用既有 V1–V19；无新 DDL 需要回放 |

## 7. H0–H6 结论

| 项 | 结论 | 证据 |
| --- | --- | --- |
| H0 开工与依赖 | 完成 | 已核对 PRD 第 16 项、`TechnicalSolution.md`、宪章及 017 / 018 / 026 / 032 前序规格；零新增模块、零新增第三方依赖、零新增迁移 |
| H1 设计保真 | 完成 | 入口、选项、12 字段 JSON、JSONL 8 键信封、五类退出码、无人值守开关、stdout/stderr 隔离与 `plan.md` 文件布局一致 |
| H2 跨功能回归 | 完成 | 全量 1460 Surefire + 8 Failsafe 全绿；`RunCoordinatorTest`、`ChatCommandTest`、`SessionApiControllerTest`、`RunEventsIT`、`ProviderFailureRecoveryAcceptanceIT`、`ArchitectureTest` 均通过 |
| H3 依赖核实 | 完成 | 无第三方接口或版本变更；Spring AI 自动 tool 执行保持禁用；复用既有 SQLite / Flyway V1–V19；无新迁移回放需求 |
| H4 全局不变量 | 完成 | 见 §5；阶段拒绝零行、会话/运行/审计对账、唯一终态、三态用量、无人值守拒答、超时/取消边界与架构红线均有自动化证据 |
| H5 实现质量 | 完成 | §3.1 ~ §3.3 命令实跑；Surefire 1460 + Failsafe 8，Failures / Errors / Skipped 全 0；Spotless / P3C / Checkstyle / SpotBugs 全绿；集成专项 8 项实跑 |
| H6 验收与留证 | 完成 | 本报告记录用例 ID、测试类 / 方法、命令、环境、提交与结果；`spec.md` 状态更新为 Implemented，ROADMAP 第 16 项勾选 |

## 8. 状态

- `spec.md`：已完成（Implemented），TC-033-01 ~ 03 与 H0–H6 已勾选并附证据。
- `ROADMAP-018-034.md`：第 16 项（033）已勾选，头部进度更新为 **16 / 17**。
- 实现提交见文首表格；本报告与规格 / 路线图更新随文档提交一并入库。
