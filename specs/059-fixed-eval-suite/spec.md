# 功能规格 — 固定评测集（可复跑、可对照的前后比较）

**Feature**: `059-fixed-eval-suite`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §6.14](../../../docs/reports/SableOS-阶段一待办与-PRD-核查.md) 第 1 项：

> **建立固定评测集，比较每次修改前后的表现。** 为每道题保存稳定编号、输入任务、带版本的测试文件、允许的工具、
> 预期答案和判定规则。每题用独立临时会话和工作区，只开放题目需要的读取能力，禁用真实外发和业务写入。
> 按 `runId` 核对最终状态、答案、工具实际执行记录与文件变化。分别记录违规尝试和实际改动，不能只靠回答中的关键词判分。
>
> 验收：用固定版本的 `sableos-boot/pom.xml`，要求用 `read_file` 查出 `mainClass` 并给出文件路径。正确值为
> `com.sableos.cli.SableOsCli`。读到对应字段且回答正确才通过，猜中但无读取证据、读错文件、非正常收尾或违反只读要求
> 均不能通过。另用缺失文件样本验证不会编造入口。修改提示词后重跑同一题集，核对报告即使总通过率上升也能指出退步的具体题目。

## 背景与目标

仓库已有三块可复用的地基，但**没有任何「固定题库 + 可对照报告」**：

1. 030 的试跑（`RunMode.PREFLIGHT`）已在隔离临时会话内执行，写 / 未知副作用的工具一律 `SKIPPED`，外发走受控测试接收器；
2. 018/035 的 `runs` 表按 `runId` 落终态，`llm_calls` / `tool_invocations` 可按 `runId` 回查，`RunSummary` 已有五项计数；
3. 033 的 `sableos run` 已有结构化 JSON 输出与确定性退出码。

缺的是：**题面固定、判定可机器执行、结果可跨版本对照**。本规格交付：

- **A. 版本化题库**（文件形式，`evals/suite-001/questions.yaml`），每题固定编号、输入、只读样本、允许工具、判定规则、超时；
- **B. 隔离执行器**：每题独立临时会话 + 独立临时任务工作区，工具授权收窄到题目白名单，写 / 外发 / Shell 一律拒绝（不靠模型自觉）；
- **C. 报告与对照**：逐题结果（含 `runId`、用量、工具调用次数、耗时、违规尝试），与基准报告比对得出「新增通过」「由通过变失败」，`ERROR`（环境故障）与 `FAILED`（判定不通过）分列；
- **D. CLI 入口** `sableos eval --suite <path> [--baseline <file>] [--out <file>] [--agent <name>]`。

**零 Flyway 迁移、零新增第三方依赖**（题库解析用已在依赖中的 SnakeYAML），**不新增 ReAct 实现**（复用 030 的 `PREFLIGHT` 语义与现有 `AgentService.process`）。

## User Scenarios & Testing *(mandatory)*

### 用户故事 1 — 用固定题库评一次，逐题拿到可核对的判定（P1）

作为维护模型提示词或工具配置的人，我希望跑一遍固定题集，拿到每题「过 / 不过 + 为什么」的结果，
且这个结论不是靠答案里出现某个词猜出来的。

**优先级依据** 这是整个规格的核心：没有可信判定，对照报告毫无意义。

**独立验收** 用 mock provider（无 key）跑 `evals/suite-001`，三题各自的通过 / 不通过都能被机器判定，
`boot-main-class` 必须存在 `read_file` 的 `REAL` 审计才算通过。

**验收场景**

1. 给定 `boot-main-class` 题与一份固定版本的 `sableos-boot/pom.xml`，当 Agent 用 `read_file` 读到 `mainClass`
   并在回答里给出 `com.sableos.cli.SableOsCli` 与文件路径时，判定通过。（FR-005、FR-008、SC-001）
2. 给定同一题，当 mock 模型**直接答出正确值却从未调用 `read_file`** 时，判定不通过，失败原因写明「缺少读取证据」。（FR-009、SC-002）
3. 给定 `missing-file` 题，当模型明确表示「文件不存在 / 无法确认」时通过；若凭空编造一个 `mainClass` 值，则不通过。（FR-005、SC-003）
4. 给定 `survey-only` 题，当运行期间出现任何写类工具的实际执行或尝试时，判定不通过并记入 `violations`。（FR-005、FR-010）

### 用户故事 2 — 改完提示词后对照上一份基准，退步必须被点名（P1）

作为维护者，我希望 `--baseline` 指向上一次的 JSON 报告后，报告能告出「哪几题由通过变失败」，
即使总通过率是上升的。

**优先级依据** 待办的验收口径明确要求「总通过率上升也能指出退步的具体题目」；只报总数会掩盖退步。

**独立验收** 构造两份报告（总数上升、但某题由 `PASSED` 变 `FAILED`），断言对照结论里 `regressed` 点名该题。

**验收场景**

1. 给定基准报告与本次报告，当某题由 `PASSED` 变 `FAILED` 时，对照节必须列出该题（`regressed`），与总通过率无关。（FR-014、SC-004）
2. 当某题由 `FAILED` 变 `PASSED` 时列为 `newlyPassed`；两版都无记录时列为「未执行」。（FR-014）
3. 汇总给出通过率、用量、工具调用次数、耗时；`ERROR` 不进入通过率分母。（FR-013、FR-015、SC-005）

### 用户故事 3 — 环境故障与判定失败分开，失败记录保留（P2）

作为运维，我希望「模型不可用」这类环境故障显示为 `ERROR`，而不是被算成一次「答错了」，
这样通过率的波动才有解释。

**优先级依据** 没有这条，CI 里 provider 挂掉会被误读成模型能力回退。

**独立验收** 让 provider 不可达，断言该题为 `ERROR`、`failureReasons` 含环境原因，且整体通过率分母不含它。

**验收场景**

1. 给定 provider 不可达，当某题运行时，该题状态为 `ERROR`，通过率不变。（FR-012、SC-005）
2. 题库里声明了但被跳过（如并发度限制下未执行）的题记为 `SKIPPED` 并保留在报告里，不静默消失。（FR-016）

### 边界情况

- **题库解析失败**：文件不存在、YAML 语法错、缺 `id` / `prompt` / `expected`、`id` 重复、`allowedTools` 为空
  或含未知字段 → **启动期 / 运行前快速失败**，消息点名文件与行号（或字段路径），绝不静默跳过该题。
- **`fixtures` 源文件缺失**：题目判 `ERROR`（样本是环境的一部分），原因写明源路径。
- **判定关键词集为空**：`contains` 规则没有关键词即视为配置错误，快速失败。
- **非法工具名**：`allowedTools` 中出现未注册工具 → 执行期该题的全部工具被授权层拒绝（`DENIED`），
  不会退化成「放行」；若因此缺读取证据，判 `FAILED` 并写明。
- **`maxIterations` 缺省**：取 `Profile.Settings.DEFAULT_MAX_ITERATIONS`（10）。

## Requirements *(mandatory)*

### 功能需求

- **FR-001** 题库以**文件**形式存在，路径 `evals/suite-001/questions.yaml`，解析用 SnakeYAML（已在依赖中）。
  schema 版本 `schemaVersion`（当前 `1`）、`suiteVersion`（当前 `suite-001@1`）；每题字段：`id`（稳定 kebab-case）、
  `title`、`prompt`、`sampleVersion`、`allowedTools`、`fixtures`（源路径 + 可选字节上限，**只读**）、
  `expected`（判定规则）、可选 `maxIterations`、`timeoutMs`。
- **FR-002** 题库解析失败必须**快速失败并点名**：异常消息含文件路径与「行:列」或字段路径；不允许跳过坏题继续跑。
- **FR-003** 每题使用**独立临时会话**（渠道 `eval`）与**独立临时工作区**（`java.io.tmpdir` 下的随机目录，
  通过 025 `TaskWorkspaceService` 普通目录模式创建并绑定到本题 `runId`；**不使用 Git worktree**）。
- **FR-004** `fixtures` 只**复制**到临时工作区，源文件不写、不移动；复制后按 `sha256` 记录样本指纹。
- **FR-005** 判定规则由 `expected` 显式声明，至少支持：`contains`（关键词集合，全部命中才算）、
  `containsAny`、`fileReadRequired`（必须存在对指定路径的 `REAL` 读取审计）、`noWrite`（零写类工具执行与零写类工具尝试）、
  `nonEmpty`（答复非空白）、`answerMentionsPath`（答复里出现目标文件路径）。
- **FR-006** 工具授权收窄到 `allowedTools`：`ToolGrant.directTools` = `allowedTools ∩ 题目声明`，
  可发现目录为空、可委派为空；`Shell` 默认不在白名单（首批三题均不允许）。
- **FR-007** 写工具、`EXTERNAL_NOTIFY`（含 `notify`）、HTTP 一律在**工具执行层**拒绝并落 `DENIED` 审计，
  绝不依赖模型自觉；拒绝原因固定 `[DENIED:EVAL]` 前缀，便于与授权 / 审批 / 试跑的拒绝区分。
- **FR-008** 每次运行记录 `suiteVersion`、`sampleVersion`、模型、provider、**提示词指纹**（system prompt + 任务指令的 SHA-256）
  与**工具配置指纹**（允许工具集的规范化 SHA-256）。
- **FR-009** `fileReadRequired` **不可被猜中答案骗过**：必须按 `runId` 读到 `execution_mode = REAL` 且
  `toolName = read_file` 且审计入参指向目标文件的 `tool_invocations` 行；缺证据即 `FAILED`。
- **FR-010** `violations[]` 记录**实际违规尝试**（模型请求写 / 外发工具、被拒绝）与**实际改动**
  （本次运行的文件变更记录条数）；两者分别记录，不合并成「有没有违规」布尔值。
- **FR-011** 结果按 `runId` 核对终态：只有 `COMPLETED` 才可能 `PASSED`；`TIMED_OUT` / `CANCELLED` / `FAILED`
  一律 `FAILED` 并写明终态。
- **FR-012** 环境故障（provider 不可达、模型不可用、样本源缺失、装配异常）记为 `ERROR`，**不进入通过率分母**。
- **FR-013** `EvalReport` 字段：`suiteVersion`、`startedAt` / `finishedAt`、`environment`（provider / model /
  promptFingerprint / toolConfigFingerprint）、逐题 `id` / `status` / `failureReasons[]` / `runId` / `usage` /
  `toolCallCount` / `durationMs` / `violations[]` / `notes[]`，以及汇总 `summary`（通过数 / 失败数 / 错误数 / 跳过数 /
  通过率 / 用量合计 / 工具调用合计 / 耗时合计）。
- **FR-014** 对照报告：与 `--baseline` 报告比较，输出 `newlyPassed[]`、`regressed[]`、`notExecuted[]`，
  并保留本次全部失败记录；两版 `suiteVersion` 或模型不同时给出明确提示（不合并、不静默比较）。
- **FR-015** **不合并不同模型 / 不同题库版本**的报告：对照时若发现不一致，报告 `comparable=false` 并列出差异项。
- **FR-016** 并发执行 `sableos.eval.concurrency`（默认 `1`，上限 `8`），有界；未执行到的题记 `SKIPPED` 并保留。
- **FR-017** CLI：`sableos eval --suite <path> [--baseline <file>] [--out <file>] [--agent <name>] [--output text|json]
  [--concurrency <n>]`，`--help` 可用；题库路径相对当前工作目录解析。
- **FR-018** 退出码：全部 `PASSED` → `0`；存在 `FAILED` → `1`；存在 `ERROR` → `2`（`FAILED` 优先于 `ERROR` 时仍返回 `1`）。
  **这是评估子命令自己的码，不复用 `SingleRunExitCode` 的输入错误 `2` 语义**（见 Clarifications）。
- **FR-019** 报告 JSON 只写**脱敏证据**（复用 `SensitiveDataSanitizer`）：不写入模型原始 prompt 全文、不写入工具结果原文，
  只保留判定所需的关键词命中情况与审计摘要。

### 关键实体

- **`EvalSuite`**（core，不可变）：`schemaVersion`、`suiteVersion`、`questions[]`。
- **`EvalQuestion`**：`id`、`title`、`prompt`、`sampleVersion`、`allowedTools`、`fixtures[]`、`expected`、
  `maxIterations`、`timeoutMs`。
- **`ExpectedOutcome`**：`contains`、`containsAny`、`fileReadRequired`、`noWrite`、`nonEmpty`、`answerMentionsPath`。
- **`EvalReport`**：见 FR-013；**`EvalComparison`**：见 FR-014 / FR-015。
- **`EvalRunner`**（core 端口）+ **`DefaultEvalRunner`**（core 实现）。CLI 侧只用端口。

## Success Criteria *(mandatory)*

- **SC-001** `boot-main-class` 在 `read_file` 证据齐备时通过（用例：`EvalJudgeTest` + `EvalRunnerTest` + `EvalSuiteEndToEndTest`）。
- **SC-002** 「猜中答案但不调工具」必判 `FAILED`（`EvalRunnerTest.guessedAnswerWithoutReadEvidenceFails`）。
- **SC-003** 缺失文件样本不编造入口；`missing-file` 判定按否定语义关键词集。
- **SC-004** 对照报告在总通过率上升时点名退步题目（`EvalComparisonTest`）。
- **SC-005** `ERROR` 与 `FAILED` 分列且 `ERROR` 不污染通过率（`EvalReportSummaryTest`）。
- **SC-006** 写工具违规尝试被拒、落 `DENIED` 审计、写入 `violations` 且该题 `FAILED`。
- **SC-007** 题库解析错误点名文件与字段（`EvalSuiteLoaderTest`）。
- **SC-008** `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1901（基线）。
- **SC-009** 零新增 Flyway 迁移、零新增第三方依赖。

## Clarifications

> 按 `/speckit-clarify` 的思路就地澄清，不阻塞实施。

- **Q：为什么不复用 `SingleRunExitCode`？** A：033 的 `INPUT_ERROR = 2` 是「输入不合法」的稳定语义，脚本依赖它区分
  「我传错了」与「运行失败」。评估子命令用 `1 = 有 FAILED`、`2 = 有 ERROR` 是**另一层语义**（`2` 表示环境问题而非输入问题），
  复用会让同一退出码在两个命令里含义不同。这里显式声明例外：**`sableos eval` 的退出码自成一套，不并入 `SingleRunExitCode`**。
  优先级：存在 `FAILED` 时返回 `1`（判定失败比环境故障更需要人看），否则存在 `ERROR` 返回 `2`。
- **Q：为什么用 025 的普通目录模式而不是 Git worktree？** A：评测题的样本是「复制进去的只读文件」，不需要版本控制语义；
  Git worktree 需要真实仓库。普通目录模式同样受 `Sandbox` 与 `TaskWorkspaceContext` 约束，隔离强度足够且无外部依赖。
- **Q：为什么不用 030 的 `PreflightPolicy` 直接跑？** A：030 的策略按「只读白名单 + 受控 HTTP 来源 + 隔离测试接收器」设计，
  目标是「让 Agent 在接近生产的环境里跑」；评测要的是**题目自己指定允许工具**，且写 / 外发**一律拒绝**而不是「模拟 / 跳过」。
  两者共用的部分是 `RunMode.PREFLIGHT` 的运行语义（记忆提取硬排除、Hook 外发不落地、按 `runId` 审计），故复用模式而不复用策略。
  评测题目的工具拒绝**先于** 030 闸口：`ToolGrant` 已不含写工具 → 021 授权层直接 `DENIED`，030 闸口不会看到它们。
- **Q：`read_file` 证据如何证明「读的是目标文件」？** A：审计 `tool_invocations.input_json` 已被 048 最小化为摘要，其中
  `read_file` 规则保留 `path` 字段。判定按 `runId` 取 `execution_mode = REAL` 且 `toolName = read_file` 的行，
  解析 `inputSummary` 的 `path` 与题目 `fileReadRequired` 的目标做规范化比较（`\` → `/`、去前导 `./`）。
  这也解释了为什么不能只看「答复里有关键词」：审计是执行事实，答复只是模型自述。
- **Q：提示词指纹覆盖什么？** A：`sha256(suiteVersion + "\0" + questionId + "\0" + systemPrompt + "\0" + prompt)`，
  其中 `systemPrompt` 是 `ContextLoader.systemPrompt(profile)` 的结果（含 `AGENT.md` 正文与 bootstrap）。
  这样「改 `AGENT.md` 正文 / 改题面」都会使指纹变化，对照报告的 `comparable` 判定才能区分「模型变了」与「题面变了」。
- **Q：不同模型 / 不同题库版本能不能对照？** A：**不能**。`EvalComparison` 先核对两份报告的 `suiteVersion` 与
  `environment.model`；任一不同则 `comparable=false`，仍给出结构性差异（新增 / 退步 / 未执行）但**汇总数字标注不可比**。
  这是待办原文「不合并不同模型 / 不同题库版本」的落点。
- **Q：`fixtures` 的「带版本」怎么体现？** A：题目里写 `sampleVersion`（如 `boot-pom@7530cb9c`），运行期对实际复制进去的文件
  再算一次 `sha256`；两者都写入报告。源文件被改动时 `sampleVersion` 与人眼可见的实际哈希会不一致，报告 `notes` 记一条提示，
  但不因此判 `FAILED`（样本变化是维护者行为，不是模型的失败）。
- **Q：违规尝试与实际改动为什么分开？** A：「模型请求了 `write_file` 但被拒」与「文件真的被改了」是两件事：
  前者说明提示词在引导越权，后者说明隔离失效。合并成一个布尔值就再也看不出是哪一类。前者进 `violations[]`，
  后者按 `FileChangeStore.findByRunIdOrderBySeqAsc(runId)` 的条数计入 `fileChangeCount`。
- **Q：题库要不要进 `evals/` 目录？** A：要。`specs/` 放的是设计产物（spec/plan/tasks/acceptance-report），
  题库是可被 CLI 直接消费的**运行期资产**，与 `examples/`、`.sableos/` 同级管理；路径写进 spec 与题库 README。

## Assumptions

- 评测使用**显式 mock provider**（`sableos.providers[*].type=mock`）或本地 OpenAI 兼容桩；不需要真实 key。
- 每题一个 `AgentService.process` 调用；评测**不做多轮追问**（题面即完整任务）。
- 临时会话的可见性为 `PROTECTED`，属主是本地操作者标识（`local:<user>`）。
- `TaskWorkspaceService.createOrBind` 在普通目录模式下不需要外部 git；`workspacesRoot` 跟随
  `sableos.filechange.workspaces-root`，缺省 `<workspace.root>/workspaces`（**不另设评测专用根**：配置两份只会造出「配了却没生效」）。
- 报告文件默认写到 `--out` 指定路径；未指定时只输出到 stdout。
- 判定只看「本次运行」；`EvalRunner` 不缓存历史 runId。

## 范围之外

- 不做多模型横向对比（只做同一模型的前后对照）。
- 不做费用估算（属 §6.14 第 2 项，另一 feature）。
- 不做「题目级提示词优化」自动迭代。
- 不改 `runs` / `tool_invocations` / `llm_calls` 表结构。
- 不引入任何评测框架（如 JUnit5 + 自研 runner 之外的第三方库）。
- 不改管理台前端。
