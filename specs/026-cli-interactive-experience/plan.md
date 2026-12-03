# Implementation Plan: CLI 与会话体验（026-cli-interactive-experience）

**Branch**: `026-cli-interactive-experience` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/026-cli-interactive-experience/spec.md`

## Summary

在完整保留 017 既有 CLI 粘性会话 / `--new` / `--session` / 归档语义与 `GET /api/v1/sessions` 原始响应契约的前提下，为 SableOS 交付一套**可逐步启用、安全边界闭环**的会话检索与终端交互体验：

1. **SQL 侧可复用会话搜索与游标分页（FR-001）**：在 `sableos-core` 扩展 `SessionManager.search(SessionQuery, Principal)`，在 `sableos-storage` 下推 SQL 过滤（关键词匹配 `session_id` / `profile_name` / `status` / `channel`、Agent、状态、时间范围）与 018 `AccessAuthorizer` 可见性条件，采用确定性 Keyset 游标 `(last_active_at DESC, session_id DESC)` 复用 V8 既有索引 `idx_sessions_owner_profile_status_active`（**零新增 Flyway 迁移**）。Web 侧保留 `GET /api/v1/sessions` 原数组形状与 ≤100 上限，新增专用 `GET /api/v1/sessions/search` 返回分页视图；失效游标显式报错且零新建会话。
2. **CLI 交互式会话选择与既有参数回归（FR-002、FR-003）**：`sableos chat` 新增 `--select` 入口及会话内 `/sessions` 快捷切换，展示会话标识、Agent、状态与最后活跃时间；选中后**直接复用 `--session` 显式继续路径**（`openConversation(..., false, selectedId, ...)`），失败或取消绝不隐式新建。`sableos session list` 默认无参输出与 `SessionListCommandTest` 100% 兼容，同时支持可选筛选与分页参数。
3. **TTY / 重定向双模事件渲染与单一顺序输入仲裁（FR-004、FR-005）**：`sableos-channel-cli` 消费 018 `RunEvent` 事件流（按 `seq` 有序渲染 `TEXT_DELTA` 与 `TOOL_STARTED`/`TOOL_FINISHED` 进度，前向静默跳过未知非终态事件），在 TTY 下输出 ANSI Markdown 与可切换视图（`compact`/`detail`），在输出重定向 / 非 TTY 下自动退化为无转义符的干净纯文本。引入基于 `ReentrantLock`（严禁 `synchronized`）的单读端 `TerminalInputArbiter`，由 `CliChannel` 对话循环与 `ConsoleUserInteraction`（`ask_user`）共享同一 `BufferedReader`，彻底消除双 Reader 缓冲吞字与视图切换期间的输入争抢。
4. **工作区范围文件补全与受控快捷命令（FR-006）**：新增 `WorkspacePathCompleter`（严格限定在 `AgentStore.resolveWithin` / 活动任务工作区与 `WhitelistSandbox` 文件读白名单交集内，解析真实路径防符号链接逃逸）与 `ShortcutCommandRegistry`（内置 + `.sableos/cli_commands.yaml` 自定义命令），在补全展示与执行两阶段强制经过 021 `ToolAuthorizationService` 实时裁决，杜绝越界文件泄露与借快捷命令提权。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。同时遵守仓库 PMD 6.55 `targetJdk=17` 解析边界——禁用 Java 18–21 语法特性（如 record patterns、pattern switch），`record` 与 `sealed`（Java 17）允许使用。

**Primary Dependencies**:
- Spring Boot `3.5.16`（EOL 终版，不在本特性内升 Boot 4）
- Spring Data JPA + Flyway（SQLite JDBC `3.53.4.0` / PostgreSQL `42.7.12`）
- Picocli `4.7.7`（`sableos-cli` 与 `sableos-channel-cli` 既有依赖）
- SnakeYAML（`sableos-core` 既有依赖，用于解析 `.sableos/cli_commands.yaml`）
- 零新增第三方 Maven 依赖（不引入 JLine / Lanterna 等全屏 TUI 框架，遵循 Spec Assumptions 将完整全屏终端留待独立评估）。

**Storage**: **零新增 Flyway 迁移、零新增数据表或列**。直接复用 V3 `sessions` 表及 018（V8）已落地的 `owner_principal_id`、`visibility`、`history_version` 列与组合索引 `idx_sessions_owner_profile_status_active`。

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvcBuilders.standaloneSetup`（Web 薄门面）+ 隔离临时 SQLite 库（`@TempDir`，包含 120 条会话样本）+ 模拟 TTY / 重定向字节流与多虚拟线程输入仲裁测试。集成验收沿用 `@Tag("integration")`。

**Target Platform**: Linux / macOS / Windows 单机终端（兼容 PowerShell / bash / zsh 与管道重定向；路径边界统一规约 `/` 并识别 Windows 盘符与前导斜杠）。

**Project Type**: 既有 9 模块 Maven 单体应用，**不新增 Maven 模块**。

**Performance Goals**:
- 120–10,000 条会话规模下，单页 Keyset 查询（默认 20 条，上限 100 条）控制在 20ms 内，无全表偏移扫描（`OFFSET`）；
- 工作区文件补全限定扫描深度与候选上限（默认深度 ≤ 6、候选 ≤ 50），避免大目录卡顿终端；
- `RunEventRenderer` 逐事件实时刷出，不缓冲至终态才输出。

**Constraints**:
- **模块红线（`ArchitectureTest`）**：
  - `com.sableos.core..` 不得依赖任何其他 `com.sableos.*` 模块；跨模块协作者（`TerminalInputArbiter`、`FilePathReadAllowance`、`SessionManager.search` 等）全部以接口定义在 `sableos-core`（依赖倒置）。
  - `sableos-channel-cli` **保持框架无关**，仅依赖 `sableos-core`（与 POM 既有 `picocli`），不引入任何 Spring 依赖，保持纯单测能力。
  - 模块切片 `com.sableos.(*)..` 保持零循环依赖（`channel-cli` 与 `tool` 均只向 `core` 依赖，互不依赖）。
- **虚拟线程与锁纪律（JDK 21）**：`TerminalInputArbiter` 涉及阻塞式终端 `readLine()`，**严禁**使用 `synchronized` 持锁（会导致虚拟线程钉住载体线程），必须使用 `ReentrantLock`。
- **上下文传播纪律**：CLI 发起的运行若在后台虚拟线程执行 ReAct 循环，必须通过 018 `RuntimeContextSnapshot` 显式捕获并恢复 `TraceContext`、`ProfileContext`、`ToolExecutionContext`、`PrincipalContext`、`RunContext`，严禁依赖 `InheritableThreadLocal` 或 Logback MDC 自动继承。
- **不注册第二个 `TaskDecorator`**：全容器仅保留 `sableos-boot` 的 `ObservabilityConfig`。
- **JPA 归属唯一**：`@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")` 仍仅归 `SableOsRuntime`。
- **响应信封与日志卫生**：`GET /api/v1/sessions/search` 与错误响应严格遵守 5 字段 `ApiResponse`（含 `traceId`，不加 `@JsonInclude(NON_NULL)`）；日志中所有用户输入（关键词、游标、路径前缀、快捷命令名）必经 `String.replaceAll("[\r\n]", "_")` 净化；`InvalidSessionCursorException` 响应消息由服务端固定构造，绝不反射原始用户输入。
- **单点收口不变量**：`SessionManager.sessionId(...)` 仍是唯一会话 ID 拼接点；`AgentStore.resolveWithin(...)` 仍是工作区边界基准；`ToolAuthorizationService` + `Sandbox` 仍是工具授权与涉外校验唯一收口。

**Scale/Scope**: 覆盖 4 项验收用例（`TC-026-01` ~ `TC-026-04`）、1 个新增 REST 端点（`GET /api/v1/sessions/search`）、既有 `GET /api/v1/sessions` 与 `sableos session list` 回归保护、CLI 交互选择器 + 事件渲染器 + 输入仲裁器 + 文件补全 + 快捷命令注册表。

## Constitution Check

*GATE: Pre-design check before Phase 0 research AND Post-design re-check after Phase 1 artifacts.*

| 原则 | Pre-Design 判定 | Post-Design 判定 | 依据与验证说明 |
| --- | --- | --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体应用 | ✅ PASS | ✅ PASS | 锁定 JDK 21 与 Boot 3.5.16，遵循 PMD `targetJdk=17` 语法边界；无新增 Maven 模块；虚拟线程阻塞 I/O 全程采用 `ReentrantLock` 而非 `synchronized`。 |
| II. 自实现 ReAct 循环 | ✅ PASS | ✅ PASS | 不修改或绕开 `ReActLoop`；CLI 仍通过 `AgentService` / 018 `RunCoordinator` 驱动既有循环并订阅 `RunEvent`。 |
| III. Spring AI 只用一半 | ✅ PASS | ✅ PASS | 不触碰 Spring AI 自动 tool 执行开关（保持 `internalToolExecutionEnabled(false)`）；快捷命令触发任何工具调用仍只经 `ReActLoop` + `ToolExecutor`。 |
| IV. Provider 显式映射 | ✅ PASS | ✅ PASS | 不引入任何 Provider 发现或扫描逻辑。 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | ✅ PASS | 不拆分或新增 Tool 模块；`ConsoleUserInteraction` 与白名单适配器保留在 `sableos-tool`，工作区路径校验复用 `sableos-core` 的 `AgentStore`。 |
| VI. 审计 day one 落库 | ✅ PASS | ✅ PASS | CLI 经快捷命令触发的允许或拒绝工具请求均走既有 `ToolExecutor` / 021 `ToolAuthorizationService`，成败与 `DENIED` 均落 `tool_invocations`；模型调用仍落 `llm_calls`。 |
| VII. Sandbox 接口先行 | ✅ PASS | ✅ PASS | `WorkspacePathCompleter` 不放宽或绕开 `Sandbox`——通过 `FilePathReadAllowance` 与 `WhitelistSandbox` 当前生效策略快照求交集，只列出会话有权读取的文件；实际工具执行仍强制首行 `sandbox.enforce(...)`。 |
| VIII. 范围收敛：核心阶段只做运行时内核 | ✅ PASS | ✅ PASS | 不实现全文消息检索、不实现全屏 TUI 框架、不引入多租户/SSO 或扩展治理；会话权限过滤严格复用 018 `AccessAuthorizer`，工具权限复用 021 `ToolAuthorizationService`；`sableos-channel-cli` 保持零 Spring 依赖、仅依赖 `sableos-core`。 |
| IX. 每个 user story 交付可演示 Demo | ✅ PASS | ✅ PASS | US1（120 条会话搜索/分页/选择继续 + 017/默认列表回归）与 US2（TTY/重定向事件渲染 + `ask_user` 视图切换顺序输入 + 文件补全/快捷命令权限边界）均在 `quickstart.md` 配备可重复自动化验收场景（`TC-026-01` ~ `TC-026-04`）。 |

**Verdict**: **PASS（Pre-Design & Post-Design 全绿）**。无任何宪章原则偏离；`sableos-channel-cli` 确认保持框架无关（零 Spring 依赖，仅依赖 `sableos-core`）。

## Project Structure

### Documentation (this feature)

```text
specs/026-cli-interactive-experience/
├── spec.md                              # 既有功能规格（本阶段只读不改）
├── plan.md                              # 本文件：实施计划与架构总览
├── research.md                          # Phase 0 设计决策 D-01 ~ D-07
├── data-model.md                        # 值对象、游标协议、SQL 查询计划与状态机
├── contracts/
│   ├── session-search-and-cli.md        # SessionManager.search、REST API、CLI 与输入/渲染契约
│   └── completion-and-shortcuts.md      # 工作区补全、快捷命令注册与 021 授权边界契约
└── quickstart.md                        # TC-026-01 ~ TC-026-04 端到端验收场景与 Maven 命令
```

### Source Code (repository root)

> 所有改动均落在既有 9 个 Maven 模块的真实目录中，零新增模块、零新增 Flyway 迁移脚本。

```text
sableos-core/src/main/java/com/sableos/core/
├── session/
│   ├── SessionManager.java                         # 修改：新增 default search(SessionQuery, Principal)
│   ├── SessionQuery.java                           # 新增：多维筛选 + Keyset 游标查询值对象
│   ├── SessionListItem.java                        # 新增：轻量会话摘要项（含可见元数据）
│   ├── SessionPage.java                            # 新增：分页结果（items, nextCursor, hasMore）
│   ├── SessionCursorCodec.java                     # 新增：v1 Base64URL 游标编解码与筛选指纹校验
│   └── InvalidSessionCursorException.java          # 新增：失效/篡改/筛选不匹配游标领域异常
└── terminal/
    ├── TerminalRenderMode.java                     # 新增：TTY_RICH / PLAIN 双模枚举
    ├── TerminalViewMode.java                       # 新增：COMPACT / DETAIL 终端视图枚举
    ├── TerminalInputArbiter.java                   # 新增：单读端顺序输入仲裁契约（core 倒置接口）
    ├── SequentialTerminalInputArbiter.java         # 新增：基于 ReentrantLock 的默认单读端仲裁器
    ├── FilePathReadAllowance.java                  # 新增：只读文件白名单判定契约（core 倒置接口）
    ├── WorkspacePathCompleter.java                 # 新增：工作区 + 白名单交集文件名补全器
    ├── TerminalShortcutCommand.java                # 新增：内置/自定义快捷命令值对象
    └── ShortcutCommandRegistry.java                # 新增：内置命令 + cli_commands.yaml 注册与 021 授权校验

sableos-storage/src/main/java/com/sableos/storage/
├── SessionRepository.java                          # 修改：新增 SQL 侧多维过滤 + Keyset 分页查询与锚点校验
└── JpaSessionManager.java                          # 修改：实现 search(SessionQuery, Principal)，下推 018 可见性过滤与游标校验

sableos-tool/src/main/java/com/sableos/tool/
├── interaction/
│   └── ConsoleUserInteraction.java                 # 修改：新增接收 TerminalInputArbiter 的构造器，保留原构造向后兼容
└── sandbox/
    └── WhitelistFileReadAllowance.java             # 新增：实现 core FilePathReadAllowance，复用 WhitelistSandbox 策略快照

sableos-channel-cli/src/main/java/com/sableos/channel/cli/
├── CliChannel.java                                 # 修改：保留全部旧构造与 run 重载；集成 --select、/sessions、RunEventRenderer、TerminalInputArbiter、补全与快捷命令
├── CliChatOptions.java                             # 新增：封装 select/filter/renderMode 等可选参数
├── InteractiveSessionSelector.java                 # 新增：基于 SessionManager.search 的交互分页选择器
├── RunEventRenderer.java                           # 新增：消费 018 RunEvent，支持 TTY_RICH(ANSI Markdown) 与 PLAIN 双模与视图切换
└── AnsiMarkdownFormatter.java                      # 新增：轻量无依赖 ANSI Markdown 渲染与纯文本降级器

sableos-cli/src/main/java/com/sableos/cli/
├── SableOsRuntime.java                             # 修改：装配 TerminalInputArbiter、WorkspacePathCompleter、ShortcutCommandRegistry、增强版 CliChannel
└── command/
    ├── ChatCommand.java                            # 修改：新增 --select / --filter-agent / --filter-status / --filter-keyword / --plain，保留 --profile / --new / --session
    └── SessionListCommand.java                     # 修改：无参保持原 100 条格式不变；新增可选筛选与 --cursor / --limit 分页参数（裸 JDBC 复用同等 Keyset SQL）

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java                     # 修改：新增 InvalidSessionCursorException -> HTTP 400 固定安全消息映射
└── api/
    ├── SessionApiController.java                   # 修改：保留 GET /api/v1/sessions 原样；新增 GET /api/v1/sessions/search
    └── dto/
        └── SessionPageView.java                    # 新增：分页响应视图（items, nextCursor, hasMore, limit）

sableos-boot/src/main/java/com/sableos/boot/
└── tool/
    └── ToolConfiguration.java                      # 修改：非 Web 模式下将共享 TerminalInputArbiter 注入 ConsoleUserInteraction

# 测试目录（对应 TC-026-01 ~ TC-026-04 与 H2 回归）
sableos-core/src/test/java/com/sableos/core/
├── session/SessionCursorCodecTest.java
└── terminal/
    ├── SequentialTerminalInputArbiterTest.java
    ├── WorkspacePathCompleterTest.java
    └── ShortcutCommandRegistryTest.java

sableos-storage/src/test/java/com/sableos/storage/
└── JpaSessionSearchPaginationTest.java             # TC-026-01：120 条数据、多维筛选、权限隔离、无重复、失效游标

sableos-channel-cli/src/test/java/com/sableos/channel/cli/
├── CliChannelTest.java                             # 既有单测回归（零破坏）
├── CliInteractiveSessionSelectTest.java            # TC-026-01 & TC-026-02：--select / /sessions 与 017 回归
├── CliRunEventRenderingAndInputTest.java           # TC-026-03：TTY Markdown、重定向纯文本、视图切换 + ask_user 顺序无争抢
└── CliCompletionAndShortcutAuthzTest.java          # TC-026-04：工作区补全防泄露 + 快捷命令 021 越权拒绝

sableos-cli/src/test/java/com/sableos/cli/command/
├── ChatCommandTest.java                            # 修改：保留既有断言 + 覆盖新标志解析与互斥校验
└── SessionListCommandTest.java                     # 既有单测回归（原断言零改动）+ 新增分页筛选用例

sableos-web/src/test/java/com/sableos/web/api/
└── SessionSearchApiControllerTest.java             # TC-026-01 & TC-026-02：/search 分页/权限/失效游标 400 + 旧 GET /api/v1/sessions 回归
```

**Structure Decision**:
- 将 `TerminalInputArbiter`、`FilePathReadAllowance`、`WorkspacePathCompleter`、`ShortcutCommandRegistry` 置于 `sableos-core/terminal/`，是满足 `ArchitectureTest`（`core` 零反向依赖 + `channel-cli` 与 `tool` 零互相依赖）的最简方案。
- `sableos-channel-cli` 维持纯 Java + `sableos-core` 边界，无 Spring 依赖，所有交互循环、事件渲染、会话选择和命令分派都可直接在单元测试中以确定性内存输入输出流验证。

## Complexity Tracking

| Violation / Trade-off | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| 新增专用端点 `GET /api/v1/sessions/search` 而非复用 `GET /api/v1/sessions` 返回两种响应形状 | 保留既有 `GET /api/v1/sessions` 的 `ApiResponse<List<SessionSummaryView>>` 静态契约与 OpenAPI 文档准确性，同时支持完整的多维筛选与 Keyset 分页对象 `SessionPageView` | 在同一端点按参数动态返回数组或分页对象会破坏 OpenAPI Schema、强类型客户端反序列化及 H2 回归确定性（详见 `research.md` D-02） |
| 在 `sableos-core` 新增 `com.sableos.core.terminal` 倒置接口（`TerminalInputArbiter`、`FilePathReadAllowance`） | `CliChannel`（在 `sableos-channel-cli`）与 `ConsoleUserInteraction`（在 `sableos-tool`）需要共享唯一终端输入读端，且补全器需要感知 `WhitelistSandbox` 文件读规则，同时禁止 `channel-cli` 依赖 `tool` 或 `core` 反向依赖能力模块 | 直接让 `channel-cli` 依赖 `tool` 会把 MCP/Spring AI/沙箱依赖拖入薄交互壳，破坏模块隔离与纯单测属性；各自创建 `BufferedReader(System.in)` 会造成缓冲吞字与输入争抢（详见 `research.md` D-05/D-06） |
