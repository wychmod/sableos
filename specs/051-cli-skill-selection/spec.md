# 功能规格 — CLI 支持单轮指定已绑定的 Skill

**Feature**: `051-cli-skill-selection`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §7.4 待补条目（任务书内联原文）：

> **在 CLI 支持单轮指定已绑定的 Skill。** 用户可以在提交任务时点名 Skill，程序在请求模型前检查当前 Agent
> 的绑定。校验通过后，在本轮提示中让模型先通过 `load_skill_body` 读取该 Skill 的说明。选择只对当前任务有效，
> 普通提问继续由模型按已绑定清单选择。

验收：已绑定的 Skill 可以点名，模型会收到本轮的阅读要求；未知或未绑定的名称在调用模型前提示；同一会话的
下一轮普通提问恢复自动选择。

## 背景与目标

Skill 绑定（028）的唯一事实源是 `/agents/<agent>/skills/<skill>` 下的受控相对软连接，运行期只有
`ContextLoader.systemPrompt` 里的「Skill 清单（名称 + 描述 + 路径）」和模型自主调用的 `load_skill_body`。
这带来两个现实问题：

- **用户无法在提交任务时点名**：想让模型本轮一定读某个已绑定 Skill，只能转述「请先读 xxx Skill」，模型可能
  跳过或读错名字；脚本（`sableos run`）也无法稳定表达「本轮必须按这个 Skill 做」。
- **只能在已绑定集合内选择**：任何点名都必须先过当前 Agent 的绑定校验，否则会变成绕过绑定事实源读任意
  `SKILL.md` 的入口。

本规格交付：`sableos chat` 与 `sableos run` 新增 `--skill`，**在请求模型之前**按当前 Agent 的绑定集合校验，
通过后只在**本轮模型可见提示**里追加一段「请先调用 `load_skill_body` 读取这些 Skill」的阅读要求。

三条硬边界：

1. **不是授权扩张**：点名不改变 `Profile` 语义、不新增工具权限；工具执行仍走 021 授权交叉，`load_skill_body`
   仍由 `ContextLoader.readBoundSkillBody` 强校验软链归属与越界。
2. **只改模型可见副本**：`sessions.messages_json`、`tool_invocations` 一字不动（与 044 同一纪律）。
3. **只对当前任务有效**：交互 chat 的 `--skill` 只作用于**启动后的第一轮**用户输入，发送即失效；下一轮普通
   提问回到「模型按已绑定清单自主选择」。

## Clarifications

### Session 2026-12-13

- **Q：`--skill` 的写法？** A：`--skill <name>` **可重复**，同时支持单次逗号分隔（Picocli `split=","`），
  例如 `--skill a --skill b` 与 `--skill a,b` 等价。两种写法混用也按并集处理。上限 **8 个**，同一次选择里
  重复出现的名称按**首次出现顺序去重**（大小写敏感，与软链名一致）。
- **Q：点名用哪个名字？** A：用**绑定目录名**（`skills/<name>` 的目录名），也就是 `load_skill_body` 的
  `skillName` 入参。`SKILL.md` frontmatter 里声明的 `name` 与目录名不一致时，以目录名为准——只认目录名能保证
  「校验通过的名字 = 运行期能读到的名字」，不会出现前端展示名与实际绑定名不一致的歧义。
- **Q：`--skill` 与 `--session` 冲突吗？** A：**不冲突**。`--session` 只决定历史载体，Skill 仍按**该会话实际
  Agent** 的绑定校验（不是命令行的 `--profile`）。会话不存在时按既有 `SESSION_NOT_FOUND` / 「会话不存在」路径
  失败，不进入 Skill 校验。
- **Q：`--skill` 与 `--select` 冲突吗？** A：**冲突，启动即拒绝**。`--select` 的 Agent 要到交互选择之后才知道，
  而「请求模型前校验、零会话/运行/审计行」要求校验必须先于任何会话创建；为保持该硬边界，禁止组合并给出明确
  提示（与既有 `--select` 不能与 `--new` / `--session` 同时使用的口径一致）。
- **Q：校验在哪里做、失败后有什么副作用？** A：分两层：
  - **语法层（零 Spring）**：`sableos run` 的阶段 A 与 `SingleRunRequest.stageOneInputError` 只做名字合法性
    （复用 `AgentStore.isValidName` 的安全名规则，即 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`）、空白、数量上限；
  - **绑定层（运行前）**：`sableos run` 在 `DefaultSingleRunService` 的 `SessionManager.openOwned` /
    `RunCoordinator.accept` **之前**校验；交互 chat 在 `openConversation` 之前校验（`--session` 用只读
    `SessionManager.get` 取 Agent）。失败即返回/退出：**零模型调用、零会话行、零运行行、零审计行**。
- **Q：交互 chat 的「下一轮恢复」怎么实现？** A：点名集合写在**本次运行**的 `RunContext` 上（每次用户输入都会
  新建一个 `RunContext`），本轮结束随运行上下文一起失效；下一轮新运行的 `selectedSkills` 为空，模型自然回到
  按绑定清单自主选择。不需要在 `CliChannel` 里维护可变的「待清空」状态，也就不存在忘记清空的风险。
- **Q：注入内容放在哪一段？** A：追加在**系统指令段末尾**（「当前时间」之后、「当前任务」之前），走
  `PromptBuilder` 的两条组装路径（固定条数 `build` 与预算 `buildWithBudget`）。它随之计入 019 的
  「系统指令」必需段 token，超预算时按既有规则整体快速失败，不做静默截断。
- **Q：注入内容是否可信？** A：不假定可信。Skill 名先过合法名校验（不合法一律不注入）；描述来自
  `SKILL.md` frontmatter，注入前经 `SensitiveDataSanitizer`（凭据模式 + CRLF 净化）与 **200 字符**截断。
  单个 Skill 在校验后被撤绑定（软链被删 / 断链）时**跳过该条并记 WARN**，绝不回退到任意路径读取，也不阻断
  其余已绑定 Skill 的注入。
- **Q：注入会进入会话或审计吗？** A：不会。注入只生成**模型可见副本**（`ProviderRequest.content` /
  structured system message）；`Session` 对象、`sessions.messages_json`、`tool_invocations.input_json` 与
  `llm_calls` 的既有字段都不写这段文字。
- **Q：`sableos run` 的 stdout 契约会变吗？** A：不变。JSON 仍固定 13 字段、TEXT 仍只输出答复正文、JSONL
  终态仍唯一。点名成功不产生任何额外 stdout 输出；错误走既有 `REJECTED` 视图（退出码 2）。
- **Q：没有装配 `ContextLoader` 的轻量上下文怎么办？** A：**fail-closed**。命令行点名了 Skill 但运行期拿不到
  绑定解析时，直接按 `INVALID_ARGUMENT` 拒绝（消息说明「当前环境无法校验 Skill 绑定」），绝不跳过校验直接
  放行。交互 chat 在缺少运行协调器（无法承载本轮上下文）时同样拒绝。

## User Scenarios & Testing

### 用户故事 1 — 点名已绑定 Skill 后模型一定先读它（P1）

作为提交任务的人，我希望在命令里点名一个已绑定的 Skill，本轮模型就被明确要求先读它，而不是靠我自己在正文里
转述。

**优先级依据** 这是本规格的核心价值；没有它，`--skill` 只是空参数。

**独立验收** 在临时工作区建一个带绑定软链的 Agent，用脚本化 Provider 跑一轮，断言发给模型的系统提示包含
Skill 名与 `load_skill_body` 阅读要求。

**验收场景**

1. 给定 Agent 已通过软链绑定 `report-format`，当以 `--skill report-format` 提交任务，本轮模型收到的提示包含
   「本轮用户点名 Skill：report-format」与「调用 `load_skill_body`」的要求。（FR-001、FR-008）
2. 同一轮里模型调用 `load_skill_body(skillName=report-format)` 仍由既有 028 路径返回正文。（FR-003）
3. 本轮结束后 `sessions.messages_json` 与既有用户消息逐字一致，注入段不在历史里。（FR-010）

### 用户故事 2 — 未知 / 未绑定名称在调用模型前失败（P1）

作为维护者，我不希望一个拼错的 Skill 名悄悄走完整轮模型调用，浪费额度并让结果不可解释。

**优先级依据** 与 US1 同批交付：校验缺失等于把「点名」变成无约束的自由文本。

**独立验收** 用 mock Provider 计数，断言未绑定名称的调用次数为 0，且错误消息同时点名 Skill 与 Agent 并列出
已绑定集合。

**验收场景**

1. 给定 Agent 未绑定 `unknown-skill`，当 `--skill unknown-skill`，`sableos run` 返回 `REJECTED`（退出码 2），
   Provider 调用 0 次，无会话 / 运行 / 审计行。（FR-004、FR-005、FR-006）
2. 错误消息含 Skill 名、Agent 名，以及「已绑定的 Skill 有：…」（无绑定时为「（无）」）。（FR-006）
3. 非法名字（如 `../escape`、超 64 字符）在阶段 A 即被拒，零 Spring、零文件读取。（FR-004）
4. 交互 chat 同样在进入对话循环前报错并退出，不创建会话。（FR-005）

### 用户故事 3 — 选择只对当前任务有效（P1）

作为日常使用者，我不希望开启一次 `--skill` 之后，后面每句话都被强行绑定在同一个 Skill 上。

**优先级依据** 「单轮」是本条待办的字面要求；不满足会永久改变 Agent 行为。

**独立验收** 用两轮脚本输入，断言第一轮的系统提示含注入段、第二轮不含。

**验收场景**

1. 给定 `sableos chat --skill report-format`，第一轮用户输入携带注入段。（FR-009）
2. 同一进程的下一轮普通提问，提示不含注入段、模型按已绑定清单自主选择。（FR-009）
3. 进程退出后不留下任何持久化的「默认 Skill」状态（不写 `AGENT.md`、不写库）。（FR-011）

### 用户故事 4 — 组合参数与既有行为不回归（P2）

作为既有用户，我要确保不加 `--skill` 时一切行为逐字不变，加 `--session` / `--new` 也不产生新的冲突。

**优先级依据** 回归底线：本功能是可选增强，不能让既有脚本或交互习惯变差。

**独立验收** 不传 `--skill` 跑既有 `RunCommandTest` / `CliChannelTest`，断言全部通过且请求对象与输出一致。

**验收场景**

1. 不传 `--skill` 时 `SingleRunRequest.skills()` 为空、模型提示与改动前逐字节一致。（FR-012）
2. `--skill a --session <id>` 校验的是该会话的 Agent，通过后正常继续会话。（FR-002、FR-013）
3. `--skill` 与 `--select` 组合被拒绝；`--skill` 重复 / 逗号混用按并集去重。（FR-007）

### 边界情况

- Skill 名大小写：按目录名精确匹配，不做大小写折叠（与软链名、`readBoundSkillBody` 一致）。
- 8 个以上名称、空 token（`--skill ""`、`--skill a,,b`）、纯空白 → 一律拒绝并说明。
- 同一名称重复给出 → 去重，不报错。
- 校验后、组装提示前软链被删 → 跳过该条并 WARN，其余照常注入。
- `sableos run --skill` 与 `--stdin` / `--output jsonl` 组合：不改变 stdout 契约与终态唯一性。
- 交互 chat 的 `--skill` 在第一轮输入为空行（未发送）时不消费；空行不触发运行，Skill 仍留给下一条真实输入。

## Requirements

### 功能需求

- **FR-001** `sableos chat` 与 `sableos run` 新增 `--skill <name>`，可重复且支持逗号分隔；一次选择去重后
  最多 8 个。
- **FR-002** 点名的 Skill 必须是**目标 Agent**（`run --agent`、chat 首轮的 `--profile` 或 `--session` 所属
  Agent）绑定集合中的**目录名**；未绑定 / 未知一律拒绝。
- **FR-003** 校验通过后，本轮模型可见提示追加「先调用 `load_skill_body` 读取说明」的固定段落；`load_skill_body`
  的既有绑定强校验不变。
- **FR-004** 名字语法校验（安全名规则、非空白、数量上限）在**零 Spring** 阶段完成；不合格返回
  `INVALID_ARGUMENT`（`sableos run` 退出码 2）。
- **FR-005** 绑定校验在**创建会话 / 受理运行之前**完成；失败时零模型调用、零会话行、零运行行、零审计行。
- **FR-006** 未绑定错误消息同时给出 Skill 名、Agent 名与「已绑定的 Skill 有：…」（脱敏、CRLF 净化、
  长度上限 500 字符）；`sableos run` 的错误码为 `SKILL_NOT_BOUND`。
- **FR-007** `--skill` 与 `--select` 冲突时启动即拒绝；不传 `--skill` 时所有既有行为不变。
- **FR-008** 注入段位于系统指令段末尾，包含：本轮点名的 Skill 名、`load_skill_body` 调用要求、每个 Skill 的
  截断描述（≤200 字符）。
- **FR-009** 交互 chat 的 `--skill` 只作用于**启动后的第一轮**用户输入；该轮结束后（新 `RunContext`）自然失效，
  下一轮恢复自动选择。
- **FR-010** 注入只影响 `ProviderRequest` 的模型可见副本；`Session`、`sessions.messages_json`、
  `tool_invocations`、`llm_calls` 的既有内容零改动。
- **FR-011** 不新增 Flyway 迁移、不新增依赖、不写 `AGENT.md`、不改 `Profile` 语义与工具授权。
- **FR-012** `SingleRunRequest` 增加 `skills` 分量并提供旧 6 参兼容构造；`CliChatOptions` /
  `CliChannelDependencies` 增加分量并提供旧构造，既有调用方零改动。
- **FR-013** `sableos run --skill` 与 `--session` 组合可用，绑定按 `request.agentName()` 校验（该名必须与会话
  所属 Agent 一致，既有校验不变）。
- **FR-014** 运行期拿不到 `ContextLoader`（轻量上下文）而用户点名了 Skill → fail-closed 拒绝。

### 关键实体

- **`SkillSelection`**（core `com.sableos.core.skill`）：语法与绑定校验的唯一实现，返回去重后的名字或
  固定中文错误消息。
- **`RunContext.selectedSkills`**（core `com.sableos.core.run`）：本轮点名的 Skill 名（不可变列表，默认空），
  随运行上下文跨线程传播（`RuntimeContextSnapshot` 已携带 `RunContext`，无需第七份快照）。
- **`SkillFocusPrompt`**（core `com.sableos.core.prompt`）：把点名集合渲染为系统指令附加段，负责脱敏、
  截断与「撤绑定即跳过」。
- **`ContextLoader.boundSkillNames(agentName)`**：按 031 同一套逐绑定解析，返回有效绑定的目录名（字典序），
  供错误消息与校验复用。

## Success Criteria

- **SC-001** 已绑定 Skill 被点名时，脚本化 Provider 捕获的请求正文含 Skill 名与 `load_skill_body` 要求；
  同一轮 `load_skill_body` 仍返回该 Skill 正文。
- **SC-002** 未绑定 / 未知 / 非法名字：Provider 调用计数为 0，无会话与运行行；错误消息含 Skill、Agent 与
  已绑定清单。
- **SC-003** 交互 chat 两轮输入：第一轮提示含注入段，第二轮不含；进程内无持久化状态残留。
- **SC-004** `--skill a,b`、`--skill a --skill b`、重复名、`--skill` + `--session`、超长名、9 个名字均有用例。
- **SC-005** 不传 `--skill` 时 `RunCommandTest` / `CliChannelTest` / `PromptBuilder` 既有用例逐条通过。
- **SC-006** `mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire 测试数 ≥ 1901（本分支基线）。

## Assumptions

- 绑定集合以 `ContextLoader.inspectSkillBindings` 的同一套解析为准（软链 + 真实根边界 + `SKILL.md`），
  与运行期 `readBoundSkillBody` 同源，不另建绑定表。
- 交互 chat 的「一轮」指一次非空用户输入触发的运行；空行不消费 `--skill`。
- `Skill` 描述文本可控性按「管理员导入的包」对待，仍需脱敏与长度上限，但不额外做 HTML/指令注入过滤。
- 提示注入计入 019 的系统指令必需段；窗口过小时按既有 `BudgetExceededException` 快速失败，不截断。
- Web 管理台与 REST API 不在本规格范围；本轮只有 CLI 两个入口。

## 范围之外

- 不做 `--skill` 的 Web / REST 入口，不改 021 授权与 022 审批。
- 不做「Skill 版本选择」（点名只按名字，版本仍是唯一 `ACTIVE`）。
- 不做跨 Agent 点名（只认目标 Agent 自己的绑定）。
- 不做 Skill 正文预加载：注入的只是「去读」的要求，正文仍按需由 `load_skill_body` 读取。
- 不新增 Flyway 迁移、不新增依赖、不改宪章。
