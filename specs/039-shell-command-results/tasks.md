# Tasks — 命令执行结果与超时（039-shell-command-results）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-012 拆分。三个用户故事**同处 `ShellTools` 一个文件**，
> 因此串行推进：US1（结果结构与成败判据）→ US2（有界采集）→ US3（统一截止）。
> 每步结束都能单独跑 `mvn -B -pl sableos-tool test -Dtest=ShellToolsTest`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`ShellTools.shell` 的 `enforce` 位置、`DRAINER` 虚拟线程排空、`waitFor(timeout)`、
      `stdout.get()` 无界等待、`killTree` 顺序；`ShellToolsTest` 的四条现有用例；
      `SableToolContractTest.OPTIONAL_PARAMETERS` 与 `ToolAttributesClassificationTest` 对 `shell` 的断言；
      `ToolConfiguration.toolRegistry` 的 `new ShellTools(sandbox)` 装配点；`ToolListCommand.BUILTIN_TOOLS` 的 `shell` 一行。
      确认**无新增 Flyway 迁移**。

## 2. US1 — 结构化结果与成败判据（P1，FR-001 ~ FR-003、FR-010）

- [x] T002 [US1] `shell` 返回固定键 JSON：`exitCode`、`stdout`、`stderr`、`terminationStatus`
      （`EXITED` / `TIMED_OUT` / `INTERRUPTED`）、`stdoutTruncated`、`stderrTruncated`。键名固定、不做本地化。
- [x] T003 [US1] 成败只由退出码决定：0 → 成功（stderr 非空也算成功）；非 0 → `ToolFailureException`（不可重试），
      **失败信息必须包含 stdout 与 stderr 两路**，不得只带 stderr。
- [x] T004 [US1] 超时与中断同样返回结构化结果（`terminationStatus` 区分），超时保留已收集输出。

## 3. US2 — 双通道有界采集（P2，FR-004 ~ FR-006）

- [x] T005 [US2] 用有界读取替换 `readAllBytes`：每路保留头部 + 尾部两段，超出部分读入即丢弃（仍然排空）。
      上限来自配置，两路各自独立。
- [x] T006 [US2] 截断按通道分别标记；未超限的一路不得置位（`true`/`false` 严格对应）。
- [x] T007 [US2] 新增配置 `sableos.tools.shell.*`（超时与两路上限），经 `ToolConfiguration` 注入 `ShellTools`；
      保留 `ShellTools(Sandbox)`、`ShellTools(Sandbox, Duration)` 兼容构造器，默认超时仍为 30 秒。

## 4. US3 — 统一截止时间（P3，FR-007 ~ FR-009）

- [x] T008 [US3] 以 `System.nanoTime()` 起算一个 `deadline`，`waitFor` 用剩余时间，
      两路 future 的 `get(timeout)` 也用剩余时间；剩余 ≤ 0 即按超时处理，不再无界等待。
- [x] T009 [US3] 超时路径：先 `killTree`（子孙 → 自身），再以剩余/极小预算收集已读到的输出，
      结果标 `TIMED_OUT`；清理同样有界，不得在清理处阻塞。
- [x] T010 [US3] 中断路径保持既有语义（恢复中断位、杀进程树），但同样走结构化结果。

## 5. 测试与装配

- [x] T011 [US1] 测试：`exit 0` + stderr 警告 → `success=true` 且 stderr 可见；
      非零退出且详情只写 stdout → `success=false` 且 stdout 可见；三种终止状态可区分。
- [x] T012 [US2] 测试：双路大输出 → 命令正常结束、两路保留量有界、末尾内容可见、截断标记只落在超限通道；
      未超限通道不得标截断。
- [x] T013 [US3] 测试：超时命令 → 预算内返回、`TIMED_OUT`、已收集输出非空；
      「已退出但管道不关」用夹具模拟（例如父进程退出但派生进程仍持有管道），断言在预算内返回。
- [x] T014 回归：`ShellToolsTest` 四条既有用例（echo / 白名单拦截 / 非零退出 / 超时）语义不被削弱；
      `SableToolContractTest`、`ToolAttributesClassificationTest` 仍通过；`ToolListCommand` 的 `shell` 一行描述随结果结构更新。

## 6. 验收与文档

- [x] T015 全量 `mvn -B clean verify` 全绿；无新增第三方依赖。
- [x] T016 交回协调者：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.11 的勾选与落点、`AGENTS.md` §10
      由**协调者统一更新**（本任务不改这两处，避免并行分支冲突）。实现者请在完成报告里给出：三个待办各自的
      落点（类名 + 方法名 + 行号）、新增配置键与默认值、新增/改动的用例名与条数。

## 完成判据

- 三个 user story 各自的验收场景可独立演示；
- `ShellToolsTest` 覆盖 T011 ~ T014 列出的全部情形；
- 全量门禁绿；
- 不修改 `AGENTS.md`、`docs/reports/`、`static/admin/**`。
