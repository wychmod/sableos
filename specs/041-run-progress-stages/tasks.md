# Tasks — 运行阶段提示与流式正文交接（041-run-progress-stages）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-020 拆分。US1（事件）是 US2（阶段文案）的前置；
> US3（截断）与 US4（正文交接）互相独立。每一步都能单独跑测试。

## 1. 开工与基线（H0）

- [x] T001 核对现状：`RunEventType` 无 `MODEL_REQUESTED`；`ReActLoop.modelStep` 是唯一非恢复模型调用点；
      `ToolExecutor.emitFinished` 已带 `truncated`；`RunEventRenderer` 未处理 `truncated`、DETAIL 未区分审批阶段；
      `RunProgressPanel` 无 `stage` / `truncated`；`SessionsPage` / `AgentDetailPage` 运行结束后 `liveText` 未收起。
      确认**无新增 Flyway 迁移**（当前最高 V20）。

## 2. US1 — `MODEL_REQUESTED` 事件（P1，FR-001 ~ FR-005、FR-019）

- [x] T002 [US1] `RunEventType` 新增 `MODEL_REQUESTED`，位于 `RECOVERY_STAGE` 与 `RUN_TERMINAL` 之间；
      `isTerminal()` 保持只对 `RUN_TERMINAL` 为真。
- [x] T003 [US1] `ReActLoop.modelStep`：预算组装成功后、`providerService.chatStream` 之前发
      `MODEL_REQUESTED`（负载 `turn`）；恢复路径经新回调在每次物理尝试前发。
- [x] T004 [US1] `ProviderRecoveryCoordinator` 增加「前置回调」重载（`Runnable`/`IntConsumer` 语义），
      既有四参 `executeModelStep` 行为不变（默认无操作）。
- [x] T005 [US1] 无 `RunContext` / 无 `RunEventSink` 时静默跳过；`BudgetExceededException` 路径零发布。

## 3. US2 — CLI 阶段文案（P2，FR-006 ~ FR-011）

- [x] T006 [US2] `RunEventRenderer.onEvent` 增加 `MODEL_REQUESTED` 分支：DETAIL 打印「正在请求模型」。
- [x] T007 [US2] DETAIL 下 `TOOL_STARTED` 文案改「正在处理工具请求」（保留工具名 / 参数摘要 / TTY 配色）；
      COMPACT 保持 `[工具] X 执行中...`。
- [x] T008 [US2] `RUN_WAITING` 按 `interactionType` 区分「等待审批」/「等待输入」。
- [x] T009 [US2] `RUN_RESUMED` 按 `decisionStatus` 区分「已批准执行」/「已拒绝」/「继续执行」。

## 4. US3 — 截断标记（P3，FR-012 ~ FR-014）

- [x] T010 [US3] CLI DETAIL 在 `TOOL_FINISHED.truncated=true` 时摘要后追加「预览已截断」。
- [x] T011 [US3] `ToolProgress` 增加 `truncated: boolean`，两个页面从 `TOOL_FINISHED` 投影。
- [x] T012 [US3] `RunProgressPanel` 工具条目在 `truncated` 为真时渲染「预览已截断」标签。

## 5. US4 — 运行结束后正文交接（P1，FR-015 ~ FR-018）

- [x] T013 [US4] `RunProgressPanel` 增加 `textVisible`（默认 true）与 `stage` 两个 prop；`stage` 非空时
      在状态标签旁展示阶段文案，`textVisible=false` 时不渲染正文。
- [x] T014 [US4] `SessionsPage.vue`：`sendMessage` 记录本次 `liveText` 快照；刷新成功后按
      「历史中存在正文等价助手消息」决定收起；刷新失败或运行未 `COMPLETED`/`partial` 时保留。
- [x] T015 [US4] `AgentDetailPage.vue`：同口径（`loadSession` 返回是否成功并复用同一判定函数）。

## 6. 前端构建与文案

- [x] T016 新增中文文案的英文条目（`en.ts`）；零 `v-html`。
- [x] T017 `cd sableos-web/src/main/frontend && npm ci && npm run build`，产物写入
      `sableos-web/src/main/resources/static/admin/**` 并入库。

## 7. 验收与文档

- [x] T018 后端测试：`ReActLoopModelRequestedTest`（发布 / 时序 / 预算超限零发布 / 无上下文跳过）、
      `ProviderRecoveryCoordinatorTest` 增补（恢复路径每个尝试前都发）。
- [x] T019 CLI 测试：`CliRunEventRenderingAndInputTest` 增补阶段文案、PLAIN 无 ANSI、截断标记。
- [x] T020 全量 `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线 1683。
- [x] T021 出 `acceptance-report.md`：验收结论、用例数、命令与结果、三场景矩阵（正常 / 刷新失败 / 中断）。

## 完成判据

- `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 1683；
- `npm run build` 零错误，`static/admin/**` 已重建并入库；
- 三份 spec-kit 产物 + `acceptance-report.md` 已出；
- 无新增 Flyway 迁移。
