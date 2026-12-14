# Implementation Plan: CLI 支持单轮指定已绑定的 Skill

**Branch**: `wychmod/spec-051` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/051-cli-skill-selection/spec.md`

## Summary

一条链路：**CLI 解析 `--skill` → 零 Spring 语法校验 → 运行前按目标 Agent 的绑定集合校验 → 本轮
`RunContext` 携带点名集合 → `PromptBuilder` 在系统指令末尾追加「先读这些 Skill」→ Provider 可见副本
→ 下一轮自然失效**。

1. **core（校验与上下文）**
   - `com.sableos.core.skill.SkillSelection`：静态工具类，负责语法（安全名、空白、上限 8、去重保序）与
     绑定校验（复用 `ContextLoader.inspectSkillBindings`），返回去重后的名单或固定中文错误消息。
   - `ContextLoader.boundSkillNames(agentName)`：按 031 同一套逐绑定解析，返回有效绑定的目录名（字典序）。
   - `RunContext`：新增 `selectedSkills`（不可变 `List<String>`，默认 `List.of()`），由入口在受理时显式设置；
     跨线程经既有 `RuntimeContextSnapshot` 传播（它已携带整个 `RunContext`），不新增第七份快照。
   - `com.sableos.core.prompt.SkillFocusPrompt`：把点名集合渲染为固定格式的系统指令附加段，含脱敏、200 字符
     截断与「撤绑定即跳过 + WARN」。
   - `PromptBuilder`：`build` 与 `buildWithBudget` 都在系统指令段末尾追加该段；无点名时**逐字节不变**。
   - `SingleRunRequest`：新增 `skills` 分量（`List<String>`，默认空）+ 旧 6 参兼容构造；`stageOneInputError`
     增加语法校验（用 `SkillSelection` 的语法部分，不读盘）。
   - `DefaultSingleRunService`：在 `SessionManager.openOwned` / `RunCoordinator.accept` 之前做绑定校验，
     失败返回 `REJECTED`（`SKILL_NOT_BOUND` / `INVALID_ARGUMENT`）；通过后把点名集合写入本轮 `RunContext`。
2. **channel-cli（交互 chat）**
   - `CliChatOptions` 新增 `skills` 分量（默认空）+ 旧 10 参兼容构造；`--skill` 与 `--select` 冲突在
     record 紧凑构造器与 `ChatCommand` 双重拒绝。
   - `CliChannelDependencies` 新增 `ContextLoader` 与 `SkillSelection` 之外的**只读校验依赖**：用
     `ObjectProvider` 不可用（channel-cli 是纯 core 依赖），因此直接新增 `ContextLoader contextLoader`
     分量（可空）+ 旧 8 参兼容构造。
   - `CliChannel.run(CliChatOptions, ...)`：`--session` 用只读 `SessionManager.get` 取所属 Agent；`--new` /
     粘性走 `--profile`；在 `openConversation` **之前**校验，失败打印原因并返回；通过后把点名集合交给
     `runTurn` → 在每个新 `RunContext` 上设置，**仅第一轮**（`AtomicReference<List<String>> pendingSkills`
     在首轮消费后清空）。
3. **cli（命令层）**
   - `RunCommand` 新增 `--skill`（`split=","`，`List<String>`），写入 `SingleRunRequest.skills`；
     阶段 A 传入语法校验。
   - `ChatCommand` 新增 `--skill`，写入 `CliChatOptions.skills`；`--select` 冲突提示。
4. **boot（装配）**
   - `AgentConfiguration.singleRunService(...)` 增加 `ContextLoader` 参数并传入 `DefaultSingleRunService`。
   - `SableOsRuntime.cliChannel(...)` 增加 `ContextLoader` 参数并传入 `CliChannelDependencies`。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。

**Primary Dependencies**: **零新增第三方依赖**；`sableos-channel-cli` / `sableos-cli` 已在 compile 依赖
`sableos-core`（`ContextLoader`、`SkillSelection` 都在 core）。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高 V20）。点名集合只存在于本轮 `RunContext`（内存），
不落库、不进 `AGENTS.md`、不改 `Profile`。

**Testing**: JUnit 5 + AssertJ + Mockito；新增 `SkillSelectionTest`（core，纯语法 + 真软链绑定）、
`SkillFocusPromptTest`（core，渲染 / 脱敏 / 截断 / 撤绑定跳过）、`PromptBuilderSkillFocusTest`（core，注入
位置与逐字节不变）、`DefaultSingleRunServiceSkillTest`（core，零模型调用 / 零会话 / 零运行）、
`CliChannelSkillSelectionTest`（channel-cli，两轮恢复）、`ChatCommandSkillOptionTest` /
`RunCommandSkillOptionTest`（cli，Picocli 解析与阶段 A）。

**Target Platform**: Linux / Windows / macOS 单机与 CI（软链用例在文件系统不支持时 `assumeTrue` 跳过，
与既有 `SkillBindingScannerTest` 同口径）。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每次 `--skill` 至多读 8 个 `SKILL.md` 的 frontmatter（一次运行一次，不进入每轮组装
热路径的热点判定：`PromptBuilder` 每轮都会渲染，但只在点名非空时才触碰文件，且只读 frontmatter 所需的
`SKILL.md`——与既有 `appendSkills` 同量级）。

**Constraints**:

- `ArchitectureTest` 红线：**不得**新增 `core → tool` / `core → channel-cli` 依赖边；`SkillSelection` 只依赖
  core 自身。
- 跨线程一律 `RuntimeContextSnapshot` 显式传播；**禁止 `InheritableThreadLocal`**；**不注册第二个
  `TaskDecorator`**。
- 不得用 `synchronized` 包阻塞调用：`SkillSelection` 与 `CliChannel` 的状态用 `ReentrantLock` / 不可变值。
- CRLF 净化保持 `value.replaceAll("[\r\n]", "_")` 字面写法。
- 响应信封 5 字段契约与 `sableos run` 的 JSON 13 字段 / JSONL 唯一终态**零改动**。
- 不新增迁移；不改 `Profile` 语义；不改 021 授权 / 022 审批 / 028 绑定事实源。
- 前端零改动（本规格不涉及 `sableos-web`）。

**Scale/Scope**: 2 个新 core 类型 + 1 个 `ContextLoader` 只读方法 + 4 处既有类型扩展（`RunContext`、
`PromptBuilder`、`SingleRunRequest`、`CliChatOptions` / `CliChannelDependencies`）+ 2 个 CLI 选项 +
2 处装配接线 + 6 个测试类。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块、不新增依赖 |
| II. 自实现 ReAct 循环 | ✅ PASS | 只在提示组装层追加一段，不触碰 `ReActLoop` 调度 |
| III. Spring AI 只用一半 | ✅ PASS | 不触碰 `internalToolExecutionEnabled`；工具仍由 `ReActLoop` + `ToolExecutor` 独占调度 |
| IV. Provider 显式映射 | ✅ PASS | 不改 `ProviderService` |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 校验与渲染都在 core，工具与 028 路径零改动 |
| VI. 审计 day one 落库 | ✅ PASS | 校验失败时不产生任何审计行（规格要求）；成功路径审计字段零变化 |
| VII. Sandbox 接口先行 | ✅ PASS | 不触碰沙箱 |
| VIII. 范围收敛 | ✅ PASS | 只是 CLI 提示层增强，不引入治理能力 |
| IX. 每个 US 可演示 | ✅ PASS | US1 / US2 / US3 分别由 core 与 channel-cli 用例演示；US4 由既有用例回归演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/051-cli-skill-selection/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── skill/SkillSelection.java                 # 新增：语法 + 绑定校验，固定中文错误消息
├── context/ContextLoader.java                # 修改：新增 boundSkillNames(agentName)（复用 031 解析）
├── run/RunContext.java                       # 修改：selectedSkills 分量（默认空，不可变）
├── run/SingleRunRequest.java                 # 修改：skills 分量 + 旧 6 参兼容构造 + 语法校验
├── run/DefaultSingleRunService.java          # 修改：受理前绑定校验 + 写入本轮 RunContext
├── run/SingleRunError.java                   # 修改：新增 SKILL_NOT_BOUND 稳定码
├── prompt/SkillFocusPrompt.java              # 新增：渲染注入段（脱敏 / 截断 / 撤绑定跳过）
└── prompt/PromptBuilder.java                 # 修改：两条组装路径末尾追加注入段

sableos-channel-cli/src/main/java/com/sableos/channel/cli/
├── CliChatOptions.java                       # 修改：skills 分量 + 旧 10 参兼容构造 + 冲突校验
├── CliChannelDependencies.java               # 修改：contextLoader 分量 + 旧 8 参兼容构造
└── CliChannel.java                           # 修改：启动前校验 + 首轮注入 + 首轮后清空

sableos-cli/src/main/java/com/sableos/cli/
├── command/RunCommand.java                   # 修改：--skill + 阶段 A 语法校验 + 请求字段
├── command/ChatCommand.java                  # 修改：--skill + 冲突提示 + 选项字段
└── SableOsRuntime.java                       # 修改：cliChannel 注入 ContextLoader

sableos-boot/src/main/java/com/sableos/boot/agent/AgentConfiguration.java  # 修改：singleRunService 注入 ContextLoader
```

**Structure Decision**: 沿用既有模块布局——校验与渲染都在 `sableos-core`（绑定事实源在那里），
CLI 入口只做参数解析与失败提示；`channel-cli` 只依赖 core，不引入 tool / boot 的边。

## 关键设计

### 1. 为什么校验分「语法」与「绑定」两层

语法校验（安全名、空白、上限、去重）**不读盘**，因此可以放在 `sableos run` 的阶段 A（零 Spring）：非法名字
不会拉起容器、不会创建 SQLite 连接。绑定校验必须读软链与 `SKILL.md`，只能放在运行期，但它仍然在
`SessionManager.openOwned` / `RunCoordinator.accept` **之前**——这是「零会话 / 零运行 / 零审计」的关键顺序。
交互 chat 同理：校验先于 `openConversation`。

### 2. 为什么点名集合挂在 `RunContext` 而不是 `Session`

`Session` 是持久化聚合（`sessions.messages_json`），任何挂在上面的字段都会被写进历史；而本规格要求「只对本轮
模型可见副本生效、历史零改动」。`RunContext` 是每轮运行的生命周期对象，天然满足「单轮」语义：

- `sableos run`：一个请求 = 一个 `RunContext`，点名集合在其上设置一次；
- `sableos chat`：每次用户输入由 `CliChannel.runTurn` 新建一个 `RunContext`，首轮设置、后续轮不设置，
  不需要「清空」动作。

`RuntimeContextSnapshot` 已把整个 `RunContext` 纳入跨线程安装（`RunContext.Scope`），所以并行工具派发与子运行
都能正确读到本轮点名集合，不用新增第七份快照。

### 3. 为什么注入放系统指令段末尾而不是「当前任务」段

- 「当前任务」段是用户消息原文的边界标记（019 / 020 的硬约定，`CURRENT_TASK_MARKER`），往里塞系统要求会让
  「任务边界」的含义漂移。
- 系统指令段是「本轮怎么干」的权威位置，且已是 019 的**必需段**——超预算时按既有规则快速失败，不会出现
  「用户名点了 Skill 但提示被静默截掉」。

顺序固定为 `…system prompt → 当前时间 → 【本轮点名 Skill 段】→ 记忆 → 摘要 → 历史 → 当前任务`。

### 4. 为什么用目录名而不是 frontmatter 声明名

`ContextLoader.readBoundSkillBody` 的 `skillName` 入参是**目录名**，且要求该目录是软链。若按声明名匹配，
会出现「校验通过的名字在运行期读不到」的死角。因此注入段与错误消息都只使用目录名，描述来自 frontmatter。

### 5. 失败语义与「零副作用」

| 场景 | 结果 | 副作用 |
| --- | --- | --- |
| 非法名字 / 超过 8 个 / 空 token | `INVALID_ARGUMENT`（run 退出码 2） | 零 Spring（`run`）、零会话、零运行、零审计 |
| 未知 / 未绑定 | `SKILL_NOT_BOUND`（run 退出码 2） | 同上；错误消息列已绑定集合 |
| 轻量上下文无 `ContextLoader` | `INVALID_ARGUMENT`，说明无法校验 | 拒绝，不静默放行 |
| 校验后撤绑定 | 跳过该条，WARN，其余照常注入 | 不阻断运行，不回退任意路径 |
| 不传 `--skill` | 与改动前逐字节一致 | 零行为变化 |

### 6. 交互 chat 的「只对第一轮」

`CliChannel.run(CliChatOptions, …)` 在循环外持有一个 `List<String> pendingSkills`（不可变副本）；`runTurn` 收到
非空 skills 时在本轮 `RunContext` 上设置，并在**运行结束后**把局部变量置空（不用字段、不用 `ThreadLocal`）。
空行在循环里 `continue`，不消费 pendingSkills——因此「启动后第一轮真实输入」才生效，符合规格的 Edge Case。

## Complexity Tracking

无宪章违例，无复杂度豁免。
