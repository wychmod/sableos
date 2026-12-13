# Implementation Plan — 固定评测集（可复跑、可对照的前后比较）

**Feature** `059-fixed-eval-suite` · **Date** 2026-12-13 · [功能规格](spec.md)

## Summary

交付一条**可复跑**的评测链路：文件题库 → 逐题隔离执行（临时会话 + 临时任务工作区 + 收窄 `ToolGrant`）→
按 `runId` 核对终态与审计 → 逐题判定 → JSON 报告 → 与基准报告对照。

复用面：030 的 `RunMode.PREFLIGHT` 运行语义（记忆提取硬排除、Hook 外发不落地）、018 的 `RunCoordinator`
与 `runs`、021 的 `ToolGrant` 授权交集、025 的 `TaskWorkspaceService`（普通目录模式）、035 的 `RunSummary`
与 `RunAuditReader`、048 的最小化审计（`read_file` 保留 `path`）、`SensitiveDataSanitizer`。

新增面：`com.sableos.core.eval` 包（题库模型、解析、判定、执行、报告、对照）、`sableos eval` 子命令、
`evals/suite-001/questions.yaml`。

**零 Flyway 迁移、零新增第三方依赖、零新增 Runner 框架。**

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 语言及框架 | JDK 21、Spring Boot 3.5.16、Maven 多模块；题库解析用已在 `sableos-core` 依赖中的 SnakeYAML（与 `ContextLoader` / `AgentLoader` 同源），不新增依赖 |
| 执行入口 | 复用 `AgentService.process`（**不另造 ReAct**），运行模式 `RunMode.PREFLIGHT`；每题一次 `process` 调用 |
| 存储 | 不新增表、不新增迁移；只用现有 `runs` / `llm_calls` / `tool_invocations` / `task_workspaces` / `file_change_records` 读路径 |
| 隔离 | 每题独立临时会话（渠道 `eval`）+ 独立临时工作区（`java.io.tmpdir` 随机目录，经 025 `TaskWorkspaceService` 普通目录模式绑定到本题 `runId`）；`fixtures` 只复制不写源 |
| 授权 | `ToolGrant(allowedTools, ∅, ∅, ∅)`，且 `Profile.tools` 同步收窄；写 / 外发 / Shell 在 `ToolExecutor` 执行前被 021 授权层 `DENIED`，另有 `EvalToolGuard` 前置守卫拒绝并落 `[DENIED:EVAL]` |
| 并发 | `sableos.eval.concurrency`（默认 1，上限 8）；有界信号量；每题一个虚拟线程 |
| 规模与时限 | 单题 `timeoutMs`（默认 120s，上限 600s）；整集按题数 × 超时给总预算，无全局超时（由 CI 侧 `timeout` 兜底） |
| 工程验证 | JUnit 5 + AssertJ + Mockito；mock provider 与本地 OpenAI 兼容桩；`EvalSuiteLoaderTest` / `EvalJudgeTest` / `EvalRunnerTest` / `EvalComparisonTest` / `EvalReportSummaryTest` / `EvalExitCodeTest` / `EvalFingerprintsTest` |

## Constitution Check

| 原则 | Phase 0 设计准入 | Phase 1 设计复核 |
| --- | --- | --- |
| I 技术栈 | 沿用单体与 JDK 21 | 核心 → CLI 单向依赖；`EvalRunner` 端口在 core，Spring 装配在 boot，命令在 cli，无反向依赖 |
| II 自实现 ReAct | 复用现有 `ReActLoop` | `EvalRunner` 只调 `AgentService.process`，不实现循环、不启用 Spring AI 自动执行 |
| III Spring AI 半用 | 只走 Provider 抽象 | 评测不直接接触 `ChatModel`；走 `ProviderService` → `AgentService` 既有链路 |
| IV 显式 Provider 映射 | 由 `AGENT.md` 的 provider 名解析 | 评测 Agent 由维护者在题库同目录或工作区 `agents/` 声明；未声明 → 快速失败 |
| V 单工具模块 | 不改工具实现 | 只读用 `ToolGrant` 与前置守卫，不新增工具、不改 `sableos-tool` |
| VI 落库审计 | 复用 018/021 关联 | 判定按 `runId` 读 `tool_invocations` / `llm_calls`，不新增审计表 |
| VII Sandbox | 沿用 `WhitelistSandbox` | 评测不绕过沙箱；临时工作区根须进 `file.allowed_paths`，否则读取直接失败（fail-closed） |
| VIII 核心范围 | 限于运行时内核的验证能力 | 不引入评测平台、不做治理层 |
| IX 可演示验收 | 三题夹具 + 对照样例 | [题库 README](../../evals/suite-001/README.md) 给出无 key 复跑步骤与新增题目流程 |

## Dependencies and sequencing

1. **必需前置**：018（`RunCoordinator` / `runs` / 审计）、021（`ToolGrant` 与授权交集）、025（`TaskWorkspaceService`
   普通目录模式与 `TaskWorkspaceContext`）、030（`RunMode.PREFLIGHT` 语义）、035（`RunSummary` / `RunAuditReader`）、
   048（`read_file` 的 `input_json` 最小化保留 `path`）。
2. **顺序**：先题库模型 + 解析与快速失败（US1 的判据依赖 schema），再判定器（纯函数），再执行器（隔离与授权），
   最后报告与对照（纯数据变换）与 CLI。
3. **无迁移**：本规格不新增任何 Flyway 文件；`V20` 仍是最高编号（054 / 057 之外的 feature 一律不加迁移）。
4. **无新依赖**：SnakeYAML 已在 `sableos-core` 的 compile 依赖里（`ContextLoader` 用它解析 `SKILL.md` frontmatter）。

## Project Structure

```text
specs/059-fixed-eval-suite/
├── spec.md
├── plan.md
├── tasks.md
└── acceptance-report.md

evals/
└── suite-001/
    ├── questions.yaml          # 题库（运行期资产，非 Spec-Kit 产物）
    └── README.md               # 题库字段说明与新增题目步骤
```

| 模块及现有路径 | 实施落点 |
| --- | --- |
| `sableos-core/src/main/java/com/sableos/core/eval/`（新包） | `EvalSuite`、`EvalQuestion`、`EvalFixture`、`ExpectedOutcome`、`EvalSuiteLoader`、`EvalSuiteException`（FastFail）、`EvalJudge`、`EvalStatus`、`EvalViolation`、`EvalQuestionResult`、`EvalEnvironment`、`EvalReport`、`EvalReportSummary`、`EvalComparison`、`EvalComparator`、`EvalRunner`（端口）、`DefaultEvalRunner`、`EvalRunPlan`、`EvalToolGuard` |
| `sableos-core/src/main/java/com/sableos/core/run/` | 只读：`RunCoordinator`、`RunAuditReader`、`RunSummary`、`RunMode`、`RunIds`、`RunRecord` |
| `sableos-core/src/main/java/com/sableos/core/filechange/` | 只读：`TaskWorkspaceService`、`TaskWorkspace`、`CreateTaskWorkspaceCommand` |
| `sableos-boot/src/main/java/com/sableos/boot/eval/` | `EvalProperties`（`sableos.eval.*`）、`EvalConfiguration`（`EvalRunner` bean、`EvalToolGuard` 装配、`TaskWorkspaceService` 注入） |
| `sableos-cli/src/main/java/com/sableos/cli/command/EvalCommand.java` | `sableos eval` 子命令（Picocli）；轻/重分流：**重命令**（启动 Spring，需要 provider 与 JPA） |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsCli.java` | 注册 `EvalCommand` |
| `sableos-cli/src/main/java/com/sableos/cli/eval/` | `EvalTextReporter`（text 摘要）、`EvalJsonCodec`（JSON 落盘与 stdout、读回基准） |
| `sableos-core/src/test/java/com/sableos/core/eval/` | 判定、解析、对照、汇总的纯单测 |
| `sableos-boot/src/test/java/com/sableos/boot/eval/` | `EvalSuiteEndToEndTest`（mock provider 整机：真库真 ReAct 真审计） |
| `sableos-cli/src/test/java/com/sableos/cli/command/` | `EvalCommandTest`（参数校验、退出码、text/json 输出） |

**Structure Decision**：`EvalRunner` 契约与判定逻辑放 **core**（纯 Java、可无 Spring 单测）；装配放 **boot**
（`EvalConfiguration` 与既有 `PreflightConfiguration` / `FileChangeConfiguration` 同层）；CLI 只做参数解析与输出格式化。
题库放仓库根的 `evals/`，与 `examples/` 同级，可被 `sableos eval --suite evals/suite-001/questions.yaml` 直接消费。

## Key design decisions

### D-01 复用 `RunMode.PREFLIGHT` 而不新增 `EVAL` 模式

`AgentService.notifyMemoryExtraction` 对 `PREFLIGHT` 硬排除，`NotifyChannelHookHandler` 对 `PREFLIGHT`
不真实外发，`DefaultAccessAuthorizer.requireRunAccess` 对 `PREFLIGHT` 只放行属主与全局管理员——这三条正是评测需要的隔离语义。
新增 `EVAL` 枚举值会让这三处各需再加一个分支，且 `runs.mode` 的历史数据要兼容新值。因此**复用 `PREFLIGHT`**，
评测的额外收窄（题目级 `allowedTools`、写 / 外发全拒）放在 `ToolGrant` 与 `EvalToolGuard`，而不是运行模式。

### D-02 两级工具拒绝：授权层 + 前置守卫

- **第一级（021 授权）**：`ToolGrant.directTools = allowedTools`，`Profile.tools` 也收窄成同一集合。
  模型请求不在集合里的工具 → `ToolDenialReason.RUN_GRANT_DENIED`，`execution_mode = DENIED`，`execute()` 零调用。
- **第二级（`EvalToolGuard`，`ToolPreExecutionGuard` 实现）**：对 `write_file` / `edit_file` / `multi_edit` /
  `shell` / `notify` / `http_post` 等**副作用类工具**无参数一律拒绝，原因 `[DENIED:EVAL] ...`。
  目的是让「题库漏配」也不能放开写：即使某题误把 `write_file` 写进 `allowedTools`，守卫仍拦下并记入 `violations`。

两级都在 `ToolExecutor.execute()` 真正调用之前，`SableTool.execute` 计数恒为 0。

### D-03 判定只看执行事实，不看答复自述

`fileReadRequired` 的通过条件是「按 `runId` 存在一条 `execution_mode = REAL`、`toolName = read_file`、
`inputSummary.path` 归一后等于目标路径」的审计行。答复关键词（`contains`）只是**并列条件**，单独满足不通过。
这直接对应待办验收「猜中但无读取证据不能通过」。

`inputSummary` 的 `path` 来自 048 的 `ToolAuditArgumentMinimizer`，`read_file` 规则保留 `path` / `offset` / `limit`；
历史行（未最小化）读不到 `path`，此时判 `FAILED` 并在 `failureReasons` 写明「审计不可用」，不静默放行。

### D-04 隔离工作区与沙箱根

题目样本复制进 `TaskWorkspace.rootPath()`（`<workspaces-root>/<workspaceId>`）。要让 `read_file` 真的能读到，
该根必须在 `file.allowed_paths` 内（否则 `WhitelistSandbox` 直接拒绝）。因此 `EvalConfiguration` 启动时（或
`DefaultEvalRunner` 构造时）**显式校验**：`workspaces-root` 是否被沙箱白名单覆盖；不覆盖则整集记 `ERROR`
并给出明确原因（`EVAL_WORKSPACE_NOT_IN_SANDBOX`），而不是让每道题都莫名其妙地失败。

### D-05 报告不可比时仍输出结构差异

`EvalComparator.compare(baseline, current)` 先判 `comparable`（`suiteVersion` 与 `environment.model` 相同）。
不可比时仍计算 `newlyPassed` / `regressed` / `notExecuted`，但 `summary.comparable = false` 且
`notes` 写明「模型或题库版本不同，汇总数字不可比」。这既满足「不合并」的要求，又不让人在不可比时拿不到任何信息。

### D-06 退出码自成一套

`EvalExitCode`：`ALL_PASSED(0)`、`HAS_FAILED(1)`、`HAS_ERROR(2)`、`INPUT_ERROR(3)`。
优先级 `FAILED` > `ERROR`。与 `SingleRunExitCode.INPUT_ERROR(2)` **语义不同**，spec 的 Clarifications 已写明例外；
评估子命令自己的参数错误用 `3`，避免与「有 ERROR」混淆。

## Complexity Tracking

无宪章例外。新增的 `core/eval` 包属于运行时内核的**验证能力**，不引入治理层，不新增模块。

唯一需要说明的取舍：

| 取舍 | 为什么 | 更简单的替代为什么不行 |
| --- | --- | --- |
| 复用 `RunMode.PREFLIGHT` | 复用三条隔离语义，零改动既有分支 | 新增 `EVAL` 枚举会让 3 处生产分支各加一条，且历史 `runs.mode` 数据要兼容，回归面更大 |
| 独立的 `EvalToolGuard`（第二道拒绝） | 题库是人写的，漏配 `allowedTools` 不该等于放开写 | 只靠 `ToolGrant` 时，题库配错即刻变成真实写入；评测的隔离必须是「配置错也不写」 |
| 报告不内嵌模型原文 | 脱敏证据要求（FR-019） | 内嵌 prompt / 工具结果原文会让报告本身成为凭据与业务数据的泄露面 |
