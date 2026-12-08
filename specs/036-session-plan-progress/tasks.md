# Tasks — 会话任务计划与进度（036-session-plan-progress）

**Status**: 待实现

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-013 拆分。US1 纯前端、US2 纯后端工具、US3 是文档与提示词约定，
> 三者**互不冲突，可并行**。US1 与 US2 都要读同一份清单，但不共享代码。

## 1. 开工与依赖（H0）

- [ ] T001 核对前置：024 的 `SessionTodoStore` / `SessionTodoItem` / `GET /api/v1/sessions/{sessionId}/todos`（含 401/403/404 语义与归档会话按权回看）、018 的运行事件机制、021 的 `@ToolAttributes` 与 `ToolSandboxWiringTest.EXEMPTIONS`。确认**无新增 Flyway 迁移**、**无新增后端读接口**。

## 2. US1 — 在会话页看到任务进度（P1，FR-001 ~ FR-005）

- [ ] T002 [US1] `types/api.ts` 补 `SessionTodoView` / `TodoItemView` 类型；`api/endpoints.ts` 补 `getSessionTodos(sessionId)`。
- [ ] T003 [US1] 新建 Todo 展示组件（或并入 `SessionsPage` 侧栏），展示内容、状态与进行中项的 `activeForm`；空清单走 `EmptyState`。
- [ ] T004 [US1] 接入 `SessionsPage.vue`：打开 / 切换会话时加载；切换时先清空上一会话数据（FR-004）；订阅既有运行事件，在 `todo_write` 成功后刷新（FR-002，不新增轮询）。
- [ ] T005 [US1] 文案走 `t()` 并补 `en.ts`；`npx vue-tsc --noEmit` 零错误。**不要**跑 `npm run build`、不要改 `static/admin/**`（由协调者统一重建）。

## 3. US2 — Agent 接续长任务时读回清单（P2，FR-006 ~ FR-009）

- [ ] T006 [US2] `TodoTools` 增加只读工具（建议名 `read_todos` / `todo_read`，以 `@Tool` 注解为准），无入参或仅可选过滤，返回当前会话清单快照；`@ToolAttributes(readOnly = true, sideEffectClass = READ_ONLY)`。
- [ ] T007 [US2] 空清单返回明确空结果而非错误（FR-007）；会话隔离靠 `ToolExecutionContext` 的当前会话（FR-008）；执行落 `tool_invocations` 审计（FR-009）。
- [ ] T008 [US2] 进 `ToolSandboxWiringTest.EXEMPTIONS` 并写明理由（无涉外目标，与 021 `discover_tools`、028 `load_skill_body` 同类）。
- [ ] T009 [US2] 测试：读回已写入清单 / 空清单 / 跨会话隔离 / 只读不改状态 各一条。

## 4. US3 — 复杂任务使用可验收的计划步骤（P3，FR-010 ~ FR-013）

- [ ] T010 [US3] 在 Agent 指令模板（`AgentLoader` 默认骨架与 `examples/lesson31/agents/` 的 AGENT.md）中补计划约定：跨文件、多步验证的任务用 `todo_write`；每步写清动作与完成依据；完成依据未产生不得标完成；阻塞时写原因与替代路径；简单问题直接处理。
- [ ] T011 [US3] 补一份 Skill 示例（`.sableos/skills/` 或 `examples/` 下），示范可验收的计划写法与反例。
- [ ] T012 [US3] 不修改宪章（`.specify/memory/constitution.md`）；只在 Agent 指令与 Skill 层约定。

## 5. 验收

- [ ] T013 管理台：多轮任务清单实时更新、清空空态、切换无残留、归档可回看。
- [ ] T014 Agent：写入部分完成计划 → 重启进程 → 继续同一会话 → 读回原清单并接着做。
- [ ] T015 场景：跨文件分析 / 首次查找失败改走替代 / 简单查询，三种表现符合 FR-010 ~ FR-013。
- [ ] T016 全量 `mvn -B clean verify` 全绿；`vue-tsc` 零错误；`static/admin/**` 由协调者重建后核对。
- [ ] T017 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.7 的勾选与落点，并在 `spec.md` 状态改为 Implemented。
