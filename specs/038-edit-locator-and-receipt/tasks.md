# Tasks — 文件编辑定位与回执（038-edit-locator-and-receipt）

**Status**: 全部完成

> 两条需求都集中在 `FileEditTransformer` 与 `FileTools` 的 `editFile` 路径，串行实现即可，不必拆分并行。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`FileEditTransformer.applyEdit` 的三种失败分支与文案、`applyMultiEdit` 的逐条失败路径、`FileTools.editFile` 的 `ContentTransformResult` 回执（当前只有「已编辑: <path>」）、`read_file` 的行号口径。确认**无新增 Flyway 迁移**、**无新增第三方依赖**。

## 2. US1 — 匹配失败给出可操作提示（P1，FR-001 ~ FR-004）

- [x] T002 [US1] 新增行级候选定位：旧文本首行 strip 后在文件中逐行比对，收集候选行号（上限 5）。
- [x] T003 [US1] 三种失败分支给出不同且可操作的文案：
  - 首行有候选、整段不符 → 候选行号 + 「先用 `read_file` 回读这段，从源码重新选取旧文本」
  - 多处命中 → 各匹配行号 + 「扩大前后文直到唯一」
  - 无候选 → 明确「未找到」，与上两种区分
- [x] T004 [US1] 失败路径零写入：所有分支都在 `applyEdit` 抛异常、调用方不写盘，补断言守住。
- [x] T005 [US1] `multi_edit` 的逐条失败复用同一套定位，不另写一份。

## 3. US2 — 成功回执报告修改位置（P2，FR-005 ~ FR-007）

- [x] T006 [US2] 计算并返回：替换前起始行 / 结束行、旧片段行数、新片段行数。
- [x] T007 [US2] 回执文案简洁且结构固定，便于模型解析；标明 1 起算、可直接用于 `read_file`。
- [x] T008 [US2] `multi_edit` 的回执同步给出每条编辑的位置（保持既有「全批成功才写入」语义不变）。

## 4. 验收

- [x] T009 测试：三种失败情形各一条，断言提示互不相同、候选行号正确、失败后文件逐字节不变。
- [x] T010 测试：单行扩为多行、多行缩短两种替换，断言回执行数与实际 diff 一致，并能据此回读到替换后内容。
- [x] T011 回归：`multi_edit` 既有契约与 `FileToolsTest` 全部用例不受影响。
- [x] T012 全量 `mvn -B clean verify` 全绿；无新增依赖。
- [x] T013 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.10 的勾选与落点，`spec.md` 状态改为 Implemented，`AGENTS.md` §10 补索引。
