# Technical Research & Design Decisions: Web 提问与审批（022-web-interaction-approval）

> 本文记录 Phase 0 阶段针对 `022-web-interaction-approval` 的全部架构、并发、双时钟、安全绑定与故障恢复决策（`D-01` ~ `D-09`）。所有决策均锚定既有代码基线、`AGENTS.md` 第 5 节硬约束、018 运行事件与可信身份底座及 021 工具授权交集契约。

## D-01: 协作式挂起与恢复模型（释放虚拟工作线程与 `AgentService` 会话写入锁）

### Decision

采用**协作式检查点挂起（Cooperative Checkpoint Suspend）**而非线程阻塞等待：

1. **挂起触发**：在显式开启交互（`RunContext.interactiveEnabled() == true`）的运行中，当遇到两类暂停点时抛出 core 内部控制信号 `RunSuspendSignal`：
   - **结构化提问（`QUESTION`）**：`RunAwareUserInteraction` 检测到当前线程处于交互式 Web 运行，构造 `InteractionQuestionPayload` 并抛出 `RunSuspendSignal`；`ToolExecutor` 识别该信号后**不按工具异常吞掉**、**不写失败审计**，直接透传给 `ReActLoop`。
   - **动作审批（`APPROVAL`）**：`ToolExecutor` 在完成 021 实时授权校验（未授权直接拒并审计 `DENIED`）后，若该工具命中 `InteractionPolicy` 需审批规则且尚未持有已验证通过的审批令牌，则先解析 `ResolvedTarget` 并执行前置校验，随后抛出 `RunSuspendSignal`。
2. **原子提交挂起点并释放锁**：`ReActLoop` 捕获 `RunSuspendSignal`，构造不可变的 `SuspendedRunState`（包含 `schemaVersion`、`iterationIndex`、`maxIterations`、`pendingToolCalls`、`currentToolCallIndex`、`completedToolResults`、`activeElapsedMs`、`expectedSessionHistoryVersion`、`toolGrantSnapshot`）。在 `AgentService` 当前持有的条纹 `ReentrantLock` 内一次性完成：
   - 将截至挂起点已产生的用户消息、当前轮模型消息及同轮先序已完成工具结果持久化至 `SessionStore`（递增 `history_version`）；
   - 持久化 `run_interactions`（`status = 'PENDING'`、`version = 0`）与条件更新 `runs`（`status = 'WAITING_INPUT'`、`waiting_request_id = requestId`、`suspended_state_json = json`）；
   - 发布 `RunEventType.RUN_WAITING`；
   - **立即退出 `ReActLoop`、释放 `AgentService` 条纹 `ReentrantLock` 并结束当前虚拟工作线程**。
3. **异步恢复执行**：当合法决定赢得 `run_interactions` 的 CAS 并把 `runs` 从 `WAITING_INPUT` 原子切回 `RUNNING` 后，`RunCoordinator` 向既有虚拟线程 `AsyncTaskExecutor` 提交恢复任务（经全容器唯一 `TraceTaskDecorator` 传播 `RuntimeContextSnapshot`，沿用原 `runId`/`sessionId`/`traceId`/`ownerPrincipalId`）。恢复任务重新获取同一 `AgentService` 条纹锁（沿用同一会话写入次序），核验 `SuspendedRunState` 与 `session.historyVersion()` 一致后发布 `RUN_RESUMED`，将问答结果或审批结果回填当前工具调用位，继续同轮剩余工具调用与后续 ReAct 迭代。

### Rationale

- 彻底消除条纹锁占用：`AgentService` 采用 64 条 `ReentrantLock` 分条锁；若阻塞等待人工响应，同一条纹下的其他无关会话将被冻结数分钟，直接违反 FR-002 与 TC-022-01。
- 原生支持跨重启恢复：所有恢复所需最小执行帧均落在 `runs.suspended_state_json` 与 `sessions.messages_json`，不依赖进程内存栈（满足 TC-022-06）。
- 零虚拟线程资源泄漏：即便数百条运行同时处于等待态，工作线程占用恒为 0；SSE 订阅者断线不影响挂起态持久化。

### Alternatives Considered

- **在 `UserInteraction.ask(...)` 内用 `CompletableFuture.get(waitTimeout)` 挂起虚拟线程**：被否决。虽虚拟线程轻量，但调用栈正持有 `AgentService` 条纹 `ReentrantLock`，会阻塞同条纹其他会话；且 JVM 重启后等待态彻底丢失，无法满足 FR-002 / TC-022-06。
- **在挂起前手动 `unlock()`、`await()`、醒来后再 `lock()`**：被否决。同样无法跨重启恢复，且将长生命周期线程栈与 `RunContext`/`ProfileContext` 绑定在内存中，在取消/到期并发竞争时极易出现双重恢复。

## D-02: 跨入口同会话忙碌防护（HTTP 409 与 CLI 保持交互）

### Decision

以数据库持久化态 `runs` 表中 `session_id = :sessionId AND status = 'WAITING_INPUT'` 作为**跨入口、跨进程唯一真相源**，建立统一的 `SessionBusyGuard`：

1. **受控拒绝矩阵（等待期间对同一 `sessionId` 发消息）**：
   - 旧同步 HTTP `POST /api/v1/sessions/{id}/messages` → 抛 `SessionBusyException` → `GlobalExceptionHandler` 返回 `HTTP 409 Conflict` + 标准 5 字段 `ApiResponse`（`code: 409`, `message` 含 `runId` / `requestId`, `data: null`, `timestamp`, `traceId`）。
   - 管理台固定会话旧同步 HTTP `POST /api/v1/agents/{name}/session/messages` → 同上，返回 `HTTP 409 Conflict` + 标准 5 字段 `ApiResponse`。
   - 新 Web 流式入口 `POST /api/v1/sessions/{id}/runs/stream` 与 `POST /api/v1/agents/{name}/session/runs/stream` → 在 SSE 握手前即拒绝，返回 `HTTP 409 Conflict` + 标准 5 字段 `ApiResponse`。
   - CLI `sableos chat --session <id>`（及 `CliChannel` REPL）：发送消息进入 `AgentService.process` 时命中 `SessionBusyException`；`CliChannel` 显式捕获该异常，向终端打印同口径忙碌原因（含 `runId`、`requestId` 及建议去 Web 处理或等待完成）并**保留 REPL 循环继续交互**，不抛堆栈、不强制退出。
2. **零副作用不变量**：忙碌检查在「新建 `RunRecord` 之前」与「`AgentService` 持有条纹锁内 `reActLoop.run`（即 `session.appendUserMessage`）之前」双点执行——第一点快速拒绝避免空建行，第二点在锁内关闭并发 TOCTOU 窗口——确保所有忙碌拒绝均**不新增 `runs` 行、不追加任何 `SessionMessage`、不推进 `history_version`**。
3. **非阻塞放行矩阵**：
   - 同会话只读查询（`GET /api/v1/sessions/{id}`、`GET /api/v1/agents/{name}/session`、`GET /api/v1/sessions`、`GET /api/v1/runs/{runId}*`）完全不查忙碌守卫，获准主体随时可读。
   - 其他 `sessionId` 的消息与流式运行完全不受影响（条纹锁已释放）。
   - 同会话的软归档（`DELETE /api/v1/sessions/{id}`）不按忙碌拒绝（见 D-07）。

### Rationale

- CLI 与 Web 服务可能是不同 JVM 进程（`sableos chat --session <id>` 独立启动 `WebApplicationType.NONE` 上下文直连同一数据库）；只有基于持久化 `runs` 表判定忙碌，才能保证 CLI 与 Web、以及 Web 重启后的全入口口径 100% 一致（覆盖 TC-022-05）。
- 对非等待态的普通 `RUNNING` 并发请求仍保留 018 既有锁排队语义，不破坏既有回归。

### Alternatives Considered

- **仅用内存 `ConcurrentHashMap<String, String> waitingSessions` 标记忙碌**：被否决。进程重启后内存表为空，且独立 CLI 进程完全感知不到 Web 进程的内存状态，会导致 TC-022-05 与 TC-022-06 失败。

## D-03: 双时钟预算会计（累计活跃执行预算 vs 独立等待期限）

### Decision

将交互运行的计时严格拆分为两个相互独立、均依赖可注入 `java.time.Clock` 的时钟：

1. **时钟一：累计活跃执行预算（Active Execution Budget，默认 `60s`，复用 `sableos.run.default-timeout`）**：
   - `activeBudgetMs` 在受理时固化（默认 `60_000`），`activeElapsedMs` 初始为 `0`。
   - **首段活跃计时**：起点为 `acceptedAt`（包含排队等待 `AgentService` 条纹锁的时间 + 模型/工具活跃执行时间），到达挂起点 `suspendedAt` 时结转：`activeElapsedMs += max(0, suspendedAt - acceptedAt)`，同时取消当前活跃段的超时定时器。
   - **等人阶段冻结**：持久化 `WAITING_INPUT` 期间（`[suspendedAt, resumedAt]`）**完全不计入** `activeElapsedMs`，即便墙钟时间超过 60 秒（如 TC-022-01 推进 90 秒）也不会消耗活动预算。
   - **恢复段续算（严禁重置）**：当合法决定触发恢复时，于 `resumedAt` 重新计算本段剩余预算 `remainingMs = activeBudgetMs - activeElapsedMs`。若 `remainingMs <= 0`，直接以 `TIMED_OUT(ACTIVE_BUDGET_EXCEEDED)` 结束；否则设定本段截止时刻 `segmentDeadlineAt = resumedAt + remainingMs`（恢复后重新排队拿锁与继续执行的时间均计入本段）。若运行经历多次挂起，每段活跃耗时累加进 `activeElapsedMs`。
   - **超限收敛**：活跃段越过 `segmentDeadlineAt` 时触发 `CancellationToken.cancel(TIMED_OUT)` 并通过单终态 CAS 将 `runs` 置为 `TIMED_OUT(ACTIVE_BUDGET_EXCEEDED)`（覆盖 TC-022-04 的 `40s + >20s` 场景）。
2. **时钟二：独立交互等待期限（Wait Expiration，默认 `15m`，可配置 `sableos.interaction.default-wait-timeout`，上限 `sableos.interaction.max-wait-timeout`）**：
   - 创建 `RunInteraction` 时固化 `expiresAt = createdAt.plus(effectiveWaitTimeout)`（请求级可选 `waitTimeoutSeconds` 受上限裁剪）。
   - 到期驱动由三层保障：(a) 轻量级后台清扫器（`InteractionExpiryScheduler`，基于注入 `Clock` 周期扫描 `status='PENDING' AND expires_at <= now`）；(b) `respond(...)` 与 `getStatus(...)` 执行时的惰性到期检查；(c) 进程启动期 `InteractionStartupReconciler` 扫描。任一层发现到期即走同一原子 CAS：`run_interactions` `PENDING → EXPIRED`，`runs` `WAITING_INPUT → TIMED_OUT(INTERACTION_WAIT_EXPIRED)`。

### Rationale

- 精确满足 FR-003 全部条款：受理即计排队与活跃、等人不占预算、恢复绝不重置、等待有独立可配期限。
- 全链路基于可注入 `Clock`，自动化测试无需 `Thread.sleep(90_000)`，可秒级确定性验证 TC-022-01 与 TC-022-04。

### Alternatives Considered

- **继续使用单字段 `runs.deadline_at` 并在恢复时顺延**：被否决。仅用 `deadline_at` 容易在多次挂起或重启期间丢精度，且无法向调用方审计精确展示「已消耗活跃时间（如 25s）」与「剩余活动预算」。把 `activeBudgetMs` / `activeElapsedMs` 明确保存在 `SuspendedRunState` 中，同时在恢复段同步更新 `runs.deadline_at = resumedAt + remainingMs` 供 018 既有超时视图一致呈现，是兼顾清晰与兼容的最优解。

## D-04: `TargetVersionResolver` 绑定实际目标、配置/资源版本与无密摘要

### Decision

在 `sableos-core` 定义 `TargetVersionResolver` SPI（及组合路由器 `CompositeTargetVersionResolver`），在 `sableos-tool` 实现具体工具解析器，在创建 `APPROVAL` 请求时计算并固化 `ResolvedTarget`：

1. **绑定四元组**：
   - `logicalTarget`：模型入参中的逻辑目标名（如 `notify` 的 `channel = "ops"` 或 `"default"`）。
   - `resolvedTarget`：经实时解析且脱敏的**实际目标展示值**（例如 `notify` 查实时 `NotifyChannelStore` 得到 `https://hooks.a.example/alert`，若 URL 带查询参数/token 则剥离敏感段后再展示）。
   - `targetVersion`：覆盖实际目标及配置/资源版本的不可伪造指纹（SHA-256 十六进制）：
     - `notify`：实时查询 `NotifyChannelStore`（完全复用 `NotifyTools` 的缺省/按名解析语义），计算 `SHA-256("notify|" + view.name() + "|" + view.type() + "|" + view.url() + "|" + canonicalJson(view.config()) + "|" + view.updatedAt().toEpochMilli())`。当管理员把渠道 `ops` 从接收器 A 改到同样在白名单内的接收器 B 时，即便工具入参 `{"channel":"ops","content":"..."}` 一字未改，`resolvedTarget` 与 `targetVersion` 均立即变化！
     - `http_post` / `http_get` / `web_fetch`：解析规范化完整 URL（含 scheme/host/port/path/query）与方法、请求头键集合，计算 `SHA-256`；展示值对 URL 查询参数和 `Authorization` 等敏感头做脱敏。
     - `write_file` / `edit_file`：解析工作区规范相对路径，读取当前文件存在性、长度与内容 SHA-256（不存在记 `ABSENT`）作为 `targetVersion`。
     - `shell_exec`：解析工作目录绝对规范路径与完整命令串的 `SHA-256`。
     - 通用 / MCP / 未来工具兜底：`resolvedTarget = toolName`、`targetVersion = "args:" + paramsHash`。
   - `paramsHash`：对工具入参 JSON 按键名递归排序、移除多余空白后的规范 JSON 计算 SHA-256，确保参数任何键值篡改必被检出。
   - `paramsSummary`：通过 018 的 `SensitiveDataSanitizer` 对所有已配置密钥（Provider/MCP/通知渠道 secret）与通用凭据模式（Bearer、`api_key`、`token`、`password`、Webhook URL token 等）做脱敏并截断（≤ 512 字符）后生成的展示摘要；原始敏感参数绝不进入审批展示、SSE 事件或日志。

### Rationale

- 精准解决「同名渠道换绑 / 隐式重指向」攻击与误操作场景（FR-005、TC-022-02）：审批人批准的是「向接收器 A（版本 V1）发送摘要 S」，而不是对逻辑名 `ops` 的空白支票。
- `TargetVersionResolver` 接口落 `sableos-core`，实现落 `sableos-tool`，严格满足 `ArchitectureTest` 依赖倒置红线。

### Alternatives Considered

- **仅对工具入参 `argumentsJson` 做哈希绑定**：被否决。对 `notify(channel="ops", content="hi")` 而言，把 `ops` 的 URL 从 A 改为 B 时 `argumentsJson` 完全不变，仅做参数哈希会直接放行向 B 发送，违反 FR-005 与 TC-022-02。

## D-05: 批准后执行前实时复核闭环（取消、目标版本、021 授权、沙箱）

### Decision

在批准成立且恢复任务拿到会话锁后、**实际调用 `tool.execute(...)` 之前**，强制按固定顺序执行四重实时门禁：

1. **门禁 1 — 取消与终态复核**：检查 `CancellationToken.isCancelled()` 与数据库最新 `runs.status`；若批准后执行前收到 `cancel` 或活跃预算已耗尽，立即中止（`execution_outcome = NONE`，工具执行 **0 次**）。
2. **门禁 2 — 实际目标、版本与参数哈希复核**：使用同一套 `TargetVersionResolver.resolve(toolName, rawArgumentsJson)` 重新解析实时状态，严格比对 `resolvedTarget`、`targetVersion`、`paramsHash` 三项与 `run_interactions` 持久化记录是否完全一致：
   - 若工具入参被篡改或渠道已不存在：原批准置为失效（`invalidation_reason = 'TARGET_NOT_FOUND'` 或 `'PARAM_HASH_MISMATCH'`），写 `tool_invocations(execution_mode='DENIED')`，向 `ReActLoop` 返回拒绝结果，**0 次执行**。
   - 若实际目标或配置版本发生漂移（如 `ops` 从 A 切换为 B）：原批准立即失效（`invalidation_reason = 'TARGET_VERSION_CHANGED'`，`execution_outcome = NONE`），写一条 `tool_invocations(execution_mode='DENIED', error_message='审批目标或配置版本已变更，原审批失效')`。随后若 `sableos.interaction.reprompt-on-target-drift = true` 且新目标通过 021 授权与沙箱预检、且剩余活跃预算充足，则自动为新目标/新版本重新挂起生成一条**新的 `PENDING` 审批请求**（旧请求永久失效，新目标未经新批准绝不执行）；若关闭自动重提或新目标本身不合法，则直接把失效拒绝反馈给 `ReActLoop`。无论哪种分支，**B 的接收次数严格为 0**。
3. **门禁 3 — 021 实时授权交集复核**：以最新 `ProfileRegistry.get(session.profileName())`、当前 `ToolGrant`（含运行期 `revokedTools`）和实时 `ToolCatalog.isAvailable(toolName)` 重新调用 `ToolAuthorizationService.authorizeExecution(...)`；若在等待期间 Profile 移除了该工具或该工具被撤权/禁用，直接拒绝执行、落 `tool_invocations(execution_mode='DENIED')` 并反馈给运行。
4. **门禁 4 — 沙箱白名单双重保障**：
   - 在写 `DISPATCHING` 之前，先经 `InteractionSandboxChecker` 对解析后的实际目标做沙箱预检（例如对 `notify` 的 live URL 调 `sandbox.enforce(HTTP_REQUEST, url)`）；若等待期间管理员撤销了该白名单，直接拒绝、落 `DENIED`（不进入 `UNKNOWN` 态），外部接收器收到 **0 次**；
   - 真正进入 `tool.execute(...)` 时，工具自身首行 `sandbox.enforce(...)`（及 `NotifyTools` 的 `enforce` 先于 `send`）继续原样执行——**审批绝不扩大、绕过或缓存沙箱权限**。

### Rationale

- 完整覆盖 FR-006 与 TC-022-02 全部变体：参数篡改、渠道换绑（A→B）、Profile/Grant 撤权、白名单撤销、批准后执行前取消。
- 把沙箱预检放在写入 `DISPATCHING` 之前，避免「白名单已撤销但误标为 `ExecutionOutcome.UNKNOWN`」的假阳性故障。

### Alternatives Considered

- **在提交批准的 HTTP 请求线程里做复核后直接同步执行工具**：被否决。HTTP 线程执行工具会阻塞审批 API 响应、破坏会话写入锁串行次序，且在审批提交与拿到会话锁之间仍存在 TOCTOU 窗口；复核必须紧贴实际执行前在会话锁内完成。

## D-06: 单次状态迁移 CAS 竞争收敛（决定 / 幂等重放 / 冲突 / 到期 / 取消 / 批准后执行前取消）

### Decision

建立「数据库乐观锁条件 UPDATE + 运行级条纹 `ReentrantLock`」双层并发收敛机制：

1. **离开 `PENDING` 的唯一原子关口**：所有可能使 `run_interactions` 离开 `PENDING` 的路径（`ANSWERED` / `APPROVED` / `DENIED` / `EXPIRED` / `CANCELLED`）全部走同一条条件 SQL：
   ```sql
   UPDATE run_interactions
      SET status = :targetStatus,
          decided_by_principal_id = :principalId,
          decision_payload_json = :decisionPayloadJson,
          decision_note = :decisionNote,
          decided_at = :decidedAt,
          version = version + 1,
          updated_at = :updatedAt
    WHERE request_id = :requestId
      AND status = 'PENDING'
      AND version = :expectedVersion
   ```
   - 影响行数 `== 1`：当前操作赢得唯一合法迁移；随后在同一步协同迁移 `runs`：
     - 合法决定（`ANSWERED`/`APPROVED`/`DENIED`）→ 条件更新 `runs` `WAITING_INPUT → RUNNING`（`waiting_request_id = NULL`）；若 `runs` 已被并发取消导致更新为 0，则不启动恢复。
     - 到期（`EXPIRED`）→ 调用 018 单终态 CAS 将 `runs` 置为 `TIMED_OUT(INTERACTION_WAIT_EXPIRED)` 并发布唯一 `RUN_TERMINAL`。
     - 取消（`CANCELLED`）→ 触发 `CancellationToken.cancel(USER_CANCELLED)` 并通过单终态 CAS 将 `runs` 置为 `CANCELLED(USER_CANCELLED)` 并发布唯一 `RUN_TERMINAL`。
   - 影响行数 `== 0`：重读最新持久化行并分类处理：
     - **幂等重放**：若当前请求是 `respond(...)`、现有记录状态与本次目标状态一致、操作者 `principal.id()` 一致且规范化决策载荷（选项、文本、备注）完全相同 → 返回 `200 OK`（`idempotentReplay = true`），**严禁再次触发恢复或二次执行**。
     - **冲突或已关闭**：若是不同决定（如已 `APPROVED` 后又提交 `DENIED`，或已 `ANSWERED` 提交不同答案）、或已 `EXPIRED` / `CANCELLED` → 抛出 `InteractionConflictException`（`HTTP 409 Conflict`），绝不覆盖已生效决定。
2. **惰性到期先于决策**：`respond(...)` 在执行 `PENDING → ANSWERED/APPROVED/DENIED` 前先判断 `clock.instant().compareTo(interaction.expiresAt()) >= 0`；若已到期，先触发 `expire(requestId)` 的 `PENDING → EXPIRED` CAS，再向调用方返回 `409 Conflict`（已过期）。
3. **批准后执行前取消（Post-Approval Pre-Exec Cancel）**：
   - 当 `APPROVE` 先赢得 `PENDING → APPROVED` 且 `runs` 切为 `RUNNING` 后，在恢复线程进入 `DISPATCHING` 之前，若 `POST /api/v1/runs/{runId}/cancel` 到达：
     - `cancel` 通过 `RunStore.transitionToTerminal(runId, CANCELLED, ...)` 赢得终态并触发 `CancellationToken.cancel(USER_CANCELLED)`；
     - 恢复线程在每条门禁点（尤其在写入 `DISPATCHING` 之前，在按 `runId` 分条的 `ReentrantLock` 内）核对 `runs.status` 与 `CancellationToken`：发现已取消即立即退出，更新 `invalidation_reason = 'CANCELLED_BEFORE_EXECUTION'`、`execution_outcome = NONE`，外部动作执行 **0 次**。
   - 若工具已经开始执行（已进入 `DISPATCHING`），再次收到相冲决定（如 `DENIED`）时，`run_interactions.status` 早已是 `APPROVED`，直接命中 `409 Conflict`，不覆盖决定、不重跑工具。

### Rationale

- SQLite `transaction_mode=IMMEDIATE` 与 PostgreSQL 行锁保证条件 `UPDATE ... WHERE status = 'PENDING' AND version = ?` 具有严格串行化原子性，在多并发线程/门闩竞争下数学上保证至多一条路径赢得迁移（TC-022-03）。
- 零 `synchronized` 持锁阻塞，全部采用条纹 `ReentrantLock`，完全合规 JDK 21 虚拟线程约束。

### Alternatives Considered

- **先 `SELECT` 判断状态再 `save()` 覆盖**：被否决。在并发竞争下存在经典 check-then-act 丢失更新，会导致决定与取消同时成功或覆盖已有决定。

## D-07: 017 软归档会话的等待连续性

### Decision

严格遵守 017 软归档语义，确保软归档与正在等待的明确会话运行互不破坏：

1. **归档不触发取消**：`SessionApiController.archive`（`DELETE /api/v1/sessions/{id}`）及 `JpaSessionManager.archive(id)` 仅将 `sessions.status` 置为 `'archived'` 并写 `archived_at`，**绝不取消**该会话上已进入 `WAITING_INPUT` 的运行，也不关闭其 `PENDING` 交互请求。
2. **归档态合法恢复**：当已认证且获准的主体在等待有效期内对已软归档会话的 `PENDING` 请求提交合法答复/批准时：
   - 同样完整校验身份（`401`）、对象授权与可审批权限（`403`）、请求未过期未取消（`409`）；
   - `SessionManager.get(sessionId)` 按 017 契约仍可读取 `archived` 会话，恢复逻辑加载该会话并继续原 `runId`；
   - `SessionStore.save(session)` 写回恢复产生的新消息与 `history_version` 时，**保持既有 `status = 'archived'` 与 `archived_at` 不变**（不把已归档会话偷偷复活为 `active`）。

### Rationale

- 精确兑现 `spec.md` Edge Cases 第 4 条与 TC-022-06：「软归档遵循 017。按明确标识发起的运行已在等待时，归档本身不作取消处理，恢复仍验身份、请求和有效期」。

### Alternatives Considered

- **归档时级联取消等待中的运行**：被否决，直接违背 `spec.md` 明确定义的边界规则与 TC-022-06。

## D-08: 崩溃/重启恢复与 `ExecutionOutcome.UNKNOWN` 对账（严禁盲目重放）

### Decision

将已批准外部动作的执行划分为明确的三阶段持久化状态机（`execution_phase` / `execution_outcome`），并与 018 启动期孤儿收敛协同：

1. **执行前落盘预写日志（Write-Ahead Dispatch Marker）**：
   - 在四重门禁全部通过后、调用外部工具前，将 `run_interactions` 原子更新为 `execution_phase = 'DISPATCHING'`、`execution_outcome = 'UNKNOWN'`、`dispatched_at = now`（独立事务立即提交）。
   - 随后执行工具并由 `ToolExecutor` 写入 `tool_invocations`（携带原 `run_id`、`tool_call_id`、`execution_mode = 'REAL'`）。
   - 工具返回且 `tool_invocations` 落库后，将 `run_interactions` 更新为 `execution_phase = 'COMPLETED'`、`execution_outcome = 'CONFIRMED'`、`execution_tool_invocation_id = <id>`、`completed_at = now`。
2. **进程启动期分类恢复（`InteractionStartupReconciler`，须在 018 通用孤儿收敛前/协同执行）**：
   - **分支 A：`runs.status = 'WAITING_INPUT'`**：
     - 018 的 `reconcileOrphanedRuns` 只收敛 `status IN ('ACCEPTED', 'RUNNING')`，天然保留 `WAITING_INPUT`。
     - `InteractionStartupReconciler` 遍历每条 `WAITING_INPUT` 运行：
       - 若关联 `PENDING` 交互已过 `expires_at` → CAS `PENDING → EXPIRED`，`runs` 置为 `TIMED_OUT(INTERACTION_WAIT_EXPIRED)`；
       - 若 `suspended_state_json` 缺失、JSON 损坏或 `schemaVersion` 不兼容 → `runs` 置为 `FAILED(RESUME_STATE_INVALID)`，同步关闭对应 `PENDING` 交互为 `CANCELLED` 并留痕；
       - 若未过期且状态有效 → 保持 `WAITING_INPUT` 与 `PENDING` 不动，等待合法调用方提交决定后按原 `runId` 恢复（TC-022-06 第一组）。
   - **分支 B：`runs.status = 'RUNNING'` 且存在 `APPROVED` 交互处于 `execution_phase = 'DISPATCHING'` / `execution_outcome = 'UNKNOWN'`**：
     - **严禁盲目重新执行外部工具！**
     - 首先调用 `ActionReconciliationProbe.reconcile(run, interaction)` 核验可信证据：
       1. 检查 `tool_invocations` 是否已按 `(run_id, tool_call_id)` 写入真实结果记录；
       2. 若适配器/工具注册了外部幂等回执对账探针，查询外部可核验证据。
     - 若对账返回 `CONFIRMED`（可核验证据证明已完成）→ 更新 `run_interactions.execution_outcome = 'CONFIRMED'`、`execution_phase = 'RECONCILED'`，按对账结论记录 `runs` 状态（或标记 `FAILED(RESTART_INTERRUPTED)` 同时审计注明动作已确认完成，不重放）。
     - 若对账返回 `UNKNOWN`（无足够证据确认外部是否收到或执行成功）→ 保持 `execution_outcome = 'UNKNOWN'`、`execution_phase = 'RECONCILED_UNKNOWN'`，以 `runs.status = 'FAILED'`、`terminal_reason = 'EXTERNAL_ACTION_OUTCOME_UNKNOWN'`、`error_message = '已批准动作可能已对外执行但结果未确认，为避免重复投递未自动重放'` 终结该运行，并在 `tool_invocations` 记一条关联原 `run_id` 与 `tool_call_id` 的对账审计（`execution_mode = 'SKIPPED'`、`success = false`），确保外部接收器累计只收到 **1 次**且全部审计归属原 `runId`（TC-022-06 第二组）。
   - **分支 C：普通 `ACCEPTED` / `RUNNING` 孤儿运行（含 `PRE_EXEC` 尚未发出外部请求的批准运行）**：
     - 按 018 原规则收敛为 `FAILED(RESTART_INTERRUPTED)`，不自动在后台重跑。

### Rationale

- 分布式/外部副作用调用（Webhook/HTTP/通知）在没有外部幂等协议时处于「至少一次 vs 至多一次」两难；`spec.md` FR-007 明确选择了**安全优先的「至多一次 + 证据对账 + 结果未知显式报告」**。预写 `DISPATCHING/UNKNOWN` 标记让崩溃点可观测，彻底杜绝静默重复发送。

### Alternatives Considered

- **重启后对所有 `APPROVED` 但未记录结果的交互自动重执行一次**：被否决。当崩溃发生在「外部接收器已收包并处理，本地写审计前」的窗口时，自动重放会让外部接收器收到 2 次，直接违反 FR-007 与 TC-022-06。

## D-09: 认证授权、可审批者规则与无人值守/旧入口回归

### Decision

1. **前置信任门槛（Assumptions）**：
   - 显式启用 `interactive = true` 的 Web 流式运行必须在 `sableos.security.mode == enforced` 且调用方为已验证非匿名 `Principal` 时才可用。
   - 若服务端未配置可信身份（处于 `unauthenticated-local`）或调用方未认证 → 拒绝开启 Web 交互（未认证返回 `401 UnauthenticatedException`；未启用可信身份模式返回 `403 ForbiddenException`，提示「未配置可信身份，Web 交互审批不可用」）。
2. **对象授权 + 角色权限双检（FR-004、TC-022-02）**：
   - `GET /api/v1/runs/{runId}/interactions`：先验 `Principal`（`401`），再验 `AccessAuthorizer.requireRunAccess(principal, run, RunAction.READ)`（`403`）；对具有全局审批权限的主体（`eligibleRoles` 命中且通过对象范围检查）允许查看待审批请求。
   - `POST /api/v1/interactions/{requestId}/respond`：
     - 未认证 → `401`；
     - 已认证但既无会话/运行访问权，又不在该请求的 `eligiblePrincipalIds` / `eligibleRoles` 集合内 → `403`（零状态写入）；
     - 缺省可答复/审批者集合：
       - `QUESTION`：默认 `eligiblePrincipalIds = [initiatorPrincipalId]`、`eligibleRoles = ["ADMIN"]`（原发起人或管理员可答复，其他无关已认证用户返回 `403`）；
       - `APPROVAL`：默认 `eligibleRoles = sableos.interaction.approver-roles`（默认 `["APPROVER", "ADMIN"]`），同时要求主体具备该运行/Agent 的访问授权（`principal.isAdmin() || principal.id().equals(run.ownerPrincipalId()) || principal.allowedAgents().isEmpty() || principal.allowedAgents().contains(run.profileName())` 且持有审批角色）。当 `initiator` 本身具备 `APPROVER`/`ADMIN` 角色时可直接审批；当 `initiator` 是普通 `USER` 且无审批角色时，需由授权审批者审批（无审批角色提交一律 `403`）。
3. **非交互与无人值守入口回归（TC-022-04）**：
   - 原同步 HTTP（`POST /api/v1/sessions/{id}/messages`、`POST /api/v1/agents/{name}/session/messages`、`POST /api/v1/agents/{name}/invoke`）：`interactiveEnabled = false`，保持 5 字段信封、60s 上限与 `504`；遇到 `ask_user` 或需审批动作快速失败/拒绝，不创建 `run_interactions` 行。
   - 新流式 HTTP 默认 `interactive = false`：与 018 行为完全一致，遇到 `ask_user` 快速失败。
   - 定时任务（`AgentScheduler`）与未来 webhook 等无人值守入口：`interactiveEnabled = false`，遇到 `ask_user` 或需审批动作快速失败/拒绝，零等待记录。
   - CLI（`sableos chat` / `CliChannel`）：`WebApplicationType.NONE` 继续装配 `ConsoleUserInteraction`，既有控制台 `ask_user` 问答完全保留；`askStructured` 在终端打印编号选项并读行。

### Rationale

- 完整复用 018 的 `Principal` / `AuthenticationResolver` / `AccessAuthorizer`，不引入第二套身份体系，不膨胀为组织审批流（严守原则 VIII）。
- 清晰区分三类调用者（未认证 `401` / 已认证无权 `403` / 合法审批者 `200`），且普通同步与无人值守入口默认 fail-fast，零挂死风险。

### Alternatives Considered

- **默认对所有 Web 流式请求自动启用交互等待**：被否决。违背 FR-001「Web 交互运行采用显式启用」，且会导致未预期交互的调用方或旧自动化脚本无限等待直到等待期限到期。
