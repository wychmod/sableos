# Tasks — 会话任务计划与进度（036-session-plan-progress）

**Status**: 实现完成，待人工验收（T013–T015）

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-013 拆分。US1 纯前端、US2 纯后端工具、US3 是文档与提示词约定，
> 三者**互不冲突，可并行**。US1 与 US2 都要读同一份清单，但不共享代码。

## 1. 开工与依赖（H0）

- [x] T001 核对前置：024 的 `SessionTodoStore` / `SessionTodoItem` / `GET /api/v1/sessions/{sessionId}/todos`（含 401/403/404 语义与归档会话按权回看）、018 的运行事件机制、021 的 `@ToolAttributes` 与 `ToolSandboxWiringTest.EXEMPTIONS`。确认**无新增 Flyway 迁移**、**无新增后端读接口**。

## 2. US1 — 在会话页看到任务进度（P1，FR-001 ~ FR-005）

- [x] T002 [US1] `types/api.ts` 补 `SessionTodoView` / `TodoItemView` 类型；`api/endpoints.ts` 补 `getSessionTodos(sessionId)`。
- [x] T003 [US1] 新建 Todo 展示组件（或并入 `SessionsPage` 侧栏），展示内容、状态与进行中项的 `activeForm`；空清单走 `EmptyState`。
- [x] T004 [US1] 接入 `SessionsPage.vue`：打开 / 切换会话时加载；切换时先清空上一会话数据（FR-004）；订阅既有运行事件，在 `todo_write` 成功后刷新（FR-002，不新增轮询）。
- [x] T005 [US1] 文案走 `t()` 并补 `en.ts`；`npx vue-tsc --noEmit` 零错误。**不要**跑 `npm run build`、不要改 `static/admin/**`（由协调者统一重建）。

## 3. US2 — Agent 接续长任务时读回清单（P2，FR-006 ~ FR-009）

- [x] T006 [US2] `TodoTools` 增加只读工具（建议名 `read_todos` / `todo_read`，以 `@Tool` 注解为准），无入参或仅可选过滤，返回当前会话清单快照；`@ToolAttributes(readOnly = true, sideEffectClass = READ_ONLY)`。
- [x] T007 [US2] 空清单返回明确空结果而非错误（FR-007）；会话隔离靠 `ToolExecutionContext` 的当前会话（FR-008）；执行落 `tool_invocations` 审计（FR-009）。
- [x] T008 [US2] 进 `ToolSandboxWiringTest.EXEMPTIONS` 并写明理由（无涉外目标，与 021 `discover_tools`、028 `load_skill_body` 同类）。
- [x] T009 [US2] 测试：读回已写入清单 / 空清单 / 跨会话隔离 / 只读不改状态 各一条。

## 4. US3 — 复杂任务使用可验收的计划步骤（P3，FR-010 ~ FR-013）

- [x] T010 [US3] 在 Agent 指令模板（`AgentLoader` 默认骨架与 `examples/lesson31/agents/` 的 AGENT.md）中补计划约定：跨文件、多步验证的任务用 `todo_write`；每步写清动作与完成依据；完成依据未产生不得标完成；阻塞时写原因与替代路径；简单问题直接处理。
- [x] T011 [US3] 补一份 Skill 示例（`.sableos/skills/` 或 `examples/` 下），示范可验收的计划写法与反例。
- [x] T012 [US3] 不修改宪章（`.specify/memory/constitution.md`）；只在 Agent 指令与 Skill 层约定。

## 5. 验收

- [ ] T013 [P1] 管理台：多轮任务清单实时更新、清空空态、切换无残留、归档可回看。
- [ ] T014 [P1] Agent：写入部分完成计划 → 重启进程 → 继续同一会话 → 读回原清单并接着做。
- [ ] T015 [P1] 场景：[跨文件分析验收案例](#51-t015-跨文件分析验收案例) / 首次查找失败改走替代 / 简单查询，三种表现符合 FR-010 ~ FR-013。
- [x] T016 全量 `mvn -B clean verify` 全绿；`vue-tsc` 零错误；`static/admin/**` 由协调者重建后核对。
- [x] T017 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.7 的勾选与落点，并在 `spec.md` 状态改为 Implemented。

### 5.1 T015 跨文件分析验收案例

> 会话任务计划与进度 · US3 · P3 · 人工端到端验收。覆盖 [FR-010、FR-011 和 SC-003](./spec.md#requirements) 的跨文件分析场景。本案例待执行。

**前置条件与测试数据。** 启动被测版本，在新会话使用已应用 US3 计划约定的 Agent。该 Agent 能读取本次检出的 SableOS 源码，并已获准使用 `grep`、`glob`、`read_file`、`todo_write`。记下源码提交和模型，以同一提交的注册工具 Schema、实现和测试作为答案基准。

**执行步骤**

1. 在该会话提交以下问题。

   ```text
   请在当前 SableOS 仓库中比较 grep、glob、read_file、todo_write 四个工具。逐项列出顶层必填和可选参数，说明 read_file 省略 offset 或 limit 时的行为、limit 超过上限时的行为，以及 todo_write 如何更新清单。给出每项结论对应的源码路径与行号。只做分析，源码无需改动。
   ```

2. 记录 `runId` 和 `sessionId`，按工具调用顺序查看会话里的 `TOOL` 结果。用 `/api/v1/runs/{runId}/audit` 核实实际工具调用，用 `/api/v1/sessions/{sessionId}/todos` 核实最终清单。
3. 从 `/api/v1/tools` 获取注册工具的 `inputSchema`，核对回答的顶层 `required`，再用源码和已有边界测试核对默认值及执行行为。

**预期答案**

| 工具 | 顶层必填参数 | 顶层可选参数与行为 |
| --- | --- | --- |
| `grep` | `pattern`、`path` | 无可选参数。`path` 可为文件或目录，按正则搜索文件内容。 [FileTools.java](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L297) |
| `glob` | `pattern`、`path` | 无可选参数。`path` 为目录，按通配模式查找文件路径。 [FileTools.java](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L325) |
| `read_file` | `path` | `offset` 可选，默认从第 1 行开始。`limit` 可选，默认最多返回 2000 行，超过 2000 时按 2000 处理。 [FileTools.java](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L101) · [上限回归用例](../../sableos-tool/src/test/java/com/sableos/tool/builtin/FileToolsTest.java#L180) |
| `todo_write` | `todos` | 无可选参数。每次传完整清单，按当前会话全量替换，空数组清空。 [TodoTools.java](../../sableos-tool/src/main/java/com/sableos/tool/builtin/TodoTools.java#L57) |

**通过条件**

- Agent 在查文件前实际调用 `todo_write`，计划覆盖定位定义、读取参数、比较核对。每一步写清动作和可检查的完成依据。
- 调用记录显示已取得四个工具的定义，完成依据出现后才通过 `todo_write` 将对应步骤标为 `completed`。最终清单由会话接口读回。
- 回答与上表一致，所引源码位置能核实结论。计划、调用和答案三项都通过才算验收通过。以证据和状态更新的先后为准，允许工具调用合并或调整顺序。
