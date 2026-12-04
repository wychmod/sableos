# Quickstart & Verification Guide（026-cli-interactive-experience）

> 本指南提供与 `spec.md` 中 4 项验收用例（`TC-026-01` ~ `TC-026-04`）及 H2 跨功能回归 **1 对 1 对应**的可运行验证场景、断言判据和 Maven 命令。所有自动化验证默认使用隔离 `@TempDir` 工作区、临时 SQLite 测试库与受控替身，不依赖外部网络或真实 LLM。

---

## 1. 验收用例映射与验证场景

### TC-026-01 · 搜索、分页和继续（FR-001、FR-002、SC-001）

- **测试类**：
  - `sableos-storage/src/test/java/com/sableos/storage/JpaSessionSearchTest.java`
  - `sableos-web/src/test/java/com/sableos/web/api/SessionSearchApiTest.java`
  - `sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliInteractiveSessionSelectTest.java`
- **前置夹具**：
  1. 隔离 SQLite 库应用 Flyway V1–V8 迁移后写入 **120 条会话**：
     - 涵盖 2 个 Agent（`agent-alpha`、`agent-beta`）、2 种状态（`active`、`archived`）、跨越连续时间区间（`last_active_at` 从 `T0` 递增到 `T0 + 119s`，含相邻相同毫秒时间戳以验证 `session_id` tie-breaker）；
     - 混入属主为 `user-b` 的 `visibility='protected'` 会话（校验权限过滤）；
     - 目标旧会话 `cli:user-a:agent-alpha:target-old-108` 排在第 **108** 位（超出默认 100 条截断窗口），状态为 `archived` 或 `active`，属主 `user-a`。
- **执行步骤**：
  1. 以 `user-a` 调用 `SessionManager.search`（及 `GET /api/v1/sessions/search`）按 `limit=20` 逐页翻阅全部匹配页，并组合按 `profileName=agent-alpha`、`status`、`activeAfter/activeBefore`、`keyword=target-old` 检索。
  2. 通过 `CliChannel`（`--select` 与会话内 `/sessions`）翻页并输入序号选中 `cli:user-a:agent-alpha:target-old-108`。
  3. 搜索不匹配关键词 `keyword=non-existent-xyz-999`。
  4. 提交三类失效游标：格式损坏游标 `"not-a-valid-cursor"`、筛选条件不匹配游标（用 `agent-alpha` 游标查 `agent-beta`）、以及锚点会话时间变动/过期游标。
- **必验断言**：
  - 跨页累计结果无重复 `session_id`、严格按 `(last_active_at DESC, session_id DESC)` 排序，且能定位并展示排在第 108 位的目标旧会话摘要（含 `id`、`profileName`、`status`、`lastActiveAt`）；
  - 结果集中 **0 条** `user-b` 的 `protected` 会话；
  - CLI 选中目标后复用 `--session` 显式路径进入原 `session_id`（`sessionManager.get("cli:user-a:agent-alpha:target-old-108")`），不调用 `open(..., NEW)`；
  - 不匹配关键词返回空结果（`items=[]`, `hasMore=false`, `nextCursor=null`）且可读提示，库中会话总数不变（**创建 0 条新会话**）；
  - 三类失效游标均抛 `InvalidSessionCursorException`（REST 返回 `HTTP 400` 5 字段 `ApiResponse`，固定安全文案，不回显原始游标），CLI 打印清晰提示，库中会话总数不变（**创建 0 条新会话**）。

---

### TC-026-02 · 旧 CLI 与默认列表回归（FR-001、FR-003、SC-001）

- **测试类**：
  - `sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliChannelTest.java`（017 三意图回归 + 未知标识 / 冲突参数零新建）
  - `sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliInteractiveSessionSelectTest.java`
  - `sableos-cli/src/test/java/com/sableos/cli/command/ChatCommandTest.java`（冲突参数在启动运行时之前被拒）
  - `sableos-cli/src/test/java/com/sableos/cli/command/SessionListCommandTest.java`（既有 H2 回归）
  - `sableos-web/src/test/java/com/sableos/web/api/SessionApiControllerTest.java`（默认列表 5 字段数组形状、≤100、不泄露他人受保护会话）
  - `sableos-storage/src/test/java/com/sableos/storage/SessionManagerTest.java`（既有 H2 回归：归档粘性按 `OpenIntent.USAGE` 另开且不改归档行）
- **前置夹具**：
  - 活动粘性会话 `cli:u:default`、带原 ID 的归档会话 `cli:u:archived-agent`、未知 ID `cli:u:does-not-exist`，以及 120 条会话样本（含他人 `protected` 会话）。
- **执行步骤**：
  1. 分别以默认方式、`--new`、`--session cli:u:archived-agent`、`--session cli:u:does-not-exist`、以及冲突参数 `--select --new` 启动 `CliChannel` / `ChatCommand`。
  2. 不带分页参数调用 `GET /api/v1/sessions` 与 `GET /api/v1/sessions?status=active`。
  3. 无参数运行既有 `SessionListCommandTest`。
- **必验断言**：
  - 默认方式对活动粘性会话复用原 ID，对已归档粘性会话按 017 `OpenIntent.USAGE` 另开新会话而不改写归档行；
  - `--new` 始终新开空历史会话；
  - `--session cli:u:archived-agent` 显式进入原归档 ID；`--session cli:u:does-not-exist` 与 `--select --new` 失败退出且**创建 0 条新会话**；
  - `GET /api/v1/sessions`（无分页参数）仍返回 5 字段 `ApiResponse`，其 `data` 仍为 JSON 数组（非分页包装对象），最多 100 条，且不泄露调用方无权的 `protected` 会话；
  - `SessionListCommandTest` 原有断言 100% 通过。

---

### TC-026-03 · 运行进度及终端输入（FR-004、FR-005、SC-002）

- **测试类**：
  - `sableos-core/src/test/java/com/sableos/core/terminal/SequentialTerminalInputArbiterTest.java`
  - `sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliRunEventRenderingAndInputTest.java`
- **前置夹具**：
  - 共享同一个 `SequentialTerminalInputArbiter` 注入 `CliChannel` 与 `ConsoleUserInteraction`；
  - 受控运行产生严格事件序列：`RUN_ACCEPTED(seq=1)` → `TEXT_DELTA(seq=2, "## 进度\n第一段 **高亮**")` → `TOOL_STARTED(seq=3, toolName="ask_user")` → 工具执行期内触发 `ConsoleUserInteraction.ask("请确认部署环境?")` → `TOOL_FINISHED(seq=4, success=true)` → `TEXT_DELTA(seq=5, "第二段完成")` → 未知前向扩展事件（验证静默跳过） → `RUN_TERMINAL(seq=6, COMPLETED)`。
- **执行步骤**：
  1. **模拟 TTY 交互场景（`TerminalRenderMode.TTY_RICH`）**：
     - 发起第一轮对话；在运行事件展示与 `ask_user` 提示期间执行视图切换（`COMPACT` ↔ `DETAIL`），然后通过共享输入流送入回答 `"staging"`，之后送入第二轮对话 `"继续下一步"` 与 `"/quit"`。
  2. **输出重定向场景（`TerminalRenderMode.PLAIN`）**：
     - 同一事件与问答流输出至重定向 `ByteArrayOutputStream`（模拟 `> output.txt`）。
- **必验断言**：
  - 事件输出严格按 `seq` 有序（`TEXT_DELTA#1` → `TOOL_STARTED` → `ask_user` 提示 → `TOOL_FINISHED` → `TEXT_DELTA#2` → `RUN_TERMINAL`），未知非终态事件被静默跳过不抛错；
  - `TTY_RICH` 输出包含可读 Markdown 样式（ANSI 序列），`PLAIN` 重定向输出包含全部核心正文与工具进度且**不包含任何 `\u001B` ANSI 转义字符**；
  - 视图切换后 `"staging"` **只被 `ask_user` 工具消费一次**（不会作为用户对话再次发给 `AgentService`），随后第二轮 `"继续下一步"` 正常送达引擎并产出回复，`/quit` 干净退出；
  - 高并发/虚拟线程场景下 `SequentialTerminalInputArbiter` 全程使用 `ReentrantLock`、零 `synchronized` 钉住载体线程。

---

### TC-026-04 · 补全和自定义命令权限（FR-006、SC-002）

- **测试类**：
  - `sableos-core/src/test/java/com/sableos/core/terminal/WorkspacePathCompleterTest.java`
  - `sableos-core/src/test/java/com/sableos/core/terminal/ShortcutCommandRegistryTest.java`
  - `sableos-channel-cli/src/test/java/com/sableos/channel/cli/CliCompletionAndShortcutAuthzTest.java`
- **前置夹具**：
  - `@TempDir` 内准备：
    - 工作区内白名单允许文件 `docs/report-public.md`；
    - 工作区外同前缀文件 `../outside/report-secret.md`、指向工作区外的符号链接 `docs/report-symlink.md`、以及工作区内但不在 `WhitelistSandbox` 文件白名单的 `private/report-blocked.md`；
  - `cli_commands.yaml` 登记两条自定义命令：
    - `/read-report`（`requiredTools: [file_read]`，在当前 Profile 与 `ToolGrant` 交集内）；
    - `/run-shell`（`CUSTOM_TOOL`, `targetTool: shell_exec`，不在当前 Profile 或 `ToolGrant` 内）；
    - 一条试图覆盖内置 `/quit` 的非法配置项（应被加载器拒绝）。
- **执行步骤**：
  1. 以同前缀 `"docs/report-"` 及越界前缀 `"../outside/report-"`、绝对路径前缀调用 `WorkspacePathCompleter.complete(...)` 与 CLI `/files` 补全。
  2. 查询 `ShortcutCommandRegistry.complete("/", profile, grant)` 与 `/help`。
  3. 显式调用 `/read-report`（已授权）与直接键入 `/run-shell`（未授权），并测试经 `/read-report` 展开后请求未授权工具 `shell_exec` 的场景。
- **必验断言**：
  - 同前缀补全**仅返回** `["docs/report-public.md"]`，`report-secret.md`、`report-symlink.md`、`report-blocked.md` 均零泄露；越界前缀返回空列表；
  - 内置 `/quit` 未被覆盖；`/help` 与命令补全包含 `/read-report` 但不包含 `/run-shell`；
  - 直接键入 `/run-shell` 被 021 `ToolAuthorizationService` 拒绝，终端输出清晰拒绝原因，目标 `shell_exec` 工具实际执行次数为 **`0`**，且 `ToolInvocationAuditor` 记录 `executionMode = DENIED`、`success = false`；
  - 通过 `/read-report` 进入引擎后仍沿用原 `Profile` + `ToolGrant`，任何对未授权工具的调用均被 `ToolExecutor` 拦截且零实际执行。

---

## 2. Maven 验证命令

### 2.1 分模块定向单测（开发期快速反馈）

```powershell
# 1. Core：游标编解码、输入仲裁器、工作区补全与快捷命令授权
mvn -B -pl sableos-core -Dtest="SessionCursorCodecTest,SequentialTerminalInputArbiterTest,WorkspacePathCompleterTest,ShortcutCommandRegistryTest" test

# 2. Storage：120 条会话多维检索、Keyset 分页、权限过滤与失效游标
mvn -B -pl sableos-storage -Dtest="JpaSessionSearchTest,JpaSessionSearchPrecisionTest" test

# 3. Channel-CLI：TC-026-01~04 核心交互与 017/CliChannelTest 回归
mvn -B -pl sableos-channel-cli -Dtest="CliChannelTest,CliInteractiveSessionSelectTest,CliRunEventRenderingAndInputTest,CliCompletionAndShortcutAuthzTest" test

# 4. CLI 与 Web：Picocli 选项、SessionListCommandTest 回归与 REST 搜索/默认列表回归
mvn -B -pl sableos-cli -Dtest="ChatCommandTest,SessionListCommandTest" test
mvn -B -pl sableos-web -Dtest="SessionSearchApiTest,SessionApiControllerTest" test
```

### 2.2 全量质量门禁（H5 必跑）

```powershell
# 格式化修复（改完 Java 代码后）
mvn spotless:apply

# 全模块构建 + Spotless + Checkstyle + PMD(P3C, targetJdk=17) + SpotBugs(FindSecBugs) + 全部单测与 ArchitectureTest
mvn -B clean verify
```

### 2.3 必验集成用例（解除默认 integration 排除）

```powershell
# 若包含 @Tag("integration") 的 CLI/DB 端到端集成测试，须显式指定另跑并核对实跑数：
mvn -B -pl sableos-storage,sableos-cli,sableos-web -DexcludedGroups= -Dgroups=integration -Dtest="*SessionSearch*IT,*CliInteractive*IT" test
```

---

## 3. H4 全局不变量速查表（验收留证用）

- [ ] `sableos-channel-cli` 仍零 Spring 依赖，仅依赖 `sableos-core`（`ArchitectureTest` 全绿）。
- [ ] `SessionManager.sessionId(...)` 仍是全仓库唯一会话 ID 拼接点；`--select` 与 `/sessions` 选完直接走 `--session` 显式继续路径。
- [ ] 零新增 Flyway 迁移，直接复用 V8 `sessions` 列与 `idx_sessions_owner_profile_status_active`。
- [ ] `TerminalInputArbiter` 全程使用 `ReentrantLock`，零 `synchronized` 阻塞 I/O。
- [ ] `GET /api/v1/sessions`（无分页参数）保持 5 字段 `ApiResponse<List<SessionSummaryView>>` 形状与 ≤100 上限；`GET /api/v1/sessions/search` 保持 5 字段 `ApiResponse<SessionPageView>` 形状。
- [ ] 失效游标与空结果均零隐式创建会话；响应与日志不回显原始未净化用户输入。
- [ ] 文件补全取 `workspaceRoot ∩ WhitelistSandbox(FILE_READ)` 交集且校验符号链接真实路径；快捷命令全程遵循 021 `ToolAuthorizationService` 且越权落 `DENIED` 审计。
