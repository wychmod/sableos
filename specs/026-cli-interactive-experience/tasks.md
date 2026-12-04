# Tasks — CLI 与会话体验（026-cli-interactive-experience）

**Status**: 全部完成

> **本文件是追溯性补录**：026 的实现先于 `tasks.md` 落地（代码随 PR #31 并入 `main`），当时未产出 `tasks.md` 与 checklists。
> 按 [AGENTS.md](../../AGENTS.md) 第 8 章第 7 条与 [ROADMAP](../ROADMAP-018-034.md)「单项交付检查」第 4 步，验收前必须能判断「这节到底做完没有」，
> 故按 [plan.md](./plan.md) 的模块清单逐条补勾，并在每条注明实现落点；2026-12-05 验收阶段补的自动化用例单列在第 4 节。

## 1. 开工与依赖（H0）

- [x] T001 核对前序规格与实际依赖：017 会话身份（`OpenIntent` 三意图）、018 运行事件与 `AccessAuthorizer`、021 `ToolAuthorizationService`；确认**零新增 Flyway 迁移**（复用 V3 `sessions` 表与 V8 列/索引）。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/session/SessionManager.java`、`sableos-storage/src/main/java/com/sableos/storage/JpaSessionManager.java`。

## 2. US1 — 查找已有会话并继续（P1，FR-001 / FR-002 / FR-003）

- [x] T002 [US1] core 新增搜索值对象与游标协议：`SessionQuery`、`SessionListItem`、`SessionPage`、`SessionCursorCodec`、`InvalidSessionCursorException`；`SessionManager` 追加 `default search(SessionQuery, Principal)`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/session/`。
- [x] T003 [US1] storage 下推 SQL 多维过滤 + Keyset 分页 `(last_active_at DESC, session_id DESC)` + 018 可见性条件 + 锚点回查校验；失效游标抛 `InvalidSessionCursorException`。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/SessionRepository.java`、`JpaSessionManager.java`。
- [x] T004 [US1] web 新增 `GET /api/v1/sessions/search`（`SessionPageView`），保留 `GET /api/v1/sessions` 原数组形状与 ≤100 上限；`GlobalExceptionHandler` 映射失效游标为 400 固定安全文案（不回显原始游标）。
  - **落点**：`sableos-web/src/main/java/com/sableos/web/api/SessionApiController.java`、`api/dto/SessionPageView.java`、`web/GlobalExceptionHandler.java`。
- [x] T005 [US1] CLI 新增 `--select` 与会话内 `/sessions`，`InteractiveSessionSelector` 按页展示标识 / Agent / 状态 / 最后活跃时间；选中后复用 `--session` 显式继续路径，取消或失败绝不隐式新建。
  - **落点**：`sableos-channel-cli/src/main/java/com/sableos/channel/cli/InteractiveSessionSelector.java`、`CliChannel.java`（`openInitialSession` / `selectAndContinue`）。
- [x] T006 [US1] `CliChatOptions` 收敛启动参数并拒绝 `--select` 与 `--new` / `--session` 同时给出；`ChatCommand` 新增 `--select` / `--filter-agent` / `--filter-status` / `--filter-keyword` / `--plain`，保留 `--profile` / `--new` / `--session`。
  - **落点**：`sableos-channel-cli/.../CliChatOptions.java`、`sableos-cli/src/main/java/com/sableos/cli/command/ChatCommand.java`。
- [x] T007 [US1] `session list` 无参保持原 100 条输出格式不变，新增 `--agent` / `--status` / `--keyword` / `--since` / `--until` / `--limit` / `--cursor`。
  - **落点**：`sableos-cli/src/main/java/com/sableos/cli/command/SessionListCommand.java`（`runOriginal` / `runFiltered`）。
- [x] T008 [US1] 017 语义零回归：默认走 `OpenIntent.USAGE`、显式新开走 `NEW`、指定会话走 `sessionManager.get(id)`，未知标识与冲突参数一律失败退出且零新建。
  - **落点**：`CliChannel.openConversation`；回归证据见第 4 节 T020 ~ T022。

## 3. US2 — 在终端观察任务并快捷操作（P2，FR-004 / FR-005 / FR-006）

- [x] T009 [US2] core 新增终端倒置接口与实现：`TerminalRenderMode`、`TerminalViewMode`、`TerminalInputArbiter`、`SequentialTerminalInputArbiter`（`ReentrantLock`，零 `synchronized`）、`FilePathReadAllowance`、`WorkspacePathCompleter`、`TerminalShortcutCommand`、`ShortcutCommandRegistry`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/terminal/`。
- [x] T010 [US2] channel-cli 新增 `RunEventRenderer`（按 `seq` 有序渲染、未知非终态事件静默跳过、TTY_RICH / PLAIN 双模、compact / detail 视图切换）与 `AnsiMarkdownFormatter`；`CliChannel` 集成运行事件订阅与进度输出。
  - **落点**：`sableos-channel-cli/src/main/java/com/sableos/channel/cli/RunEventRenderer.java`、`AnsiMarkdownFormatter.java`、`CliChannel.java`（`runTurn` / `RendererSubscriber`）。
- [x] T011 [US2] 单一顺序输入：`CliChannel` 对话循环、会话选择器与 `ConsoleUserInteraction`（`ask_user`）共享同一个 `TerminalInputArbiter`，视图切换控制行不消费答案。
  - **落点**：`sableos-tool/src/main/java/com/sableos/tool/interaction/ConsoleUserInteraction.java`（新增注入仲裁器的构造器，保留原构造）、`sableos-boot/src/main/java/com/sableos/boot/tool/ToolConfiguration.java`。
- [x] T012 [US2] 工作区文件补全取「工作区 ∩ `WhitelistSandbox` 文件读白名单」交集并解析真实路径防软链逃逸。
  - **落点**：`sableos-tool/src/main/java/com/sableos/tool/sandbox/WhitelistFileReadAllowance.java`、`sableos-core/.../terminal/WorkspacePathCompleter.java`。
- [x] T013 [US2] 快捷命令在补全展示与执行两阶段都过 021 `ToolAuthorizationService`；越权落 `DENIED` 审计且零引擎调用。
  - **落点**：`sableos-core/.../terminal/ShortcutCommandRegistry.java`、`CliChannel.runShortcut` / `recordDeniedShortcut`。
- [x] T014 [US2] 装配：`SableOsRuntime` 声明 `CliChannel`（含 `CliChannelDependencies`）、`TerminalInputArbiter`、`WorkspacePathCompleter`、`ShortcutCommandRegistry`；`sableos-channel-cli` 保持零 Spring 依赖。
  - **落点**：`sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java`。

## 4. 验收补齐（2026-12-05）

> 验收核对发现 quickstart 的部分必验断言无自动化覆盖，按「补齐缺失自动化测试后再标 Implemented」的口径补齐。

- [x] T015 [US1] 补「指定未知会话失败退出且零新建、零引擎调用」与「`--select` 与 `--new` / `--session` 冲突即拒绝且零会话交互」。
  - **落点**：`sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliChannelTest.java`（`run_unknownSession_failsWithoutCreatingAnything`、`selectWithNewOrSession_isRejectedWithoutTouchingSessionManager`）。
- [x] T016 [US1] 补「默认走 USAGE、显式新开走 NEW、指定归档会话进入原标识不新开」三条 017 回归。
  - **落点**：同 `CliChannelTest`（`run_default_usesUsageIntentAndReusesStickySession`、`run_startNew_usesNewIntent`、`run_explicitArchivedSession_entersOriginalIdWithoutCreating`）。
- [x] T017 [US1] 补 `ChatCommand` 侧「冲突参数在启动运行时之前就被拒绝」。
  - **落点**：`sableos-cli/src/test/java/com/sableos/cli/command/ChatCommandTest.java`（`selectConflictIsRejectedBeforeRuntimeStarts`）。
- [x] T018 [US1] 补「默认列表无分页参数仍是 5 字段数组形状、不泄露他人受保护会话、120 条样本仍只返回 100 条」。
  - **落点**：`sableos-web/src/test/java/com/sableos/web/api/SessionApiControllerTest.java`（`defaultListKeepsArrayShapeAndHidesProtectedSessions`、`defaultListIsCappedAtHundred`）。
- [x] T019 [US1] 补「排在第 108 位的旧会话超出默认 100 条窗口、只能靠搜索分页命中」的直接断言。
  - **落点**：`sableos-storage/src/test/java/com/sableos/storage/JpaSessionSearchTest.java`（`targetBeyondDefaultWindowIsOnlyReachableBySearch`）。
- [x] T020 [US2] 补「事件按 seq 有序渲染、未知非终态事件静默跳过、第二轮对话继续且 `/quit` 干净退出」。
  - **落点**：`sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliRunEventRenderingAndInputTest.java`（`rendersInSeqOrderSkipsUnknownEventsAndContinuesSecondTurn`）。
- [x] T021 [US2] 补「读端锁是 `ReentrantLock` 且无 `synchronized` 方法或同步块」的机器可判断言。
  - **落点**：`sableos-core/src/test/java/com/sableos/core/terminal/SequentialTerminalInputArbiterTest.java`（`usesReentrantLockWithoutSynchronized`）。
- [x] T022 [US2] 补「已授权快捷命令展开后仍用原会话与原授权、未授权工具零授权」。
  - **落点**：`sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliCompletionAndShortcutAuthzTest.java`（`authorizedShortcutKeepsOriginalSessionAndDoesNotWidenGrant`）。
- [x] T023 修复验收前置的预存缺陷：`WorkspaceApiController` 读文件时用真实路径与**词法**根比较，macOS（`/var` → `/private/var` 软链）下把工作区内正常文件误判为越界 400，导致 `WorkspaceApiControllerTest.file_returnsContent` 必挂、`mvn -B clean verify` 无法全绿。
  - **落点**：`sableos-web/src/main/java/com/sableos/web/api/WorkspaceApiController.java`（新增 `realRoot()`，两侧都解析真实路径再比较）。

## 5. 评审整改（PR #33，独立评审子代理提出）

- [x] T027 [US1] 默认列表断言去自证：Web 侧只钉契约形状、limit 下推与不泄露；精确条数与「受保护会话不占名额」迁到存储层真库断言。
  - **落点**：`sableos-web/src/test/java/com/sableos/web/api/SessionApiControllerTest.java`（`defaultListKeepsArrayShapeAndHidesProtectedSessions`）、`sableos-storage/src/test/java/com/sableos/storage/JpaSessionSearchTest.java`（`defaultListVisibleIsCappedAndFilteredInSql`）。
- [x] T028 补软链逃逸回归：外向软链读 400、内向软链读 200、经外向软链写 400 且外部文件不被改写。
  - **落点**：`sableos-web/src/test/java/com/sableos/web/api/WorkspaceApiControllerTest.java`（3 例）；配套 `WorkspaceApiController.write` 补真实路径复检、`realRoot()` 改为每请求解析一次。
- [x] T029 [US2] 「不扩权」断言去同义反复：捕获 `authorizeExecution` 的全部工具名并断言 `containsExactly("file_read")`。
  - **落点**：`sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliCompletionAndShortcutAuthzTest.java`。
- [x] T030 [US2] 锁纪律用例去脆弱：源码定位向上逐级查找、只扫代码行并用 `\bsynchronized\s*\(` 正则；另补多虚拟线程并发不丢行不重复用例。
  - **落点**：`sableos-core/src/test/java/com/sableos/core/terminal/SequentialTerminalInputArbiterTest.java`。
- [x] T031 更正验收报告引用的不存在测试类（`ToolExecutorAuthorizationAuditTest` → `ToolInvocationAuthorizationAuditTest`），并把评审处置逐条记入 `acceptance-report.md` 第 6 节。

## 6. 门禁与留证（H5 / H6）

- [x] T024 `mvn spotless:apply` 后跑 `mvn -B clean verify` 全绿，并记录实跑测试数与命令。
- [x] T025 按 quickstart 逐条核对 `TC-026-01` ~ `TC-026-04` 的必验断言与测试类 / 方法映射，写入 [acceptance-report.md](./acceptance-report.md)。
- [x] T026 更新 `spec.md` 状态与实跑状态列、勾选 [ROADMAP](../ROADMAP-018-034.md) 并修正顶部完成数、修正 `quickstart.md` 中两个不存在的测试类名、同步 [AGENTS.md](../../AGENTS.md) 第 10 章 026 口径。
