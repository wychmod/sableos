# 验收报告 — CLI 支持单轮指定已绑定的 Skill（051）

**Feature**: `051-cli-skill-selection` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-13

**分支**: `wychmod/spec-051`（worktree `spec-051`，基线 `05b4e5f`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `SkillSelection`（`normalize` 语法层 + `checkBindings` 绑定层 + 稳定错误码）；`SkillFocusPrompt`（固定段落渲染、脱敏、单行化、200 字符截断、撤绑定跳过）；`ContextLoader.boundSkillNames(agentName)`；`RunContext.selectedSkills`（不可变，默认空，返回只读副本）；`SingleRunRequest.skills` + 旧 6 参兼容构造 + `stageOneInputError` 语法校验；`SingleRunError.SKILL_NOT_BOUND`；`DefaultSingleRunService` 在 `openOwned`/`accept` 之前做绑定校验，`drive` 前把名单挂到本轮 `RunContext`；`PromptBuilder` 两条组装路径（`build` 与 `mandatorySections`）在系统指令段末尾追加注入段 |
| channel-cli | `CliChatOptions.skills`（旧 10 参兼容构造 + `--select` 冲突在紧凑构造器拒绝）；`CliChannelDependencies.contextLoader`（旧 7 参兼容构造）；`CliChannel` 启动前绑定校验（`--session` 用只读 `SessionManager.get` 取所属 Agent）、`SkillTurnState.consume()` 首轮取走、空行不消费、缺协调器 fail-closed |
| cli | `ChatCommand` / `RunCommand` 新增 `--skill`（Picocli `split=","` 且可重复）；`RunCommand.validateStageA` 9 参重载（旧 8 参保留），返回归一后名单；阶段 A 零 Spring、零文件读取 |
| boot | `AgentConfiguration.singleRunService` 注入 `ContextLoader`；`SableOsRuntime.cliChannel` 注入 `ContextLoader` |

未新增 Maven 模块、未新增第三方依赖、未改 `pom.xml`、未触碰前端 `static/admin/**`、未改 `AGENTS.md` / 宪章 / `docs/reports/**`。

## 2. 关键设计口径

### 2.1 为什么挂在 `RunContext` 而不是 `Session`

「只对当前任务有效」如果落在会话上，就必须在发送后主动清空——而「记得清空」是每个新增分支都可能漏掉的义务。挂在
`RunContext` 上则是**结构保证**：一个运行生命周期结束作用域即失效，下一次用户输入拿到的是全新的 `RunContext`，
`selectedSkills` 默认空表。顺带满足 FR-010：注入永远不进 `sessions.messages_json`。

跨线程传播不需要新增设施：`RuntimeContextSnapshot` 本来就携带整个 `RunContext`，因此没有第七份快照，也没有
`InheritableThreadLocal`。

### 2.2 校验分两层，位置由成本决定

| 层 | 实现 | 位置 | 为什么在这 |
| --- | --- | --- | --- |
| 语法（安全名 / 空白 / 上限 8 / 去重） | `SkillSelection.normalize` | `sableos run` 阶段 A（零 Spring）+ `SingleRunRequest.stageOneInputError` | 零文件 IO：`../escape`、超 64 字符这类输入不该以「拉起容器」为代价才被拒 |
| 绑定（软链 + 真实根边界 + `SKILL.md`） | `SkillSelection.checkBindings` | `DefaultSingleRunService.execute` 的会话校验之后、`openOwned` 之前；chat 在 `openConversation` 之前 | 需要读盘，但必须早于任何会话 / 运行 / 审计行 |

会话校验刻意放在 Skill 校验**之前**：会话不存在 / Agent 不匹配是更前置的事实，先报它们才不会把两件事混成
「Skill 未绑定」。

### 2.3 注入点的位置与理由

追加在系统指令段末尾（「当前时间」之后、记忆与摘要之前）。它属于「本轮怎么干」的系统指令，不是历史；也不能插在
`CURRENT_TASK_MARKER` 与用户原文之间——那条配对关系必须保持原样。

`mandatorySections`（预算路径）同样在系统指令段构造时追加，因此注入文本计入 019 的「系统指令」必需段 token，窗口
过小时按既有 `BudgetExceededException` 整体快速失败，不静默截断（`PromptBuilderSkillFocusTest` 用 300/200 的极小
窗口钉住）。

### 2.4 注入文本按不可信处理

- Skill 名先过 `AgentStore.isValidName`，不合法**整条不注入**（入口已拦过，这是防未来别的调用方绕过）；
- 描述来自 `SKILL.md` frontmatter，注入前过 `SensitiveDataSanitizer`（凭据模式）+ `replaceAll("[\r\n]", "_")`
  单行化（**保持字面形态**，findsecbugs 只认这种写法）+ 200 字符截断；
- 校验后、组装前被撤绑定（软链删除 / 断链）→ `SkillNotBoundException` 只跳过该条并记 WARN，**不回退到任意路径读取**，
  也不阻断其余条目。

### 2.5 `--skill` 与 `--select` 冲突

`--select` 的 Agent 要到交互选择之后才知道，而「校验先于任何会话创建」要求 Agent 在启动时就确定。两者无法同时满足，
因此在 `CliChatOptions` 紧凑构造器与 `ChatCommand` 双重拒绝，与既有「`--select` 不能与 `--new` / `--session` 同时使用」
同一口径。

## 3. 验收矩阵

### 3.1 US1 — 点名已绑定 Skill 后模型先读它

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 端到端：注入 + 真读到正文 | `SkillSelectionEndToEndTest.selectedSkill_isReadByModel` | 真实 `ContextLoader` + `PromptBuilder` + `ReActLoop` + 脚本化 Provider；第一轮请求含「本轮点名的 Skill」「`load_skill_body`」「`report-format`」与描述；第二轮请求含 Skill 正文（证明模型真读到）；会话历史无注入段 |
| 段落形状 | `SkillFocusPromptTest.render_containsNameInstructionAndDescription` | 含名字、动作要求、描述，不以换行开头 |
| 顺序稳定 | `render_keepsInputOrder` | 名单顺序即渲染顺序 |
| 固定条数路径位置 | `PromptBuilderSkillFocusTest.build_injectsSkillFocusBeforeCurrentTask` | 系统提示 < 注入段 < `CURRENT_TASK_MARKER` |
| 预算路径位置 | `buildWithBudget_injectsSkillFocus` | `request().content()` 与 `messages().get(0).content()` 均含，且 `systemPromptTokens > 0` |

### 3.2 US2 — 未知 / 未绑定在请求模型前失败

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| `run` 未绑定 | `DefaultSingleRunServiceSkillTest.unboundSkill_isRejectedBeforeAnySideEffect` | `REJECTED`、exit 2、`SKILL_NOT_BOUND`；`verifyNoInteractions` 证明零会话 / 零运行 / 零模型 |
| 非法名 | `illegalSkillName_failsAtStageA` | `INVALID_ARGUMENT` |
| 超 8 个 | `tooManySkills_areRejected` | `INVALID_ARGUMENT` |
| 无 loader | `missingLoader_failsClosed` | `INVALID_ARGUMENT`，不静默放行 |
| 会话缺失优先 | `missingSessionWinsOverSkillCheck` | 报会话错误而非 Skill 错误 |
| 错误消息内容 | `SkillSelectionTest.checkBindings_rejectsUnboundName` | 含 Skill 名、Agent 名、「已绑定的 Skill 有：」与已绑定清单 |
| 无绑定 | `checkBindings_listsEmptySetExplicitly` | 「（无）」 |
| 清单截断 | `renderBound_truncatesLongList` | 超 20 个以「等 25 个」收尾 |
| 断链 / 普通目录不算绑定 | `checkBindings_brokenLinkIsNotBound` / `checkBindings_plainDirectoryIsNotBound` | 均拒绝 |
| chat 未绑定即退出 | `CliChannelSkillSelectionTest.unboundSkillStopsBeforeConversation` | 打印「Skill 未绑定」+ 名字 + 已绑定清单，**不含**「已连接 Agent」，`never().open(...)`、`never().process(...)` |
| chat `--session` 的 Agent 优先 | `sessionAgentWinsOverProfile` | 报 `agent-beta`（会话所属）未绑定，而不是按 `--profile` 的 `agent-alpha` 放行 |
| 缺协调器 fail-closed | `withoutCoordinatorFailsClosed` | 打印「无法承载本轮 Skill 点名」，`never().process(...)` |

### 3.3 US3 — 选择只对当前任务有效

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| chat 首轮 → 次轮 | `CliChannelSkillSelectionTest.skillAppliesToFirstTurnOnly` | `seen.get(0) == [report-format]`、`seen.get(1)` 为空；横幅含「仅对启动后的第一轮输入生效」 |
| 空行不消费 | `blankLineDoesNotConsumeSelection` | 两次空行后只有一条真实输入带点名 |
| 下一轮无注入 | `SkillSelectionEndToEndTest.nextRunWithoutSelectionHasNoInjection` | 第一轮含注入段、第二轮不含 |
| `--session` 不存在 | `CliChannelSkillSelectionTest.missingSessionIsReportedAndNothingIsCreated` | 报「会话不存在」，`never().open(...)` |

### 3.4 US4 — 组合参数与既有行为不回归

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 不传 `--skill` 逐字节一致 | `PromptBuilderSkillFocusTest.runContextWithoutSelection_isByteIdentical` | 时间戳归一后与改动前字节相同 |
| 会话历史零改动 | `injection_doesNotTouchSessionHistory` | 注入不进 `Session.messages()` |
| 无 `RunContext` 时不注入 | `withoutRunContext_noInjection` | 直接返回原始提示 |
| Picocli 重复 / 逗号 | `SkillOptionParsingTest.runParsesRepeatedSkill` / `runParsesCommaSeparatedSkills` | 两种写法等价，去重保序为 `[a,b,c]` |
| `--session` 组合 | `runAllowsSkillWithSession` | 解析通过，`sessionId` 保留 |
| 非法 / 空 token / 9 个 / 超长 | `runRejectsInvalidSkillsAtStageA` / `runRejectsOversizedSkillName` | 均 `INVALID_ARGUMENT` |
| 阶段 A 不改变输出口径 | `runStageAKeepsFormatAndTimeout` | `JSONL` 与 30s 保持，名单保留 |
| `--select` 冲突 | `chatRejectsSkillWithSelect` / `CliChannelSkillSelectionTest.selectAndSkillAreMutuallyExclusive` | 命令层与构造器层双重拒绝 |
| 既有用例 | `RunCommandTest` 13、`ChatCommandTest` 3、`CliChannelTest`、`CliRunEventRenderingAndInputTest` | **一行未改**，全绿 |

### 3.5 边界与安全

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 描述超 200 字符 | `SkillFocusPromptTest.render_truncatesAndFlattensDescription` | 截断且折叠为单行 |
| 描述含凭据 | `render_redactsCredentialsInDescription` | `[REDACTED]`，原文不出现 |
| 校验后撤绑定 | `render_skipsRevokedBindingWithoutFailing` | 整条跳过（不保留名字），其余条目照常 |
| 非法名绕过入口 | `render_skipsIllegalName` | 不注入 |
| 无 loader 仍点名 | `render_withoutLoaderStillNames` | 按名字渲染（入口已 fail-closed） |
| 超 8 个直接渲染 | `render_capsAtEight` | 最多 8 条 |

## 4. 测试计数

| 套件 | 数量 |
| --- | --- |
| `SkillSelectionTest`（core） | 14 |
| `SkillFocusPromptTest`（core） | 9 |
| `PromptBuilderSkillFocusTest`（core） | 6 |
| `DefaultSingleRunServiceSkillTest`（core） | 8 |
| `SkillSelectionEndToEndTest`（core） | 3 |
| `CliChannelSkillSelectionTest`（channel-cli） | 8 |
| `SkillOptionParsingTest`（cli） | 10 |
| 合计新增 | **58** |

## 5. 命令与结果

```text
mvn -q -B -o spotless:apply                        → 无差异
mvn -B -o verify -Dowasp.skip=true                 → BUILD SUCCESS（10 个模块）
```

| 指标 | 数值 |
| --- | --- |
| Surefire（`*/target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总，282 个文件） | **1959**，0 失败、0 错误、skipped 1（`ArtifactRetentionPostgresIT`，无 PostgreSQL 时 `assumeTrue`） |
| Failsafe（`*/target/failsafe-reports/TEST-*.xml`） | **8**，0 失败 |
| 基线（任务书给定） | Surefire 1901 + Failsafe 8 → **+58**，与新增用例数一致 |

## 6. 与既有约束的对齐

| 约束 | 落实 |
| --- | --- |
| 禁止 `synchronized` 包阻塞调用 | 新增代码零锁；`SkillTurnState` 是单线程局部对象 |
| 跨线程只经 `RuntimeContextSnapshot` | 复用既有快照（已携带 `RunContext`），未新增第七份 |
| 无 `InheritableThreadLocal` / 无第二个 `TaskDecorator` | 未触及 |
| `TraceIds` SpotBugs 抑制 | 未触碰 |
| CRLF 净化字面形态 | `value.replaceAll("[\r\n]", "_")` 原样保留在 `SkillFocusPrompt`、`SkillSelection`、`CliChannel` |
| 响应包封 5 字段 | 未改 web 层 |
| `ddl-auto` / Flyway | 零迁移、零 `ddl-auto` 改动，最高仍为 V20 |
| 前端 | 未运行 `npm run build`，未改 `static/admin/**`，无 `v-html` |
| 依赖 | 零新增，`pom.xml` 未改动 |
| `ArchitectureTest` | 全绿：端口与实现都在 core，未新增 `core → tool` / `core → channel-cli` 边 |
| SpotBugs | `sableos-core` **0 bug**（`BugInstance size is 0`，连续两次一致） |

## 7. 过程中的返工与噪声（如实记录）

1. **SpotBugs 4 条 → 0 条**。首轮 `verify` 报出：`SkillFocusPrompt` 的冗余空判（RCN）、`ReActLoop.promptBuilder`
   EI_EXPOSE_REP2、`DefaultSingleRunService.contextLoader` EI_EXPOSE_REP2、`RunContext.selectedSkills()` EI_EXPOSE_REP。
   - 冗余空判直接删掉（`readBoundSkillBody` 的返回值不可能是 null）；
   - `RunContext.selectedSkills()` 改为返回 `List.copyOf(...)`，是真实的口径收紧（不再把字段引用交给调用方）；
   - 余下两条属于依赖注入的误报。`DefaultSingleRunService` 构造器加了方法级 `@SuppressFBWarnings` 并写明 justification
     与撤销条件（与 `PromptBuilder` 既有构造器、`AgentLifecycleService` 同一先例）。
   - `ReActLoop.promptBuilder` 那条不是误报豁免掉的：它由「`PromptBuilder` 的**实例方法**里读 `contextLoader` 字段再传给
     `SkillFocusPrompt`」触发。改成**静态 helper 显式传 `loader`** 后告警自然消失，代码也更清楚——没有新增抑制。
2. **`AgentConfiguration` 参数错位**：注入 `ContextLoader` 时误把 `SensitiveDataSanitizer` 传到了
   `RunSummaryReader` 位，`mvn verify` 在 `sableos-boot` 编译期报「不兼容的类型」。已改为显式构造
   `AuditRunSummaryReader`（与 `SableOsRuntime` / `RunApiController` 既有默认装配一致）。
3. **forked VM 崩溃（环境噪声，非本改动）**：早期一次全量 `verify` 出现
   `The forked VM terminated without properly saying goodbye ... Crashed tests: AgentDefinitionFileTest`，dumpstream 为
   `'other' has different root`。单独跑该类 **9/9 通过**；随后两次全量 `verify` 均 `BUILD SUCCESS`，未复现。
   原因判断：Maven 本地仓库在 D:、工作区在 C: 的 Windows 环境问题，与 051 无关。
4. **工作区里的 `hs_err_pid*.log` / `replay_pid*.log`** 是上述崩溃留下的 JVM 本地日志，**未提交**（`.gitignore` 也未
   收录，留在工作区由协调者清理）。

## 8. 已知遗留

1. **chat 的 `--skill` 只作用于第一轮输入**：这是本规格的明确规定（Task 语义），不是缺陷；`sableos run` 每次调用都是
   独立一轮，因此不存在该限制。
2. **空行不消费点名**：启动后若第一条输入是空行，点名仍留给下一条真实输入；已有用例钉住。会话命令（`/` 开头）同样
   不消费。
3. **描述可读性**：Skill 描述读不出来（非撤绑定，如 `SKILL.md` 临时不可读）时按名字保留该条，模型仍可调
   `load_skill_body` 自行读取；记 WARN。
4. **Web / REST 入口不在范围**：本次只有 `sableos chat` / `sableos run`。

## 9. 待协调者处理

- `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §7.4 的勾选与落点；
- 若需在 `AGENTS.md` 补 051 的已落地索引行，由协调者统一处理（本任务未改 `AGENTS.md`）。
