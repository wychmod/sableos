# Phase 0 Research & Design Decisions（026-cli-interactive-experience）

> 本文件记录 `026-cli-interactive-experience` 在 Phase 0 阶段确立的 7 项核心技术决策（`D-01` ~ `D-07`），每项均给出明确结论、理由与被否决的备选方案，并对齐 `017-explicit-new-session`、`018-live-run-events`、`021-tool-discovery-concurrency` 与 `AGENTS.md` 硬约束。

---

## D-01：SQL 侧可复用会话搜索、Keyset 分页与受保护会话过滤

### Decision

1. **统一查询契约**：在 `sableos-core` 定义 `SessionQuery(keyword, profileName, status, activeAfter, activeBefore, cursor, limit)`、`SessionListItem` 与 `SessionPage`，并在 `SessionManager` 上追加向后兼容的 `default SessionPage search(SessionQuery query, Principal principal)`。
2. **SQL 侧全量下推**：`JpaSessionManager.search(...)` 将以下条件全部下推到 SQL `WHERE` 子句，严禁先拉前 N 条再内存过滤：
   - **018 对象授权过滤**：
     - 若 `principal != null && principal.isAdmin()`：不限制 `owner_principal_id`（可查看全部会话）。
     - 若 `principal != null && principal.isAuthenticated()`：`(visibility = 'unprotected' OR owner_principal_id = :principalId)`；若 `principal.allowedAgents()` 非空，额外下推 `profile_name IN (:allowedAgents)`。
     - 若 `principal == null || !principal.isAuthenticated()`：`visibility = 'unprotected'`（绝不泄露任何受保护会话）。
   - **多维筛选**：
     - `profileName`（精确匹配 `profile_name = :profileName`）；
     - `status`（精确匹配 `status = :status`，如 `active` / `archived`）；
     - `activeAfter` / `activeBefore`（闭区间 `last_active_at >= :activeAfter`、`last_active_at <= :activeBefore`）；
     - `keyword`（忽略大小写子串匹配可见元数据：`LOWER(session_id) LIKE :kw ESCAPE '\' OR LOWER(profile_name) LIKE :kw ESCAPE '\' OR LOWER(status) LIKE :kw ESCAPE '\' OR LOWER(channel) LIKE :kw ESCAPE '\'`，转义 `%`、`_`、`\`；首版明确**不扫描 `messages_json` 正文**，符合 spec Edge Case 3）。
3. **确定性 Keyset 分页与索引复用**：
   - 排序键固定为 `ORDER BY last_active_at DESC, session_id DESC`（`session_id` 为主键，作为同一毫秒时间戳的确定性 tie-breaker，杜绝跨页重复或漏行）。
   - 复用 V8 既有组合索引 `idx_sessions_owner_profile_status_active (owner_principal_id, profile_name, status, last_active_at DESC)`，**零新增 Flyway 迁移**。
   - 每次查询取 `limit + 1` 行判断 `hasMore`（默认 `limit = 20`，合法范围 `1..100`）。
4. **游标编码与失效判定（零隐式新建）**：
   - 游标格式为无填充 Base64URL 编码的 JSON/紧凑载荷 `v1|<lastActiveAtEpochMillis>|<sessionId>|<filterHash16>|<issuedAtEpochMillis>`，其中 `filterHash16` 是对归一化筛选条件与主体可见域标识（`principal.id()` + `isAdmin()`）计算的 SHA-256 前 16 位 hex。
   - **失效游标校验**（任一失败立即抛 `InvalidSessionCursorException`，不执行查询、绝不隐式创建会话）：
     1. 无法 Base64URL 解码、版本非 `v1`、字段缺失或时间戳非法；
     2. `filterHash16` 与当前查询筛选条件或主体不匹配（防止把条件 A 或主体 A 的游标套用于条件 B/主体 B）；
     3. 游标超过有效 TTL（默认 24 小时，由注入 `Clock` 校验，便于自动化单测模拟过期）；
     4. O(1) 主键锚点核验：`repository.findById(cursor.sessionId)` 不存在、或该行 `lastActiveAt` 已变更（会话在翻页期间被重新活跃跳回首页导致锚点漂移）、或当前主体对该锚点无权查看（防通过伪造游标探测他人受保护会话 ID）。

### Rationale

- 120+ 会话在旧接口中被 `LIMIT 100` 截断，且 `OFFSET` 分页在有新会话写入时会发生严重漂移与重复行。`(last_active_at DESC, session_id DESC)` Keyset 分页在 SQLite 和 PostgreSQL 下均具备稳定的 O(log N) 定位与无重复保证。
- 018 要求受保护会话绝不能被越权主体看见；将授权条件直接下推到 SQL，可确保每页返回数量准确（不会因内存丢弃他人行导致不满页或错误 `hasMore`），同时消除越权数据加载进 JVM 的风险。
- 锚点存在性与时间戳核验（单次 PK 查找）让“失效游标”在篡改、过期、换条件、目标被删除/漂移四类场景下都能给出确定且清晰的错误提示。

### Alternatives Considered

- **传统 `page/size` + `OFFSET` 分页**：否决。当翻页期间有旧会话被发消息更新 `last_active_at` 或新会话插入时，下一页会出现重复行或跳过行，难以满足 `TC-026-01`「分页无重复」要求。
- **不校验锚点仅按 `(last_active_at, session_id)` 比较**：否决。虽然可防重复，但用户提交已失效/不存在目标的游标时会被静默接受并返回空页或错位结果，无法满足 spec 要求的「失效游标明确错误」。
- **新增 SQLite FTS5 虚拟表支持正文全文搜索**：否决。Spec 明确约定首版关键词仅匹配会话标识及可见元数据，消息正文全文检索归后续独立需求，且跨 SQLite/PG 双轨 DDL 维护成本高。

---

## D-02：REST API 向后兼容与分页端点设计

### Decision

1. **保留原端点 `GET /api/v1/sessions` 零破坏**：
   - 保持精确方法签名 `@GetMapping public ApiResponse<List<SessionSummaryView>> list(@RequestParam(name = "status", required = false) String status)`。
   - 响应体仍为 5 字段 `ApiResponse` 包裹的 `List<SessionSummaryView>` 数组，按 `last_active_at DESC` 最多返回 100 条（`ApiConstraints.MAX_SESSION_LIST`）。
   - 沿用 018 约束：通过 `sessionManager.listRecentVisible(ApiConstraints.MAX_SESSION_LIST, wanted, currentPrincipal)` 在存储层过滤掉调用方无权的 `protected` 会话。
2. **新增专用搜索与分页端点 `GET /api/v1/sessions/search`**：
   - 查询参数：`keyword`（可选）、`profile`（或别名 `agent`，两者同时给且不同时抛 400）、`status`（可选）、`activeAfter`（ISO-8601 `Instant`，可选）、`activeBefore`（ISO-8601 `Instant`，可选）、`cursor`（可选）、`limit`（可选，默认 20，范围 `1..100`）。
   - 响应体：5 字段 `ApiResponse<SessionPageView>`，其中 `SessionPageView(List<SessionSummaryView> items, String nextCursor, boolean hasMore, int limit)`。
   - 权限边界：与 `GET /api/v1/sessions` 共享同一 018 `AccessAuthorizer` 规则（`enforced` 模式要求已验证 `Principal` 否则 401，`unauthenticated-local` 模式仅返回 `unprotected` 会话；绝不返回他人 `protected` 会话）。
   - 错误映射：在 `GlobalExceptionHandler` 中注册 `InvalidSessionCursorException` → HTTP `400` 5 字段信封，固定消息 `"分页游标无效或已失效，请重新搜索"`（不回显原始游标文本，防止反射注入，遵循 `GlobalExceptionHandler` 既定安全惯例）。

### Rationale

- Spring MVC 中字面量路径 `/api/v1/sessions/search` 优先级高于路径变量 `/api/v1/sessions/{id}`（且合法 `session_id` 必含 `:` 分隔符，不会与 `search` 撞名）。
- 拆出独立 `/search` 端点使 `GET /api/v1/sessions` 的 Java 返回类型、JSON 形状与 OpenAPI Schema 保持 100% 静态稳定，彻底杜绝「按是否传参动态切换返回数组或对象」导致的客户端解析歧义与回归风险。

### Alternatives Considered

- **在 `GET /api/v1/sessions` 上按是否传 `cursor`/`keyword` 动态返回 `List` 或 `Page`**：否决。多态 JSON 响应违反 OpenAPI 强契约，前端/SDK 生成代码困难，且一旦参数解析边界出 bug 会直接破坏 017 / `SessionApiController` 回归基线。
- **使用 `POST /api/v1/sessions/search` 传 JSON 请求体**：否决。会话检索是幂等无副作用的只读操作，查询维度仅有 7 个标量字段，用 `GET` 配合查询参数更符合 REST 惯例、便于书签与日志观测，且不会意外触发写入语义。

---

## D-03：CLI 交互式会话选择器与 017 既有参数兼容

### Decision

1. **`sableos chat` 新增交互选择入口，严格互斥与零隐式新建**：
   - `ChatCommand` 保留 `--profile`（默认 `default`）、`--new`、`--session` 原样不变；新增可选参数：
     - `--select`：启动时进入交互式会话选择流程（而非直接打开粘性或新会话）；
     - `--filter-agent <name>`、`--filter-status <active|archived>`、`--filter-keyword <text>`：为 `--select` 提供初始筛选条件；
     - `--plain`：强制纯文本模式（覆盖 TTY 自动检测，便于脚本与测试）。
   - **参数互斥规则**：`--select` 与 `--new` 或 `--session` 同时传入时立即打印清晰错误并退出，**创建 0 条会话**；`--new` 与 `--session` 同时传入继续沿用 017 既有拒绝逻辑（`"不能同时新开并指定会话。"`），创建 0 条会话。
2. **复用 `--session` 显式继续路径（FR-002）**：
   - `InteractiveSessionSelector` 通过 `SessionManager.search(query, localPrincipal)` 逐页展示候选会话，每行包含：`[序号]`、`session_id`、`profile_name`、`status`、`last_active_at`（ISO-8601 人类可读格式）与消息条数摘要。
   - 支持交互指令：输入序号 `1..N` 选中；`n` 下一页（携带 `nextCursor`）；`p` 上一页（本地栈回退游标，避免反向 SQL）；`/filter agent=<x> status=<y> q=<kw>` 动态重搜；`q` 取消退出。
   - 选中某条会话 `selectedId` 后，**不重新拼接 ID、不走 `open(...)`**，直接调用既有 `openConversation(selected.profileName(), userId, false, selectedId, out)` → 内部走 `sessionManager.get(selectedId)` 显式继续路径。
   - 若目标会话在选中前已被删除/消失、搜索结果为空、游标失效或用户取消：输出清晰中文提示并直接返回（启动阶段退出，会话内 `/sessions` 切换则保留原当前会话），**绝不隐式创建新会话**。
3. **会话内 `/sessions` 快捷切换**：
   - 在已进入对话的 `CliChannel` 中输入 `/sessions [keyword]`，唤起同一个 `InteractiveSessionSelector`，通过共享 `TerminalInputArbiter` 读取选择；选中后切换当前活跃 `Session`（连同其 `profileName`）并打印摘要，取消或失败则保持原会话不受影响。
4. **`sableos session list` 轻命令平滑扩展**：
   - **无任何筛选/分页参数时**：100% 保持既有行为（最多 100 条、`%-40s %-16s %-9s %s` 格式输出），确保现有 `SessionListCommandTest` 无需改动即全绿。
   - **传入可选参数（`--agent`、`--status`、`--keyword`、`--since`、`--until`、`--limit`、`--cursor`）时**：沿用同一裸 JDBC 轻命令路径（零 Spring 4 秒启动开销），执行与 `JpaSessionManager.search` 完全一致的 Keyset SQL 与 `SessionCursorCodec` 游标编解码，并在末尾输出 `next_cursor=<token>`（当 `hasMore=true` 时）；在仅含 V3 列的旧测试库上自动探测 `visibility` 列是否存在以兼容既有夹具。

### Rationale

- `ChatCommand` 的 `--select` 与会话内 `/sessions` 复用同一个 `InteractiveSessionSelector` 组件和同一个 `openConversation(..., false, selectedId, ...)` 入口，确保无论从哪里选择历史会话，都严格遵循 017 显式继续语义（包括对已归档会话的显式访问继续作用于原 ID，而不会触发 `OpenIntent.USAGE` 另开新会话）。
- 保留 `sableos session list` 为裸 JDBC 轻命令，避免为了查历史列表而付出启动完整 Spring 上下文的 4 秒代价。

### Alternatives Considered

- **将 `sableos session list` 改为重命令启动 Spring 调 `JpaSessionManager`**：否决。破坏轻/重分流原则（列历史不需要模型或 ReAct 引擎）且会拖慢既有 `SessionListCommandTest` 与命令行体验。
- **使用方向键全屏交互列表（引入 JLine/Lanterna 依赖）**：否决。引入新第三方依赖且在 Windows/管道/测试环境中极难稳定复现；基于标准行输入的编号选择 + 翻页指令零外部依赖、跨平台一致且天然支持自动化确定性测试，符合 Spec Assumptions。

---

## D-04：TTY 与非 TTY 重定向双模渲染及 018 RunEvent 消费

### Decision

1. **运行模式自动判定（`TerminalRenderMode`）**：
   - `TTY_RICH`：当未显式指定 `--plain`、未设置环境变量 `NO_COLOR`（非空）、未设置 `SABLEOS_CLI_MODE=plain`、且 `System.console() != null`（或测试显式注入 `TerminalRenderMode.TTY_RICH`）时启用。
   - `PLAIN`：当输出被重定向（`System.console() == null`，如 `> out.txt` 或管道）、或显式指定 `--plain` / `NO_COLOR` / `SABLEOS_CLI_MODE=plain` 时启用。
2. **消费 018 `RunEvent` 事件流**：
   - 在 `sableos-core` 复用 018 的 `RunEvent`、`RunEventType`、`RunEventBus` 与 `RunCoordinator`（若运行环境为仅构造 `CliChannel(AgentService, SessionManager)` 的传统单测替身，自动回退直接调用 `agentService.process(session, line)`，保持 100% 向后兼容）。
   - `CliChannel` 在每次发送用户消息时通过 018 契约提交 `entryPoint = "cli"` 的运行并同步订阅该 `runId` 的事件，由 `RunEventRenderer` 按 `seq` 顺序渲染：
     - `RUN_ACCEPTED`：`DETAIL` 视图打印 `[run:<shortId>] 开始处理`；`COMPACT` 视图静默。
     - `TEXT_DELTA`：实时输出文本分片（真实流式逐片输出，非流式整段输出）；在 `TTY_RICH` 模式下按行边界驱动 `AnsiMarkdownFormatter` 渲染标题、粗体、行内代码、围栏代码块与列表；在 `PLAIN` 模式下做 Markdown 可读纯文本规整且**保证零 ANSI ESC 字符（`\u001B`）**。
     - `TOOL_STARTED`：输出工具开始进度，包含 `toolName` 与经 018 `SensitiveDataSanitizer` 脱敏后的 `argumentPreview`（`COMPACT` 视图单行 `[工具] <name> 执行中...`；`DETAIL` 视图附脱敏参数键/预览）。
     - `TOOL_FINISHED`：输出工具完成状态（成功/失败）、`durationMs` 与脱敏 `summary`（绝不打印原始凭据）。
     - `RUN_WAITING` / `RUN_RESUMED`：打印状态提示（CLI 自身 `ask_user` 已直接交互，遇到外源事件同样优雅展示）。
     - **未知非终态事件类型**（018 前向兼容规则）：静默跳过并继续等待后续事件，绝不抛错或中断渲染。
     - `RUN_TERMINAL`：刷出残余 Markdown 行缓冲；若 `partialOutputIncomplete == true` 打印 `[输出未完成]`；非 `COMPLETED` 打印脱敏错误摘要；收敛等待并把终端控制权交还对话循环。
3. **视图切换（`TerminalViewMode`: `COMPACT` / `DETAIL`）**：
   - 支持 `/view compact`、`/view detail` 与 `/view toggle` 切换渲染详略度，状态存储在 `RunEventRenderer` 的 `AtomicReference<TerminalViewMode>`（无锁读、线程安全），切换不会干扰输入读取流。

### Rationale

- 直接消费 018 的标准 `RunEvent`，使 CLI 与 Web SSE 共享同一套运行状态、同一份脱敏摘要和同一套 `run_id` / `tool_call_id` 审计关联，避免在 CLI 中另起炉灶拦截工具输出。
- 轻量无依赖的流式行缓冲 `AnsiMarkdownFormatter` 在 `TTY_RICH` 下提供清晰视觉层次，在 `PLAIN` 下严格剥离所有 ANSI 控制码，确保重定向到文件或被上游脚本读取时内容干净可读（满足 `TC-026-03`）。

### Alternatives Considered

- **引入 commonmark-java + jansi 渲染终端 Markdown**：否决。增加两个第三方依赖与 OWASP CVE 维护面，且常见流式场景需要的是增量行级渲染而非完整 AST 重排。
- **只在 `RUN_TERMINAL` 时一次性渲染完整回复**：否决。违背 FR-004「消费运行事件展示文字和工具进度」的要求，长任务期间用户看不到流式文本和工具进度。

---

## D-05：单读端顺序 `TerminalInputArbiter`（`ReentrantLock`，严禁 `synchronized`）

### Decision

1. **根因识别（基于真实源码核查）**：
   - 当前代码库中，`CliChannel.stdinReader()` 与 `ConsoleUserInteraction` 各自构造独立的 `new BufferedReader(new InputStreamReader(System.in, ...))`。两个 `BufferedReader` 同时包装同一底层 `System.in` 会因 8KB 预读缓冲区互相吞掉对方输入；且当引入运行事件监听与视图切换后，若主循环与 `ask_user` 不经统一仲裁器，会出现输入争抢或把用户回答误当成下一轮对话消息。
2. **单读端仲裁契约（`com.sableos.core.terminal.TerminalInputArbiter`）**：
   - 接口落在 `sableos-core`，唯一默认实现 `SequentialTerminalInputArbiter` 持有**唯一一个** `BufferedReader` 与 `PrintStream` 输出协调。
   - **锁机制（JDK 21 虚拟线程红线）**：内部使用公平 `ReentrantLock(true)` 保护读取与状态迁移，**严禁使用 `synchronized`**（`readLine()` 是阻塞 I/O，在 JDK 21 下 `synchronized` 会将虚拟线程钉住载体线程）。
   - **严格状态机与单次消费语义**：
     - `InputRole`：`CHAT_LOOP`、`SESSION_SELECTOR`、`ASK_USER`。
     - 当 `CliChannel` 发起一次 `agentService` / `RunCoordinator` 运行前，它**释放** `CHAT_LOOP` 读取权并在等待运行终态期间**绝不调用 `readLine()`**（只消费 `RunEvent` 渲染输出）；此时若用户触发视图切换动作（通过 `RunEventRenderer.switchView(...)` 或回调钩子），绝不额外打开第二个输入读端。
     - 当运行期 `InteractionTools.askUser` 调用 `ConsoleUserInteraction.ask(question)` 时，`ConsoleUserInteraction` 通过共享 `TerminalInputArbiter.readLine(InputRole.ASK_USER, "[Agent 提问] " + question + "\n> ")` 在 `ReentrantLock` 保护下从**同一唯一 `BufferedReader`** 同步读取一行并返回给工具；该行被 `ask_user` **独占消费一次**，读取完毕立即释放锁。
     - 若运行期间同时存在视图切换输入控制（例如用户在 `ask_user` 提示前或测试夹具中发送内联视图切换指令 `:view detail` / `:view compact`，或在多视图交互层调用 `switchView()`）：仲裁器识别注册的控制前缀（可配置，默认仅在显式开启或非 `ASK_USER` 时生效，避免把合法回答误判为命令；在 `ASK_USER` 状态下支持显式 `viewSwitchCallback` 视图切换而**绝不消耗用户的实际答案行**，确保答案精准送达 `ask_user` 且只被消费一次）。
     - 运行进入 `RUN_TERMINAL` 后，`CliChannel` 才重新调用 `arbiter.readLine(InputRole.CHAT_LOOP, "> ")` 继续下一轮对话。
3. **向后兼容装配**：
   - `ConsoleUserInteraction` 保留原无参及 3 参构造（单测零破坏），新增 `ConsoleUserInteraction(TerminalInputArbiter arbiter, PrintStream out)` 构造。
   - `ToolConfiguration` 在非 Web 模式（`sableos chat`）下将容器中唯一的 `TerminalInputArbiter` Bean 注入 `ConsoleUserInteraction`，同时 `SableOsRuntime` 将同一 `TerminalInputArbiter` Bean 注入 `CliChannel`。

### Rationale

- 共享单一 `BufferedReader` 根治了底层流预读缓冲区互吞问题；`ReentrantLock` 保证虚拟线程友好与互斥顺序读；运行期间暂停 `CHAT_LOOP` 读行保证了 `ask_user` 与主对话循环永远零争抢、回答只被消费一次、结束后主对话平滑衔接。

### Alternatives Considered

- **起后台线程常驻读 `System.in` 再用 `BlockingQueue` 分发给 chat / ask_user**：否决。后台常驻阻塞读线程在进程退出（`/quit`）时无法优雅打断 `System.in.read()`（JDK `System.in` 不响应 `Thread.interrupt()`），会导致 CLI 退出挂起或需要 `System.exit` 强杀；且更容易把下一行提前预读错配给错误消费者。
- **使用 `synchronized` 锁住 `System.in`**：否决。违反 `AGENTS.md` §5.2 与 JDK 21 虚拟线程红线（持 `synchronized` 阻塞 I/O 钉住载体线程）。

---

## D-06：工作区范围文件名补全（边界交集与零越界泄露）

### Decision

1. **双重安全边界交集（缺一不可）**：
   - **工作区边界**：以 `AgentStore`（`.sableos/` 根，核心采用 `AgentStore.resolveWithin` 同源规约逻辑）或当前会话绑定的活动任务工作区根目录（兼容 025 `TaskWorkspace`）为扫描基根 `workspaceRoot`。
   - **沙箱读白名单边界**：在 `sableos-core` 定义只读函数式接口 `FilePathReadAllowance { boolean isReadAllowed(Path absolutePath); }`，由 `sableos-tool` 的 `WhitelistFileReadAllowance` 实现——复用 `WhitelistSandbox` 当前的不可变 `WhitelistPolicy` 快照（调用与 `WhitelistSandbox.checkFilePath` 相同的 `WhitelistPolicy.resolveRealPath` 逻辑，无锁读，零策略分叉）。
   - **只有同时满足「位于当前会话工作区根内」且「`FilePathReadAllowance.isReadAllowed(realPath) == true`」的文件，才允许进入补全候选列表**。
2. **路径规范化与逃逸防御**：
   - 统一将 `\` 规约为 `/`，拒绝绝对路径（`/` 开头、Windows 盘符 `C:`、UNC `\\`）与任何包含 `..` 越出基根的前缀——越界前缀直接返回空列表 `List.of()`（绝不列出上级目录、系统目录或他人工作区文件，也不在错误提示中暴露真实文件系统路径）。
   - 遍历文件时检查符号链接（`Files.isSymbolicLink`）：解析 `toRealPath()` 后再次校验既落在 `workspaceRoot.toRealPath()` 之内又通过 `FilePathReadAllowance.isReadAllowed(realPath)`；若符号链接指向范围外或断链，一律静默过滤，绝不泄露条目。
   - 忽略内部敏感/二进制运行文件（`.db`、`.db-wal`、`.db-shm`、`*.key`、`.env` 等默认排除规则）并施加深度上限（默认 6）与返回条数上限（默认 50），结果按规范相对路径字典序稳定排序。
3. **CLI 触发方式**：
   - 在对话输入中支持 `/files [prefix]` 显式查看补全候选，以及行内 `@<prefix>` 文件引用展开（唯一命中时自动绑定相对路径，多命中时列出编号候选经 `TerminalInputArbiter` 选取，零命中给出明确提示且不泄露范围外同名/同前缀文件）。

### Rationale

- 将补全限定为 `workspaceRoot ∩ WhitelistSandbox(FILE_READ)`，确保用户/模型通过补全看到的文件必然是当前会话有权访问的；即使工作区目录本身存在软链或同前缀的范围外文件，也绝对不会出现在候选中（满足 `TC-026-04`）。
- 通过 `sableos-core` 的 `FilePathReadAllowance` 接口倒置，既复用了 `WhitelistSandbox` 的实时策略快照（含数据库动态更新），又保证了 `core` 和 `channel-cli` 零反向依赖 `sableos-tool`。

### Alternatives Considered

- **只校验工作区目录、不校验 `WhitelistSandbox`**：否决。如果运维把某个子目录从 `WhitelistSandbox` 移除或收窄了文件白名单，补全仍会暴露该会话无权读取的文件。
- **直接调用 `WhitelistSandbox.enforce` 捕获异常做过滤**：否决。异常控制流在目录遍历中开销高，且 `core`/`channel-cli` 无法直接引用 `sableos-tool` 中的 `WhitelistSandbox`；通过 `FilePathReadAllowance` 布尔查询既快又满足模块依赖红线。

---

## D-07：内置与自定义快捷命令注册表及 021 工具授权强制约束

### Decision

1. **命令模型（`TerminalShortcutCommand`）与两类来源**：
   - **内置控制命令（`BUILTIN`）**：`/help`、`/quit`、`/sessions`、`/new`、`/view`、`/files`——仅操作 CLI 视图或既有合法入口（如 `/new` 走 `OpenIntent.NEW`，`/sessions` 走选择器），**不直接调用任何 Agent 工具**。
   - **自定义快捷命令（`CUSTOM_PROMPT` / `CUSTOM_TOOL`）**：从 `<workspaceRoot>/cli_commands.yaml` 加载（文件缺失时零自定义命令、零报错；格式非法时记录告警并跳过坏条目，不阻断启动）。
     - `CUSTOM_PROMPT`：将用户输入参数填入 `promptTemplate` 生成用户消息，再交由既有 `AgentService` / `RunCoordinator` 执行；可声明 `requiredTools` 列表用于前置可见性与权限预检。
     - `CUSTOM_TOOL`：声明绑定的 `targetTool` 与 `defaultArgs`，触发时生成受控运行请求或走同一工具授权检查。
   - **命名冲突防劫持**：内置命令名（`quit`/`help`/`sessions`/`new`/`view`/`files`）为保留字，自定义配置严禁覆盖内置命令（同名自定义项加载时拒绝并记告警）。
2. **与 021 `ToolAuthorizationService` 的强绑定（零提权）**：
   - `ShortcutCommandRegistry` 依赖 021 落地的 `ToolAuthorizationService`（位于 `sableos-core`，无跨模块违例）：
     - **发现/补全阶段**：`listAvailable(Profile profile, ToolGrant grant)` 仅返回「所有内置命令」∪「`requiredTools`（含 `targetTool`）**全部**通过 `toolAuthorizationService.authorizeExecution(profile, grant, toolName).allowed()` 的自定义命令」。未授权命令不出现在补全候选中。
     - **显式调用阶段（防绕过补全直接键入 `/cmd`）**：即使用户直接键入已登记但当前会话未授权的快捷命令（或其模板/参数显式请求未授权工具）：
       1. `ShortcutCommandRegistry.resolveForExecution(name, profile, grant)` 再次实时调用 `ToolAuthorizationService.authorizeExecution(profile, grant, toolName)`；
       2. 若任一 `requiredTool` / `targetTool` 被拒，立即拒绝该命令执行，打印可读拒绝原因（包含 021 标准拒绝码如 `PROFILE_NOT_DECLARED` / `RUN_GRANT_DENIED` / `TOOL_REVOKED` / `TOOL_UNAVAILABLE`），并通过 `ToolInvocationAuditor` 落一条 `execution_mode = DENIED`、`success = false` 的审计记录，**目标工具零实际执行**；
       3. 若预检通过并展开为运行请求，后续进入 `ReActLoop` / `ToolExecutor` 时仍严格沿用当前会话的 `Profile` + `ToolGrant` + `ToolAuthorizationService` + `Sandbox`，**快捷命令绝不修改、放宽或绕过 `ToolGrant` 或 `Sandbox`**。
3. **无 021 扩展注入时的保守兜底**：
   - 在未装配 `ToolAuthorizationService` 的极简历史单测构造中，仅启用 `BUILTIN` 命令，拒绝所有带工具需求的自定义命令（fail-closed）。

### Rationale

- 补全过滤 + 执行期实时复检 + 底层 `ToolExecutor` 兜底构成三层防线：既保证补全不泄露无权命令，又保证直接敲击命令名无法提权，且与 021 的拒绝审计口径完全一致（满足 `TC-026-04` 与宪章原则 VI）。
- 禁止自定义命令覆盖内置命令，防止恶意或误配 YAML 劫持 `/quit` 或 `/sessions`。

### Alternatives Considered

- **允许快捷命令直接调用 `SableTool.execute(...)` 绕过 `ReActLoop`/`ToolExecutor`**：否决。会绕开 021 授权交集、018 事件与审计链路，违反宪章原则 III（`ToolExecutor` 唯一执行口）和原则 VI（审计 day one 落库）。
- **把自定义命令定义写进 `AGENT.md` frontmatter**：否决。`AGENT.md` frontmatter 仅用于派生 `Profile`（运行配置），且项目约定避免在 frontmatter 中堆积 CLI 展现层配置；独立 `<workspaceRoot>/cli_commands.yaml` 职责清晰、与 `mcp_servers.yaml` 同构，且不污染 `AgentLoader`。
