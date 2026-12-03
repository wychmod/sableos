# Implementation Plan: CLI 非交互单次执行

**Branch**: `033-cli-single-run` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/033-cli-single-run/spec.md`

## Summary

面向脚本、CI 与定时运维场景，在 SableOS 既有可执行 fat JAR（`SableOsCli`）中新增非交互单次执行重命令 `sableos run`，复用现有嵌入式运行时（`SableOsRuntime` + 018 `RunCoordinator` + 017 `SessionManager` + 020 三态 `Usage` + 032 `ProviderRecoveryCoordinator`），在不启动 HTTP 服务、不阻塞终端输入的前提下完成一次受预算约束的 Agent 运行，输出纯净机器可读结果并返回可区分的五类退出码。

技术路径：
1. **`sableos-core`**（零 Spring Web / 零 Picocli / 零反向依赖）：新增 `SingleRunRequest`、`SingleRunOutput`、`SingleRunUsage`、`SingleRunError`、`SingleRunOutputFormat`、`SingleRunExitCode`、`UnattendedInteractionException`、`SingleRunService` 与 `DefaultSingleRunService`；在 `TraceContext` 新增 `CHANNEL_CLI_RUN = "cli-run"`。执行前先校验 Agent 与可选 `--session`（未通过直接返回 `REJECTED` / 退出码 `2`，零 `runId` / 零 `Session`），默认经 `SessionManager.open("cli-run", operator, agent, OpenIntent.NEW)` 建独立会话，经 `RunCoordinator`（`entryPoint = "cli_run"`）驱动单次运行并继承 032 恢复预算与审计，终态从 `RunAuditReader.readByRunId(runId)` 汇总三态 `Usage`（严格区分 `null` 与 `0`）。
2. **`sableos-cli`**：在 `SableOsCli` 注册 `RunCommand implements Callable<Integer>`，新增 `SingleRunOutputWriter`（`text` / `json` / `jsonl` 纯 `stdout` 格式化）与 `SingleRunShutdownHook`（无死锁 SIGINT/SIGTERM 信号取消 + 有界审计落库宽限 + 确定性 `halt(130)`）。启动 `SableOsRuntime` 前执行阶段 A 零 Spring 参数/输入校验、关闭 Banner、设置 `SABLEOS_LOG_TARGET=System.err`、注入 `sableos.interaction.unattended=true`、捕获 `machineOut` 并临时重定向 `System.out -> System.err` 杜绝污染。
3. **`sableos-boot`**：扩展 `ToolConfiguration.userInteraction` 支持 `sableos.interaction.unattended` 属性（非 Web 运行时强制装配 `UnsupportedUserInteraction`，覆盖默认 `ConsoleUserInteraction`，同时保持单参重载兼容既有单测）；在 `AgentConfiguration` 装配 `SingleRunService`；在 `logback-spring.xml` 为 `CONSOLE`/`JSON` appender 增加 `<target>${SABLEOS_LOG_TARGET:-System.out}</target>`（保留 prod 档 5 键 MDC 白名单）；在 `application.yaml` 登记 `sableos.interaction.unattended` 与 `sableos.cli.run.*` 配置项。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；遵守 PMD 6.55 `targetJdk=17` 语法边界（禁用 Java 18–21 新语法如 record pattern / pattern switch，允许 `record` 与 `sealed`）。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 过渡线，本特性不升级 Boot 4）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（只用一半）、Picocli `4.7.7`、SQLite JDBC `3.53.4.0` / PostgreSQL `42.7.12`、Jackson Databind（`sableos-core` 与 Boot BOM 已有）。**零新增第三方依赖**。

**Storage**: **零新增数据表、零新增 Flyway 迁移脚本**（对齐基线迁移表 `033-cli-single-run -> (none)`）。直接复用 V3+V8 `sessions`、V8 `runs`、V1+V8+V10+V19 `llm_calls`、V2+V8 `tool_invocations`；`ddl-auto=none` 保持不变。

**Testing**: JUnit 5 + AssertJ + Mockito + `@TempDir`（`DefaultSingleRunServiceTest`、`RunCommandTest`、`SingleRunOutputWriterTest`、`ToolConfigurationTest`）；可执行 fat JAR 无 TTY 子进程集成验收测试（`@Tag("integration")`，使用 `ProcessBuilder` 独立捕获 `stdout`/`stderr`/退出码并直查 SQLite 审计表验证 `TC-033-01` ~ `TC-033-03`）。

**Target Platform**: Linux / Windows / macOS 单机与 CI 无头容器（无 TTY、标准输入重定向 `/dev/null` 或管道）。

**Project Type**: Maven 多模块单体（复用既有 9 个模块，不新增模块）。

**Performance Goals**: 阶段 A 零 Spring 参数/空输入错误在百毫秒级返回退出码 `2`；`--output jsonl` 事件随 `RunEvent` 产生逐行即时 `flush()`，零人为缓冲延迟；SIGINT 优雅收尾与 DB 审计刷盘受 `sableos.cli.run.shutdown-grace`（默认 `3s`）有界约束。

**Constraints**:
- `ArchitectureTest` 红线：`com.sableos.core..` 不得依赖 `provider`/`storage`/`memory`/`tool`/`web`/`cli`/`channel.cli`/`boot`；模块间零环；禁用 `java.util.logging`。
- `SableOsRuntime` 保持 `@EnableJpaRepositories` / `@EntityScan` 唯一拥有者；`ObservabilityConfig` 保持唯一 `TaskDecorator` bean。
- JDK 21 虚拟线程护栏：严禁在 `synchronized` 内执行阻塞 I/O 或 `await`（超时与信号收尾全部使用 `ReentrantLock` / `CountDownLatch` / `AtomicBoolean`）。
- 显式上下文传播：跨线程严禁依赖 `InheritableThreadLocal` 或 Logback MDC 继承，统一走 018 `RuntimeContextSnapshot`。
- 日志安全与 CRLF 净化：所有用户可控参数入日志前必须经 `String.replaceAll("[\r\n]", "_")`（满足 findsecbugs），公开错误经 `SensitiveDataSanitizer` 脱敏。
- `sableos chat`、`sableos serve`、`sableos gateway` 与 REST 既有契约 100% 保持不变。

**Scale/Scope**: 1 个新 CLI 子命令（`sableos run`），3 种输出模式（`text`/`json`/`jsonl`），5 类确定性退出码（`0`/`1`/`2`/`124`/`130`），涉及 `sableos-core`、`sableos-cli`、`sableos-boot` 三个既有模块。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Pre-Design Gate（Phase 0 前）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 锁定 JDK 21 + Boot 3.5.16 + PMD `targetJdk=17` 语法边界；不新增 Maven 模块；沿用 `sableos-boot` 唯一 fat JAR（`mainClass=com.sableos.cli.SableOsCli`） |
| II. 自实现 ReAct 循环 | ✅ PASS | `SingleRunService` 通过 018 `RunCoordinator` 复用 `AgentService` 与自实现 `ReActLoop`，不引入 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ PASS | 保持 `internalToolExecutionEnabled(false)`，工具调度仍由 `ReActLoop` + `ToolExecutor` 独占控制 |
| IV. Provider 显式映射 | ✅ PASS | 完全沿用既有按名显式映射的 `ProviderService`；不新增类型扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | `sableos-tool` 保持唯一工具模块（不拆分）；仅在 `sableos-boot` 调整 `ToolConfiguration` 对既有 `UnsupportedUserInteraction` 的装配条件 |
| VI. 审计 day one 落库 | ✅ PASS | 每次已受理运行均写入 `sessions` / `runs` / `llm_calls` / `tool_invocations` 并关联实际 `runId` 与 `traceId`；超时与取消前已发生调用完整留证 |
| VII. Sandbox 接口先行 | ✅ PASS | 工具执行仍经 `ToolExecutor` + `WhitelistSandbox`，未引入 `SecurityManager` 或绕过白名单的路径 |
| VIII. 范围收敛（运行时内核） | ✅ PASS | 仅交付非交互 CLI 单次运行入口与机器契约，不引入多租户/SSO/远程调度等扩展治理功能 |
| IX. 每个 US 可演示 | ✅ PASS | US-1（无终端运行 + JSON/JSONL/审计对账）与 US-2（五类退出码 + 无人值守 + 超时/SIGINT）均有可独立执行的 fat JAR 验收用例（`TC-033-01` ~ `TC-033-03`） |

### Post-Design Re-Check（Phase 1 契约与数据模型定稿后复核）

| 原则 | 判定 | 复核结论 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 确认零新增模块、零新增第三方依赖、零 `synchronized` 跨阻塞 I/O（信号收尾用 `CountDownLatch` + `AtomicBoolean`） |
| II. 自实现 ReAct 循环 | ✅ PASS | 确认 `SingleRunService` 不绕过 `ReActLoop` / `RunCoordinator`，032 恢复策略与 018 单终态 CAS 原样继承 |
| III. Spring AI 只用一半 | ✅ PASS | 确认无任何自动 tool 执行改动；`ask_user` 经 `ToolExecutor` 调用 `UnsupportedUserInteraction` 并记录失败审计后收敛终态 |
| IV. Provider 显式映射 | ✅ PASS | 确认未改动 Provider 路由与装配规则 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 确认 `sableos-core` 零反向依赖 `tool`/`cli`/`storage`/`boot`；`Agent` 存在性校验走 core 的 `ProfileRegistry` |
| VI. 审计 day one 落库 | ✅ PASS | 确认前置校验失败（退出码 `2`）零脏库行；已受理运行全部落 V3/V8/V10/V19 既有表，SIGINT 关停顺序先落库+刷盘再 `halt(130)` |
| VII. Sandbox 接口先行 | ✅ PASS | 确认不改动 `Sandbox` 边界与 `WhitelistSandbox` 策略 |
| VIII. 范围收敛 | ✅ PASS | 确认零新增 DDL，不触碰 `chat` 交互体验（026）与 Web 交互审批挂起流程（022），仅对无人值守模式明确快失败 |
| IX. 每个 US 可演示 | ✅ PASS | `quickstart.md` 已为 `TC-033-01`、`TC-033-02`、`TC-033-03` 提供端到端可执行验收步骤与断言表 |

**Verdict**: **PASS**（全部 I–IX 原则通过，无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/033-cli-single-run/
├── spec.md                       # 既有规格（只读）
├── plan.md                       # 本文件
├── research.md                   # Phase 0 决策（D-01 ~ D-07）
├── data-model.md                 # 领域模型、三态用量、状态机与 V3/V8 审计复用映射
├── quickstart.md                 # TC-033-01 ~ TC-033-03 实操验收指南与 Maven 命令
└── contracts/
    ├── cli-run-command.md        # Picocli 参数、前置校验、5 类退出码、通道隔离与信号时序
    └── output-schemas.md         # text / json / jsonl 输出 Schema、缺失 vs 零用量与脱敏错误
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── trace/
│   └── TraceContext.java                         # 修改：新增 CHANNEL_CLI_RUN = "cli-run"
└── run/
    ├── SingleRunOutputFormat.java                # 新增：TEXT | JSON | JSONL
    ├── SingleRunExitCode.java                    # 新增：0 / 1 / 2 / 124 / 130 及 RunStatus 映射
    ├── SingleRunRequest.java                     # 新增：单次运行请求值对象与消息长度/空白校验
    ├── SingleRunError.java                       # 新增：脱敏公开错误 {code, message}
    ├── SingleRunUsage.java                       # 新增：三态聚合用量（null vs 0 + missingFields）
    ├── SingleRunOutput.java                      # 新增：--output json 12 字段固定结果视图
    ├── UnattendedInteractionException.java       # 新增：无人值守拦截 ask_user / 审批快速失败异常
    ├── SingleRunService.java                     # 新增：core 单次运行编排接口
    └── DefaultSingleRunService.java              # 新增：阶段 B 校验 + open(NEW) + RunCoordinator + 三态用量汇总

sableos-core/src/test/java/com/sableos/core/run/
├── DefaultSingleRunServiceTest.java              # 新增：成功/缺失vs零用量/前置拒绝零run/无人值守/超时/取消单测
└── SingleRunUsageAggregatorTest.java             # 新增：多轮调用三态汇总与缓存不重复加总单测

sableos-cli/src/main/java/com/sableos/cli/
├── SableOsCli.java                               # 修改：subcommands 注册 RunCommand.class
├── command/
│   └── RunCommand.java                           # 新增：Picocli `sableos run` 重命令（阶段 A 校验 + 通道隔离 + 上下文生命周期）
└── run/
    ├── SingleRunOutputWriter.java                # 新增：text / json / jsonl UTF-8 格式化（禁 NON_NULL，逐行 flush）
    └── SingleRunShutdownHook.java                # 新增：无死锁 SIGINT/SIGTERM 取消钩子 + 有界宽限 + halt(130)

sableos-cli/src/test/java/com/sableos/cli/
├── command/
│   └── RunCommandTest.java                       # 新增：参数校验/互斥标志/--stdin 有界读/stdout 隔离/5 类退出码单测
└── run/
    ├── SingleRunOutputWriterTest.java            # 新增：JSON Schema / null vs 0 / JSONL 唯一 RUN_TERMINAL 单测
    └── SingleRunShutdownHookTest.java            # 新增：信号取消与宽限锁不死锁单测

sableos-boot/src/main/java/com/sableos/boot/
├── agent/
│   └── AgentConfiguration.java                   # 修改：装配 SingleRunService Bean（注入 ProfileRegistry / SessionManager / RunCoordinator / RunAuditReader / SensitiveDataSanitizer / Clock）
└── tool/
    └── ToolConfiguration.java                    # 修改：userInteraction 支持 sableos.interaction.unattended（保留单参重载兼容）

sableos-boot/src/main/resources/
├── application.yaml                              # 修改：新增 sableos.interaction.unattended 与 sableos.cli.run.* 默认配置
└── logback-spring.xml                            # 修改：CONSOLE/JSON appender 新增 <target>${SABLEOS_LOG_TARGET:-System.out}</target>

sableos-boot/src/test/java/com/sableos/boot/
├── tool/
│   └── ToolConfigurationTest.java                # 修改：补充 unattended=true + non-web 装配 UnsupportedUserInteraction 断言
└── cli/
    └── CliSingleRunIntegrationTest.java          # 新增（@Tag("integration")）：真实 fat JAR 无 TTY 子进程端到端验证 TC-033-01 ~ TC-033-03
```

**Structure Decision**: 严格沿用现有 Maven 9 模块布局，不新增任何模块。编排语义与领域值对象留在 `sableos-core`（支持无 Spring / 无 Picocli 高速单测），Picocli 选项解析、stdout/stderr 通道隔离与 OS 信号钩子留在 `sableos-cli`，Spring Bean 装配、无人值守工具开关与 Logback 路由留在 `sableos-boot`；`sableos-channel-cli`（`CliChannel` / `chat`）与 `sableos-web`（REST / SSE）零修改，天然规避回归风险。

## Complexity Tracking

> 无宪章违例。以下仅记录两项非显然的工程权衡，供后续 `/speckit.analyze` 与代码评审核查：

| Design Trade-off | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `RunCommand` 同时采用 Logback `SABLEOS_LOG_TARGET=System.err` **与**运行期 `System.setOut(System.err)` 双重隔离 | Logback 路由覆盖所有 SLF4J 日志（并保留 dev/prod 格式与 MDC 白名单），但 SQLite/Hibernate/三方库偶发直接写 `System.out` 仍可能破坏 `--output json` / `jsonl` 的机器解析 | 仅改 Logback 无法防三方库裸写 `System.out`；仅重定向 `System.out` 而不改 Logback 目标在并发/测试注入流下不够显式 |
| `RunCommand` 禁用 Spring 默认 Shutdown Hook（`registerShutdownHook(false)`）并由 `SingleRunShutdownHook` 在宽限收尾后 `halt(130)` | Spring 默认钩子会与取消收尾并发关闭 Hikari/SQLite 导致 `CANCELLED` 终态与审计写库失败；同时主线程在钩子活跃期调用 `System.exit(130)` 会引发 JVM Shutdown 死锁 | 沿用默认钩子在 SIGINT 实测中会产生竞态丢审计且 Windows/Linux 退出码不一致（143 vs 130 vs 1） |
