# Tasks — shell 实时发布脱敏后的命令输出（045-shell-live-output）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-018 拆分。US1 / US2 / US3 / US4 共用同一个发布管线
> （`ToolOutputContext` → `StreamingOutputPump` → `RunEventToolOutputPublisher`），因此串行推进：
> 端口与装配（Phase 2）→ 切分与脱敏（US1 / US2）→ 上限（US3）→ 尾段（US4）→ 渲染（CLI / Web）。
> 每一步都能单独跑 `mvn -pl sableos-tool -am -Dtest=ShellToolsOutputPublisherTest test`。

## 1. 开工与基线（H0）

- [x] T001 核对现状：`sableos-tool/pom.xml` **已** compile 依赖 `sableos-core`（`FileTools` / `DelegationTools`
      直接用 `RunContext`），因此端口可直接定义在 `com.sableos.core.tool`；`ArchitectureTest` 禁止的是反向边。
      `ShellTools.drain(InputStream,int)` 是有界保留的唯一实现；`RunEventType` 无工具增量类型；
      `SensitiveDataSanitizer` 在 core。确认**无新增 Flyway 迁移**（最高仍为 V20）。

## 2. 端口与装配（Phase 2，阻塞其余全部）

- [x] T002 新增 `com.sableos.core.tool.ToolOutputStream`（`STDOUT` / `STDERR`，`wireName()` 给事件负载用）。
- [x] T003 新增 `ToolOutputPublisher` 端口：`publish(stream, seq, text, truncated)`；契约写明「实现负责脱敏、必须不可抛」。
- [x] T004 新增 `ToolOutputContext`：普通 `ThreadLocal`，`open()` 关闭时**恢复原值**（不是清空），与 025 的两个上下文同形。
- [x] T005 新增 `RunEventToolOutputPublisher`：`SensitiveDataSanitizer.sanitize` 后经 `RunEventSink` 发
      `TOOL_OUTPUT`；发布异常吞掉并停用本实例（旁路不得拖垮工具）。
- [x] T006 `RunEventType` 增加非终态 `TOOL_OUTPUT`，位于 `TOOL_FINISHED` 之后、`RUN_TERMINAL` 之前；`isTerminal()` 不变。
- [x] T007 `RunCoordinator.emit`：`TOOL_OUTPUT` **跳过** `store.noteProgress`（行级增量不得变成行级 UPDATE）；
      序号仍分配、`RUN_TERMINAL` 唯一性不变。
- [x] T008 `ToolExecutor.withAgentContext` 增加 `toolCallId` / `toolName` 参数，执行期间安装发布口；
      无 `RunContext` / 无 `RunEventSink` 时 `null`（工具侧据此零发布）。

## 3. US1 / US2 — 实时发布与脱敏（P1，FR-001 ~ FR-008）

- [x] T009 [US1] 新增 `StreamingOutputPump`：按 `\n` 切行、跨读合并同一行、整行一次交给发布口。
- [x] T010 [US1] `ShellTools` 两路排空各接一个 pump（`drain(InputStream,int,pump)`），**在保留裁剪之前**喂原始字节，
      中间段也能发布；保留 039 的两参 `drain` 入口。
- [x] T011 [US1] `seq` 按通道从 1 递增；`stream` 写小写 `stdout` / `stderr`；空文本不发布。
- [x] T012 [US2] 脱敏只在发布口做（`SensitiveDataSanitizer`），工具侧不做第二套；`redacted` 只在真的替换时为真。
- [x] T013 [US2] 跨块凭据靠「行边界」保证：先把整行凑齐再发布；行内跨两次写入的假凭据因此可以整体替换。

## 4. US3 — 发布量有界（P2，FR-009 ~ FR-011）

- [x] T014 [US3] `ShellToolProperties` 增加 `publish-max-bytes`（默认 32768，< 16 启动期快速失败），
      保留三参兼容构造器；**类有两个构造器，必须 `@ConstructorBinding`**（AGENTS §10-C 的同一坑，实测启动失败）。
- [x] T015 [US3] 每通道独立计数；超限只发一条 `truncated=true` 的「后续输出不再发布」提示，之后丢弃后续输出
      （仍在 039 的排空路径上读）。
- [x] T016 [US3] 超长行按 `LONG_LINE_BLOCK = 4096` 分块、始终留 `CARRY = 256` 字节防凭据被切；预算用尽才发提示。
- [x] T017 [US3] 发布上限与保留上限互不影响：命令照常排空，`exitCode` / `stdoutTruncated` 口径不变。

## 5. US4 — 无换行尾段（P2，FR-012 ~ FR-013）

- [x] T018 [US4] `StreamingOutputPump.close()` 把缓冲剩余字节发布一次，幂等；`closed` 与发布都在 `ReentrantLock` 内。
- [x] T019 [US4] `ShellTools` 在**组装结果之前**收尾两路（正常 / 超时 / 中断三条路径），保证尾段事件早于
      `TOOL_FINISHED`；排空线程 EOF 时也调一次（幂等）。

## 6. US5 — 零回归（P2，FR-014 ~ FR-015）

- [x] T020 [US5] 无发布口时 `pump` 为 `null`：`newPump` 直接返回，`drain` 走 039 原路径、零额外分配。
- [x] T021 [US5] 发布口异常被 `StreamingOutputPump.emitLocked` 捕获并停用该通道；`shell` 正常返回。

## 7. CLI 与 Web 渲染（FR-016 ~ FR-018）

- [x] T022 CLI `RunEventRenderer`：`TOOL_OUTPUT` **仅 DETAIL** 按 `[stdout] ` / `[stderr] ` 前缀逐行输出；
      无换行残段在该工具 `TOOL_FINISHED` 时补一行、`RUN_TERMINAL` 时兜底清空；COMPACT 不新增任何输出；PLAIN 零 ANSI。
- [x] T023 管理台 `RunProgressPanel` 工具条目增加「实时输出」折叠块（`<pre>`，每通道保留最后 4096 字符）；
      `SessionsPage` / `AgentDetailPage` 投影 `TOOL_OUTPUT` 并按 `toolCallId` 回填；`TOOL_FINISHED` 后最终结果摘要照常覆盖。
- [x] T024 `en.ts` 补两条英文文案；零 `v-html`。

## 8. 配置与文档

- [x] T025 `application.yaml` 的 `sableos.tools.shell.*` 增加 `publish-max-bytes: 32768` 与「两个独立的界」说明。
- [x] T026 `cd sableos-web/src/main/frontend && npm ci && npm run build`，产物写入
      `sableos-web/src/main/resources/static/admin/**` 并入库。

## 9. 测试与验收

- [x] T027 [core] `RunEventToolOutputPublisherTest` 8 条：负载六键、两通道、行内凭据、配置密钥、普通文本、
      截断提示键、无 sink 静默、sink 异常停用。
- [x] T028 [core] `ToolExecutorOutputContextTest` 3 条：执行期安装、无 RunContext 不安装、执行完恢复外层值。
- [x] T029 [tool] `StreamingOutputPumpTest` 8 条：按行切、跨读合并、尾段只发一次、超长行 carry、超限提示一次、
      发布量有界、两通道独立。
- [x] T030 [tool] `ShellToolsOutputPublisherTest` 8 条（真实进程）：首段在退出前可见（文件门闩，不靠 sleep）、
      两路标记与序号、039 结果契约不变、跨片段凭据、发布上限、两路无换行尾段、无发布口零变化、发布口抛异常不失败。
- [x] T031 [cli] `RunEventRendererToolOutputTest` 5 条：DETAIL 逐行、COMPACT 不输出、尾段补一次、
      截断提示、终态兜底。
- [x] T032 回归：`ShellToolsTest` 17 条、`SableToolContractTest` 38 条、`ToolAttributesClassificationTest` 4 条、
      `CliRunEventRenderingAndInputTest` 12 条、`ToolExecutorTest` 9 条**一行未改、全绿**。
- [x] T033 全量 `mvn -q -B verify -Dowasp.skip=true` 全绿：Surefire **1767** + Failsafe **8**，0 失败、skipped 1。
- [x] T034 出 `acceptance-report.md`：验收结论、用例数、命令与结果、四组验收矩阵。

## 完成判据

- `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数 ≥ 基线；
- `npm run build` 零错误，`static/admin/**` 已重建并入库；
- 三份 spec-kit 产物 + `acceptance-report.md` 已出；
- 无新增 Flyway 迁移；039 的结构化结果契约零改动。
