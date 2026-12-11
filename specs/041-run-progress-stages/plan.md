# Implementation Plan: 运行阶段提示与流式正文交接

**Branch**: `041-run-progress-stages` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/041-run-progress-stages/spec.md`

## Summary

三条待办共用同一份 018 事件流，但改动分属三层：

1. **后端（`sableos-core`）**：`RunEventType` 新增非终态 `MODEL_REQUESTED`；`ReActLoop` 在真正调用模型之前发一条（非恢复路径在预算组装后、`chatStream` 前；032 恢复路径在每次物理尝试前）。事件序号、`runId` / `sessionId` / `traceId` 仍由 `RunCoordinator.emit` 统一分配，`RUN_TERMINAL` 唯一性与 035 `summary` 负载零改动。
2. **CLI（`sableos-channel-cli`）**：`RunEventRenderer` 在 DETAIL 视图渲染「正在请求模型」/「正在处理工具请求」/「等待审批」/「已批准执行」/「已拒绝」，并在 `truncated=true` 时追加「预览已截断」；COMPACT 与 PLAIN 的既有输出不变。
3. **Web（`sableos-web/src/main/frontend`）**：`RunProgressPanel` 增加 `stage`、`textVisible` 与工具条目 `truncated`；`SessionsPage` / `AgentDetailPage` 在两处同口径地算出阶段值，并在「历史已载入本次回答」后收起 `liveText`，刷新失败 / 运行中断时保留。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；前端 TypeScript 5.7 `strict` + Vue 3.5。

**Primary Dependencies**: 零新增第三方依赖；零新增前端依赖（仍只有 `vue` + `vue-router`）。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高仍是 V20）。`MODEL_REQUESTED` 不落库，只走 018 进程内 `RunEventBus`。

**Testing**: JUnit 5 + AssertJ + Mockito（`ReActLoopModelRequestedTest`、`ProviderRecoveryCoordinatorTest` 增补、`CliRunEventRenderingAndInputTest` 增补）；前端由 `vue-tsc --noEmit`（`npm run build` 的前置）证明类型正确，逻辑分支写进 `acceptance-report.md`。

**Target Platform**: Linux / Windows / macOS 单机与 CI。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 每轮模型调用只多一条事件与一次 `ConcurrentMap` 查找；前端只多一次 `computed`。

**Constraints**:

- `ArchitectureTest` 红线：新增事件类型不进 `sableos-tool` / `sableos-web` 的依赖边。
- 无 `synchronized` 包阻塞调用；`RunEventRenderer` 仍用 `ReentrantLock` 串行化输出。
- CRLF 净化保持 `replaceAll("[\r\n]", "_")` 字面形态（本规格不改任何净化点）。
- 前端禁用 `v-html`；正文仍走既有零依赖 Markdown token 渲染器。
- `static/admin/**` 是入库构建产物，必须手工 `npm ci && npm run build`。

**Scale/Scope**: 1 个新枚举值、2 处后端发事件点、1 个 CLI 渲染器、3 个 Vue 文件 + 2 个页面组件。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块、不新增依赖；事件类型只是枚举值 |
| II. 自实现 ReAct 循环 | ✅ PASS | 事件从 `ReActLoop` 自身发出，不引入 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ PASS | 不触碰 `internalToolExecutionEnabled`；工具调度仍由 `ReActLoop` + `ToolExecutor` 独占 |
| IV. Provider 显式映射 | ✅ PASS | 不改 `ProviderService` 路由 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 只改 core 的 `run` / `react` / `recovery` 三个包与 channel-cli 的渲染器 |
| VI. 审计 day one 落库 | ✅ PASS | `MODEL_REQUESTED` 不影响 `llm_calls` 写入；审计口径零改动 |
| VII. Sandbox 接口先行 | ✅ PASS | 不触碰沙箱 |
| VIII. 范围收敛 | ✅ PASS | 纯运行时内核的呈现能力，不引入治理功能 |
| IX. 每个 US 可演示 | ✅ PASS | US1/2/3 由后端单测 + CLI 测试演示；US4 由 `acceptance-report.md` 的三场景矩阵演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/041-run-progress-stages/
├── spec.md              # 本特性规格（含 Clarifications）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── run/RunEventType.java                    # 修改：新增 MODEL_REQUESTED（排在 RUN_TERMINAL 前）
├── react/ReActLoop.java                     # 修改：modelStep 发 MODEL_REQUESTED
└── recovery/ProviderRecoveryCoordinator.java# 修改：物理尝试前调用可选前置回调（新重载）

sableos-channel-cli/src/main/java/com/sableos/channel/cli/
└── RunEventRenderer.java                    # 修改：DETAIL 阶段文案 + 截断标记

sableos-web/src/main/frontend/src/
├── components/RunProgressPanel.vue          # 修改：stage / truncated / text 收起
├── pages/SessionsPage.vue                   # 修改：阶段值、截断字段、正文交接
├── pages/AgentDetailPage.vue                # 修改：同上
└── i18n/messages/en.ts                      # 修改：新增文案英文条目

sableos-web/src/main/resources/static/admin/**# 重建产物
```

**Structure Decision**: 沿用既有 9 模块布局——后端能力在 `sableos-core`（事件与循环），CLI 呈现留在 `sableos-channel-cli`，管理台在 `sableos-web` 的前端源码 + 入库产物。

## Complexity Tracking

无宪章违例，无复杂度豁免。
