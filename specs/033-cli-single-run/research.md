# Phase 0 Research & Design Decisions: CLI 非交互单次执行（`033-cli-single-run`）

> 本文在 `plan.md` 实施设计前收敛 `033-cli-single-run` 的全部技术未知项、契约边界与工程护栏。所有决策均锚定仓库现实代码（`SableOsCli`、`SableOsRuntime`、`ChatCommand`、`ToolConfiguration`、`UnsupportedUserInteraction`、`logback-spring.xml`）、`constitution.md` v1.0.1、`AGENTS.md` 及已定稿的 Layer 1 契约（`018-live-run-events`、`020-provider-message-capabilities`、`017-explicit-new-session`、`022-web-interaction-approval`、`032-provider-failure-recovery`）。

---

## D-01: 子命令入口形态与独立会话默认策略

### Decision

在 `SableOsCli` 注册新的 Picocli **重命令** `sableos run`（`com.sableos.cli.command.RunCommand implements Callable<Integer>`）：

```text
sableos run --agent <name>
            (--message <text> | --stdin)
            [--output text|json|jsonl]
            [--timeout <seconds>]
            [--session <sessionId>]
```

- 与 `ChatCommand` 一致，通过 `new SpringApplicationBuilder(SableOsRuntime.class).web(WebApplicationType.NONE)` 启动嵌入式运行时，**不占 HTTP 端口、不启动 `AgentScheduler` 定时任务、不启 Tomcat**。
- **默认独立会话**：未传 `--session` 时，通过 017 `SessionManager.open(TraceContext.CHANNEL_CLI_RUN, currentUser(), agentName, OpenIntent.NEW)` 创建全新的独立会话（`channel = "cli-run"`，由 `SessionManager.sessionId(...)` 唯一拼接点生成四段式 `cli-run:<user>:<agent>:<instance>`）。
- **可选显式复用**：传入 `--session <id>` 时，通过 `SessionManager.get(sessionId)` 校验该会话已存在且 `profileName` 匹配 `--agent`，绝不隐式新建。
- 既有的 `sableos chat`（`channel = "cli"`、`OpenIntent.USAGE`/`NEW`）与 Web REST（`channel = "web"`）路径**零改动**。

### Rationale

1. 满足 FR-001「复用现有运行时、默认独立会话、保持既有 `chat` 与一次性 REST 行为」与 SC-001。
2. 独立渠道名 `cli-run` + `OpenIntent.NEW` 确保单次脚本执行既不会污染用户交互式 `sableos chat` 的粘性会话（`cli:<user>:<agent>`），又能完整复用于 `sessions`、`runs`、`llm_calls`、`tool_invocations` 审计对账，且严格遵守「`SessionManager.sessionId(...)` 是全仓库唯一拼接点」（H4④）。
3. 实现 `Callable<Integer>` 而非 `Runnable`，使 Picocli 的 `CommandLine.execute(args)` 直接返回稳定的 5 类整数退出码，契合 `SableOsCli.main` 的 `System.exit(new CommandLine(new SableOsCli()).execute(args))`。

### Alternatives Considered

- **复用 `sableos chat --once`**：将交互式 REPL（`ConsoleUserInteraction`、`stdout` 提示符、粘性会话默认）与无人值守机器通道混在一个子命令里，容易因参数组合泄漏提示符或阻塞 `System.in`，回归风险高。故否决。
- **把 `sableos run` 做成调用本地 HTTP `serve` 的瘦客户端**：违背 US-1「支持不启动 HTTP 服务的单次验证与自动化」与单二进制 CI 直接执行的目标。故否决。

---

## D-02: 严格的 `stdout` / `stderr` 通道隔离机制

### Decision

在 `sableos run` 模式下采用**三层防护**确保 `stdout` 仅承载纯机器可读正文（`text` / 单对象 `json` / `jsonl` 事件流），任何 Spring 启动日志、SLF4J/Logback 日志、SQLite/Hibernate 告警或诊断信息一律只走 `stderr`：

1. **关闭 Spring Banner 与启动信息日志**：`SpringApplicationBuilder` 显式配置 `.bannerMode(Banner.Mode.OFF)` 与 `.logStartupInfo(false)`。
2. **Logback 原生路由至 `System.err`**：在 `sableos-boot/src/main/resources/logback-spring.xml` 中为 `CONSOLE` 与 `JSON` 两个 `ConsoleAppender` 增加 `<target>${SABLEOS_LOG_TARGET:-System.out}</target>`。`RunCommand` 在调用 `SpringApplicationBuilder.run()` **之前**设置系统属性 `SABLEOS_LOG_TARGET=System.err`（执行结束后在 `finally` 恢复原值）。这样既保留 dev/prod 两种日志格式与 prod 档 5 键 MDC 白名单（`traceId`/`spanId`/`sessionId`/`profileName`/`channel`），又不影响 `chat`/`serve`/`gateway` 的默认 `System.out` 日志行为。
3. **兜底防三方库写 `System.out` 污染**：`RunCommand` 在启动 Spring 之前捕获原始 `PrintStream machineOut = System.out`，在运行期间将全局 `System.setOut(System.err)` 重定向到 `stderr`，所有机器结果（`text` / `json` / `jsonl`）仅写入捕获的 `machineOut`（UTF-8 编码并显式 `flush()`），`finally` 中恢复 `System.setOut(machineOut)`。

### Rationale

1. 满足 FR-003 与 TC-033-01/TC-033-02「stderr 诊断不污染结构化 stdout，每条结构化记录可直接解析」。
2. 仅靠 Logback 配置仍存在第三方依赖（如 JDBC 驱动、Spring 早期初始化器或依赖库的诊断输出）直接调用 `System.out.println` 的风险；三层防护让 `stdout` 污染概率降至 0。
3. `<target>${SABLEOS_LOG_TARGET:-System.out}</target>` 对 `logback-spring.xml` 是最小增量改动，不改变 prod 档 `LogstashEncoder` 的 `includeMdcKeyName` 白名单（`AGENTS.md` §5.3）。

### Alternatives Considered

- **在 `run` 模式下把日志级别调成 `OFF` 静默所有日志**：会导致失败排障失去诊断信息，且违背 FR-003「机器可读输出与诊断通道分开」（需要保留 `stderr` 诊断通道，而不是消灭诊断）。故否决。
- **使用独立的 `logback-cli-run.xml` 副本**：会造成两份 Logback 配置漂移，容易漏同步 prod 档 MDC 5 键白名单。故否决。

---

## D-03: 执行前快速校验与「未受理输入零 `runId` / 零 `Session`」

### Decision

将输入与参数校验拆为**两段式前置门禁**，两者均严格发生在创建 `Session` 或 `RunRecord` 之前，失败统一返回退出码 `2`（`INPUT_ERROR`），确保数据库中**零新增 `sessions` 行、零新增 `runs` 行、零 `llm_calls` / `tool_invocations` 行**，且错误视图中 `runId = null`、`sessionId = null`：

1. **阶段 A — 零 Spring 纯 CLI 校验**（在 `RunCommand.call()` 启动 Spring 之前执行，毫秒级返回）：
   - Picocli 语法校验：未知参数、缺少必填 `--agent`、非法 `--output` 枚举值、非整数 `--timeout`（Picocli 自动返回退出码 `2` 并写用法错误到 `stderr`）。
   - 互斥与必填组合校验：`--message` 与 `--stdin` 不可同时指定，且必须二选一（未传 `--stdin` 时**绝不**探测或阻塞读取 `System.in`）。
   - 消息文本校验：若使用 `--stdin`，以 UTF-8 读完输入流直到 EOF（设上限防 OOM，超过 `32768` 字符即拒）；文本为 `null`、空字符串或纯空白、或超过 `32768` 字符（与 `ApiConstraints.requireMessage` 一致）→ 拒绝，退出码 `2`。
   - 预算边界校验：`--timeout` 必须为正整数（`>= 1` 秒）且不超过配置上限 `sableos.cli.run.max-timeout`（默认 `3600` 秒）→ 越界即拒绝，退出码 `2`。
2. **阶段 B — 运行时只读元数据校验**（启动 Spring 后、进入 `SessionManager.open` 与 `RunCoordinator.accept` 之前执行）：
   - Agent 存在性校验：`profileRegistry.get(agentName) == null` → 拒绝（错误码 `AGENT_NOT_FOUND`），退出码 `2`。
   - 显式 `--session` 校验：若传入 `--session <id>`，`sessionManager.get(id)` 不存在（`SESSION_NOT_FOUND`）或会话 `profileName` 与 `--agent` 不一致（`SESSION_AGENT_MISMATCH`）→ 拒绝，退出码 `2`。

校验失败时的通道行为：
- `--output text`：`stdout` 保持为空（防止脚本 `REPLY=$(sableos run ...)` 误把报错当正文），`stderr` 打印单行可读错误。
- `--output json`：`stdout` 输出符合 `SingleRunOutput` 契约的单个 JSON 对象（`status = "REJECTED"`, `exitCode = 2`, `runId = null`, `sessionId = null`, `reply = null`, `usage = null`, `error = {code, message}`），`stderr` 输出简短诊断。
- `--output jsonl`：`stdout` 输出 **0 行事件**（绝不伪造无 `runId` 的 `RUN_ACCEPTED` 或 `RUN_TERMINAL`），`stderr` 输出可读错误。

### Rationale

1. 严格满足 Edge Case 1「指定 Agent 不存在、空输入或互斥参数错误在执行前报告。未被接受的输入没有 runId」与 TC-033-03「参数错不建 run」。
2. 阶段 A 在不拉起 Spring/SQLite 的情况下拦截绝大部分脚本调用错误，CI 失败反馈从数秒缩至百毫秒内。
3. 显式要求 `--stdin` 才读标准输入，彻底杜绝无 TTY 子进程在参数遗漏时永久挂起等待 `System.in` 的经典 CLI 故障。

### Alternatives Considered

- **先建 `Session` 和 `RunRecord(FAILED)` 再校验 Agent 是否存在**：会在数据库中制造无效脏数据，且直接违反规格「未被接受的输入没有 runId」与 TC-033-03「参数错不建 run」。故否决。

---

## D-04: 无人值守模式强制禁用交互等待（`ask_user` 与工具审批）

### Decision

即使 `sableos run` 以 `WebApplicationType.NONE` 启动（与 `sableos chat` 相同的非 Web 上下文），也必须强制装配无人值守策略，覆盖 `ToolConfiguration` 当前仅凭 `applicationContext instanceof WebApplicationContext` 判断的逻辑：

1. **新增配置开关** `sableos.interaction.unattended`（默认 `false`）：
   - `RunCommand` 在启动 `SpringApplicationBuilder` 时显式注入 `.properties("sableos.interaction.unattended=true")`。
   - `ToolConfiguration` 的 `userInteraction(...)` 改为：
     ```java
     static UserInteraction resolveUserInteraction(boolean servletWeb, boolean unattended) {
       if (servletWeb || unattended) {
         return new UnsupportedUserInteraction();
       }
       return new ConsoleUserInteraction();
     }
     ```
     同时保留既有单参重载 `resolveUserInteraction(boolean servletWeb)` 委派到 `(servletWeb, false)`，保证既有单测零破坏。
2. **覆盖 `ask_user` 与 022 审批双路径**：
   - **`ask_user` 工具调用**：命中 `UnsupportedUserInteraction.ask(...)`，立即抛出 `UnsupportedOperationException("当前渠道不支持向用户提问（无人值守渠道）")`，**绝不触碰 `System.in`**。
   - **022 工具审批门禁（`InteractionService` / `RunInteractionPolicy`）**：当 `sableos.interaction.unattended=true`（或 `RunContext.entryPoint()` 为 `"cli_run"`）时，若某工具在策略上要求人工审批，不进入 `WAITING_INPUT` 挂起状态，也不写入 `PENDING` 交互等待人工，而是直接快速失败（抛出 `UnattendedInteractionException`）。
3. **失败收敛语义**：
   - 上述无人值守交互拒绝统一在 `SingleRunService` / `ReActLoop` 处映射为运行终态 `FAILED`（`terminalReason = "UNATTENDED_INTERACTION_UNSUPPORTED"`），公开错误码 `UNATTENDED_INTERACTION_UNSUPPORTED`（消息清晰可读、不含凭据），返回退出码 `1`。
   - 若 `ask_user` 被当作一次工具调用由 `ToolExecutor` 执行，该次失败调用正常写入 `tool_invocations`（`run_id = <runId>`, `success = false`, `error_message` 为脱敏后的无人值守提示），留证可查；随后终止本轮运行，避免模型无限循环反复调用 `ask_user` 浪费预算。

### Rationale

1. 精准修复真实代码中的隐患：`ToolConfiguration.java:93-103` 目前仅检查 `applicationContext instanceof WebApplicationContext`，若直接复用 `WebApplicationType.NONE` 启动 `sableos run`，会错误装配 `ConsoleUserInteraction` 并在 `ask_user` 时卡死在 `System.in`！
2. 完整满足 FR-004、US-2 验收场景 1 与 TC-033-03（「需问答或审批」均直接结束且不等待人工、保持终端可用、返回失败退出码 `1`）。
3. 收到无人值守拒绝后立即终止当前运行而非把异常当成普通工具错误喂回模型重试，可避免模型在非交互进程中反复尝试 `ask_user` 直到撞满 `maxIterations`。

### Alternatives Considered

- **让 `ask_user` 失败作为普通 `ToolResult.failure(...)` 回喂给 LLM 继续循环**：部分模型看到工具报错会反复重试 `ask_user` 或擅自编造用户答案，反而导致进程返回退出码 `0`（成功），违背 US-2「明确报告无人值守不支持并返回失败退出状态」。故否决。
- **在 `RunCommand` 中将 `System.in` 替换为关闭流而不改 `ToolConfiguration`**：无法覆盖 `--stdin`（需要读取输入消息本身）的场景，也无法拦截 022 审批路径，且报错信息变成晦涩的 `IOException/EOF` 而非可诊断的无人值守错误。故否决。

---

## D-05: 五类确定性退出码契约（`SingleRunExitCode`）

### Decision

在 `com.sableos.core.run.SingleRunExitCode` 中固化 5 类互斥、可区分、符合 POSIX/Unix 惯例的退出码，并与 `RunStatus` 终态保持 1-to-1 确定性映射：

| 枚举值 | 退出码 | 对应运行终态 | 触发场景 | 是否存在 `runId` |
| --- | --- | --- | --- | --- |
| `COMPLETED` | `0` | `RunStatus.COMPLETED` | 单次运行正常完成，会话与审计已持久化 | 是 |
| `FAILED` | `1` | `RunStatus.FAILED` | Provider 失败（含 032 恢复耗尽/不可恢复）、能力违例、工具致命错误、无人值守 `ask_user`/审批被拒、达到最大迭代限制（可选策略见下）、运行期内部异常 | 是 |
| `INPUT_ERROR` | `2` | *(未创建运行)* `REJECTED` | CLI 语法错误、空/超长输入、互斥参数、非法 `--timeout`/`--output`、未知 Agent、不存在或不匹配的 `--session` | **否（`null`）** |
| `TIMED_OUT` | `124` | `RunStatus.TIMED_OUT` | 超过 `--timeout`（或默认 `sableos.cli.run.default-timeout`）总执行预算 | 是 |
| `CANCELLED` | `130` | `RunStatus.CANCELLED` | 收到 `SIGINT`（Ctrl-C）/ `SIGTERM` 主动取消信号 | 是 |

补充判定约定：
- **退出码与终态一致性不变量（FR-005 / H4）**：退出码必须直接从最终提交到 `RunCoordinator` 单终态 CAS 胜出的 `RunStatus`（或前置校验的 `REJECTED`）派生，绝不从异常类型与终态分别推断，从而杜绝「stdout 报 `TIMED_OUT` 但进程退出码为 `1`」的漂移。
- **转满 `maxIterations` 语义**：在交互式 `chat` 中转满最大轮数返回固定文案；在 `sableos run` 无人值守运行中，若 `ReActLoop` 正常返回最终答复文本（含最大轮数兜底或经模型收敛），以 `RunCoordinator` 落库的 `RunStatus` 为准（默认正常完成为 `COMPLETED(0)`，若未来显式配置 `fail-on-max-iterations` 可收紧为 `FAILED(1)`，首版保持与 `ReActLoop` 既有契约一致，不破坏 17 节回归）。

### Rationale

1. 符合 Unix/CI 脚本通用标准：`0` 成功、`1` 通用执行失败、`2` 参数/用法错误（与 Picocli `ExitCode.USAGE=2` 天然一致）、`124` 超时（GNU `timeout` 标准）、`130` `SIGINT` 取消（`128 + 2` 标准）。
2. 由单终态 CAS 结果派生退出码，与 018「单次运行有且仅有一个终态」完全同构。

### Alternatives Considered

- **自定义 10/11/12/13 等私有退出码**：破坏 Picocli 内置 `ExitCode.USAGE = 2` 与 Unix/CI 运维脚本对 `124`/`130` 的既有习惯。故否决。

---

## D-06: 超时预算、信号取消（SIGINT/SIGTERM）与无死锁优雅收尾

### Decision

1. **有界执行预算（FR-006）**：
   - 通过 `--timeout <seconds>` 指定本次运行总预算；未指定时回落 `sableos.cli.run.default-timeout`（默认 `60s`，与 018 `sableos.run.default-timeout` 同口径）。
   - 预算自 `RunCoordinator` 受理起计算固化 `deadlineAt = acceptedAt + timeout`，通过独立守护定时任务（虚拟线程或单调度器）在 `deadlineAt` 触发 `cancellationToken.cancel(Cause.TIMED_OUT)`。
   - **继承 032 恢复预算**：032 的 `ProviderRecoveryCoordinator` 与 `ReActLoop` 直接读取同一 `RunContext.deadlineAt()` 与 `CancellationToken`，因此限流等待、上下文裁剪、截断续写全部共享同一总预算，绝不因恢复而延长总时限，取消后立即中止等待与重试。
2. **停止新步骤保证（FR-006 / SC-002）**：
   - `ReActLoop` 在每次进入新 LLM 迭代前、派发每个新工具调用前均检查 `cancellationToken.throwIfCancelled()`。
   - 处于进行中的流式 HTTP / 阻塞调用通过 `cancellationToken.onCancel(...)` 回调立即中断/释放，确保超时或取消触发后**新启动的模型或工具调用计数严格为 0**，而此前已经完成的调用已按 018 落库关联真实 `runId` 与 `toolCallId`。
3. **无死锁 JVM Shutdown Hook（SIGINT / SIGTERM 处理）**：
   - `RunCommand` 在 `SpringApplicationBuilder` 上显式设置 `.registerShutdownHook(false)`，避免 Spring 自带 Shutdown Hook 与 CLI 信号收尾竞态提前关闭数据源导致审计写库失败。
   - 在运行开始前注册专属 `SingleRunShutdownHook`，并在主线程维护 `CountDownLatch settledLatch`（非 `synchronized` 阻塞，符合 JDK 21 虚拟线程约束）与 `AtomicBoolean signalTriggered`：
     - **正常结束路径**（`0`/`1`/`2`/`124`）：主线程写完最终 `stdout`、关闭 Spring `ConfigurableApplicationContext`、调用 `Runtime.getRuntime().removeShutdownHook(hook)`，然后正常返回退出码交由 `SableOsCli.main` 调用 `System.exit(code)`。
     - **信号中断路径**（收到 `SIGINT`/`SIGTERM`）：
       1. JVM 触发 `SingleRunShutdownHook.run()`：置 `signalTriggered = true`，调用 `cancellationToken.cancel(Cause.USER_CANCELLED)`。
       2. 主线程捕获取消后，执行 `RunCoordinator` 单终态 CAS（置 `CANCELLED`）、完成已发生审计落库与终态写入 `runs`、向 `machineOut` 写出并 `flush()` 最终 `SingleRunOutput`（`json` 模式）或唯一 `RUN_TERMINAL(CANCELLED)`（`jsonl` 模式），优雅关闭 `ConfigurableApplicationContext`（确保 SQLite WAL checkpoint/事务提交完成），随后 `settledLatch.countDown()`。
       3. 主线程检测到 `signalTriggered == true` 时**不调用 `System.exit(...)`**（避免在 JVM Shutdown 锁上死锁），直接返回；`SingleRunShutdownHook` 在 `settledLatch.await(shutdownGrace)` 返回后（默认宽限 `sableos.cli.run.shutdown-grace=3s`）执行 `Runtime.getRuntime().halt(SingleRunExitCode.CANCELLED.code())`，在 Linux 与 Windows 上均稳定交付退出码 `130`。

### Rationale

1. 解决了 Java CLI 信号处理的两个隐蔽陷阱：① Spring 默认 Shutdown Hook 会并发关闭 Hikari/SQLite 导致取消终态与审计写库失败；② 主线程在 Shutdown Hook 活跃期间调用 `System.exit()` 会导致 JVM 死锁。
2. 全程使用 `AtomicBoolean` + `CountDownLatch` + `ReentrantLock`（`CancellationToken` 内部），零 `synchronized` 跨阻塞 I/O（遵守 `AGENTS.md` §5.2）。

### Alternatives Considered

- **保留 Spring 默认 Shutdown Hook + 仅靠 OS 默认处理 `SIGINT`**：进程被直接杀掉时来不及落库 `runs.status = CANCELLED` 和刷出最终 JSON/JSONL 终态，违反 FR-006 与 TC-033-03。故否决。

---

## D-07: 三态 `Usage` 聚合（缺失 vs 零）与统一 `RunEvent` JSONL 契约

### Decision

1. **三态 `Usage` 精确表达（对齐 020 与 TC-033-02）**：
   - 运行终态时，`SingleRunService` 从 `RunAuditReader.readByRunId(runId)` 读取该 `runId` 专属的全部 `llm_calls`（零跨运行串账），汇总生成 `SingleRunUsage`：
     - 字段固定 5 个 token 指标：`promptTokens`、`completionTokens`、`totalTokens`、`cacheReadTokens`、`cacheWriteTokens`（均为可空 `Integer`），加上 `llmCallCount`（`int`）与 `missingFields`（`List<String>`，按固定顺序枚举值为 `null` 的指标名）。
     - **聚合规则**：
       - 若 `llmCallCount == 0`：全部 5 个 token 字段为 `null`，`missingFields` 包含全部 5 项。
       - 若 `llmCallCount >= 1`：对单个指标而言，当且仅当该 `runId` 下所有参与计量的成功模型调用均返回非 `null` 整数时，聚合值为精确求和（`0 + 0 = 0`，保留显式 `0`）；若任意一次成功调用未返回该指标（为 `null`）或所有调用均未返回，则聚合值为 `null` 且该字段名记入 `missingFields`。
       - **禁止加总缓存分解项**：`cacheReadTokens` 与 `cacheWriteTokens` 绝不重复加到 `promptTokens` 或 `totalTokens`（严守 020 契约）。
     - **Jackson 序列化规则**：禁用 `@JsonInclude(Include.NON_NULL)`，强制输出全部键，因此 JSON 中 `"completionTokens": null`（缺失）与 `"completionTokens": 0`（显式零）始终字面可辨。
2. **统一 `RunEvent` JSONL 流与唯一终态（FR-003 / Edge Case 3 / TC-033-02）**：
   - `--output jsonl` 复用 018 的 `RunEvent(eventId, runId, sessionId, traceId, seq, type, timestamp, payload)` 订阅通道（同步/串行写入 `machineOut`，每条事件为单行紧凑 JSON + `\n` 并立即 `flush()`）。
   - `seq` 严格从 `1` 单调递增（`RUN_ACCEPTED` 恒为 `seq = 1`，随后 `TEXT_DELTA` / `TOOL_STARTED` / `TOOL_FINISHED` / 可选 `RECOVERY_STAGE`，最后唯一 `RUN_TERMINAL`）。
   - `RUN_TERMINAL.payload` 保留 018 全部 5 个标准键（`status`, `terminalReason`, `errorMessage`, `partialOutputIncomplete`, `finishedAt`），并以前向兼容方式附加 CLI 终态摘要键（`reply`, `usage`, `durationMs`, `exitCode`, `error`），从而确保**最终结果仅在唯一一条 `RUN_TERMINAL` 事件中出现一次**，绝不再额外追加第二行摘要 JSON。
   - 所有公开错误信息均经过 018 `SensitiveDataSanitizer.sanitize(...)` 脱敏（移除配置密钥/凭据/Token，且不泄露堆栈跟踪），日志输出经过 `sanitizeForLog(...)`（保留 `replaceAll("[\r\n]", "_")` 形态以满足 findsecbugs）。

### Rationale

1. 直接满足 TC-033-02「事件使用统一标识与序号，最终结果只出现一次。缺项与零可辨，stdout 每条结构化记录可解析」。
2. `SingleRunUsage` 直接由 `RunAuditReader.readByRunId(runId)` 派生，天然保证结构化输出中的用量与 `llm_calls` 数据库审计 100% 一致，且自动涵盖 032 多次恢复尝试后的完整记账。
3. 复用 `sableos-core` 既有 `jackson-databind` 依赖，零新增第三方库。

### Alternatives Considered

- **在 `json` 输出里省略 `null` 字段（`@JsonInclude(NON_NULL)`）**：脚本难以区分「上游缺项」与「schema 变更/拼写错误」，且违背本仓库固定字段形状习惯（参见 `ApiResponse` 5 字段契约）。故否决。
- **为 `--output jsonl` 另造一套 CLI 专用事件格式**：直接违反 FR-003「可选事件模式使用统一运行事件及唯一终态」与 018 统一事件总线设计。故否决。
