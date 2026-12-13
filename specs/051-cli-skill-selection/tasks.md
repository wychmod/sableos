# Tasks — CLI 支持单轮指定已绑定的 Skill（051-cli-skill-selection）

**Status**: 全部实现，全量门禁绿（Surefire 1959 + Failsafe 8）

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-014 拆分。US1 / US2 / US3 共用同一条链路
> （`SkillSelection` 校验 → `RunContext.selectedSkills` → `SkillFocusPrompt` → `PromptBuilder`），
> 因此串行推进：校验与上下文（Phase 2）→ 注入（US1）→ 拒绝路径（US2）→ 单轮语义（US3）→ 回归（US4）。

## 1. 开工与基线（H0）

- [x] T001 核对现状：绑定事实源是 `ContextLoader`（031 的 `inspectSkillBindings` 与 028 的
      `readBoundSkillBody` 同源解析），`PromptBuilder` 是本轮提示的唯一组装点（`build` 与
      `buildWithBudget` 两条路径），`sableos run` 的两阶段校验在 `RunCommand.validateStageA` 与
      `DefaultSingleRunService.execute`；确认**零新增 Flyway 迁移**（最高仍为 V20）。

## 2. 校验与上下文（Phase 2，阻塞其余全部）

- [x] T002 新增 `com.sableos.core.skill.SkillSelection`：`normalize`（安全名 / 空白 / 上限 8 / 去重保序）
      与 `checkBindings`（读盘绑定判定 + 固定中文错误消息 + 稳定错误码），零新增依赖。
- [x] T003 `ContextLoader.boundSkillNames(agentName)`：复用 031 的逐绑定解析，只返回有效绑定的目录名。
- [x] T004 `RunContext` 增加 `selectedSkills`（不可变，默认空）与读写方法；跨线程经既有
      `RuntimeContextSnapshot` 传播，**不新增第七份快照**。
- [x] T005 `SingleRunRequest` 增加 `skills` 分量与旧 6 参兼容构造；`stageOneInputError` 增加语法校验。
- [x] T006 `SingleRunError.SKILL_NOT_BOUND`：未绑定 Skill 的稳定错误码。

## 3. US1 — 点名已绑定 Skill 后模型先读它（P1，FR-001 / FR-003 / FR-008）

- [x] T007 新增 `com.sableos.core.prompt.SkillFocusPrompt`：固定段落（标题 + 动作要求 + 每 Skill 一行）。
- [x] T008 描述来源复用 `ContextLoader.readBoundSkillBody`；注入前经 `SensitiveDataSanitizer` + CRLF 净化 +
      200 字符截断；非法名不注入。
- [x] T009 `PromptBuilder.build` 与 `mandatorySections`（预算路径）都在系统指令段末尾追加；无点名时逐字节不变。
- [x] T010 注入只影响模型可见副本：`Session`、`sessions.messages_json`、`tool_invocations` 零改动。

## 4. US2 — 未知 / 未绑定在请求模型前失败（P1，FR-004 / FR-005 / FR-006 / FR-014）

- [x] T011 `DefaultSingleRunService`：绑定校验在 `SessionManager.openOwned` / `RunCoordinator.accept` **之前**；
      失败返回 `REJECTED`（退出码 2）。
- [x] T012 错误消息含 Skill 名、Agent 名与「已绑定的 Skill 有：…」（空集合为「（无）」，超 20 个以「等 N 个」收尾）。
- [x] T013 `CliChannel` 在 `openConversation` 之前校验；`--session` 用只读 `SessionManager.get` 取所属 Agent。
- [x] T014 无 `ContextLoader` 的轻量上下文：点名即 fail-closed 拒绝（不静默放行）；无运行协调器时 chat 拒绝发送本轮。

## 5. US3 — 选择只对当前任务有效（P1，FR-009 / FR-011）

- [x] T015 `CliChannel.SkillTurnState.consume()`：首轮取走并清空，后续轮为空——不靠字段 / `ThreadLocal`，
      不需要「记得清理」的分支。
- [x] T016 空行 `continue` 不消费点名；`/` 开头的会话命令也不消费。
- [x] T017 不写 `AGENT.md`、不写库、不改 `Profile` 语义：进程退出即无残留。

## 6. US4 — 组合参数与既有行为不回归（P2，FR-002 / FR-007 / FR-012 / FR-013）

- [x] T018 `CliChatOptions` 增加 `skills` 分量与旧 10 参兼容构造；`--skill` + `--select` 在紧凑构造器与
      `ChatCommand` 双重拒绝（`--session` / `--new` 不冲突）。
- [x] T019 `CliChannelDependencies` 增加 `contextLoader` 分量与旧 7 参兼容构造；`minimal()` 不变。
- [x] T020 `RunCommand.validateStageA` 增加 9 参重载（旧 8 参保留），返回归一后的名单；`--skill` 用
      Picocli `split=","`，可重复。
- [x] T021 装配接线：`AgentConfiguration.singleRunService` 与 `SableOsRuntime.cliChannel` 注入 `ContextLoader`。

## 7. 测试

- [x] T022 [core] `SkillSelectionTest` 14 条：语法（空 / 去重 / 空 token / 非法名 / 上限）、绑定（已绑定 /
      未绑定 / 断链 / 普通目录 / 无 loader / 清单截断）。
- [x] T023 [core] `SkillFocusPromptTest` 9 条：未点名、名字 + 动作 + 描述、顺序、截断与单行化、脱敏、
      撤绑定跳过、非法名、无 loader、超 8 个。
- [x] T024 [core] `PromptBuilderSkillFocusTest` 6 条：两条路径的注入位置、未点名逐字节一致、
      历史零改动、窗口过小时快速失败。
- [x] T025 [core] `DefaultSingleRunServiceSkillTest` 8 条：未绑定 / 非法名 / 超限 / 无 loader 四种拒绝的
      **零会话、零运行、零模型**；已绑定挂到本轮上下文；会话缺失优先。
- [x] T026 [core] `SkillSelectionEndToEndTest` 3 条：真实 `ContextLoader` + `PromptBuilder` + `ReActLoop` +
      脚本化 Provider，断言第一轮请求含要求、第二轮恢复、`load_skill_body` 真的读到正文。
- [x] T027 [channel-cli] `CliChannelSkillSelectionTest` 8 条：首轮 / 次轮、未绑定即退出、`--session` 的
      Agent 优先、会话不存在、空行不消费、不点名无横幅、无协调器 fail-closed、`--select` 冲突。
- [x] T028 [cli] `SkillOptionParsingTest` 10 条：重复 / 逗号 / 组合 / 非法名的 Picocli 与阶段 A 口径。
- [x] T029 回归：`RunCommandTest` 13 条、`ChatCommandTest` 3 条、`CliChannelTest` 与
      `CliRunEventRenderingAndInputTest` 既有用例**一行未改、全绿**。

## 8. 验收

- [x] T030 `mvn spotless:apply` + `mvn -B -o verify -Dowasp.skip=true` 全绿（Surefire 1959 + Failsafe 8，
      按 `TEST-*.xml` 的 `tests` 属性汇总；基线 1901 + 8，新增 58 条）。
- [x] T031 出 `acceptance-report.md`：验收结论、用例数、命令与结果、四组验收矩阵。

## 完成判据

- `mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire 测试数 ≥ 1901（基线）；
- 四件产物（spec / plan / tasks / acceptance-report）齐全；
- 零 Flyway 迁移、零新依赖、`sableos run` 的 JSON / JSONL 契约零改动。
