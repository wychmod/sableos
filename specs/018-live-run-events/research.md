# Research: 流式输出与运行进度（018-live-run-events）

> 每条决策给出「问题 → 选择 → 理由 → 被否方案」，覆盖 Phase 0 全部技术不确定点与并发/安全不变量。

## D-01 OpenAI 兼容真实流式增量与 `internalToolExecutionEnabled(false)` 双重护栏

- **问题**：现有 `ProviderService` 只有同步 `chat(...)`，`ProviderChatModelFactory` 只给 `OpenAiApi` 配了 `RestClient.Builder`，没有配置流式客户端。如何交付真实正文增量（上游未发 B 时前端已见 A），同时确保不启用 Spring AI 自动工具执行、不向 `core`/`web` 泄漏 Reactor、且无增量 Provider 不伪造分段？
- **选择**：
  1. 在 `sableos-core` 的 `ProviderService` 上新增 `default ProviderResponse chatStream(String sessionId, Profile profile, ProviderRequest request, StreamDeltaConsumer deltaConsumer, CancellationToken cancellationToken)`，默认委托 `chat(...)`（零破坏现有测试替身）。
  2. 在 `ProviderChatModelFactory` 构造 `OpenAiApi` 时，补充 `.webClientBuilder(webClientBuilder())`：底层用同一个 JDK 21 `HttpClient`（HTTP/1.1、`Redirect.NEVER`、connect 10s）包装 `JdkClientHttpConnector`，并设响应读超时 120s。`spring-webflux` 6.2.19 已由 `spring-ai-openai` 1.1.8 传递引入，无需新增 Maven 依赖。
  3. 在 `SpringAiProviderServiceImpl.chatStream(...)` 中：
     - **显式能力判定**（宪法原则 IV）：依据 `ProvidersProperties` 声明类型判断——`openai`（`OpenAiChatModel`）走真实流式 `model.stream(prompt)`；`mock` 与首版 `dashscope` 走非流式回落 `chat(...)`，拿到完整 `ProviderResponse` 后若有正文则**一次性**回调 `deltaConsumer` 整段交付（绝不按字/按句切分模拟增量，满足 Edge Case 1 与 `TC-018-01` 对照组）。
     - **禁用自动工具执行**（宪法原则 III）：流式请求的 `OpenAiChatOptions` 与默认选项双处强制 `.internalToolExecutionEnabled(false)`，并开启 `.streamUsage(true)`（向 OpenAI 兼容端发送 `stream_options.include_usage=true` 以在尾块拿到 token 用量写入 `llm_calls`）；`ToolSchemaAdapter.call()` 继续无条件抛 `IllegalStateException` 作为最后一道防线。
     - **Reactor 边界隔离**：在 `SpringAiProviderServiceImpl` 内部订阅 `Flux<ChatResponse>`，把每个 chunk 写入有界 `LinkedBlockingQueue`（仅服务单次调用），并将 `Disposable::dispose` 注册到 `CancellationToken`。调用方虚拟线程同步阻塞拉取队列，每收到非空文本立即回调 `deltaConsumer.onTextDelta(delta)` 并累积 `fullText`，收集各块归并后的 `ToolCallRequest` 与最后非空 `Usage`。一旦 `cancellationToken` 触发，立即 `dispose()` 断开上游 HTTP 流，落 `success=false` 审计后抛出 `RunCancelledException` / `RunTimedOutException`。
     - **H3 依赖核实项**：实现阶段需以本地 JDK `HttpServer` 协议桩对锁定版本 `spring-ai-openai 1.1.8` 实测确认：① chunk 级文本按到达顺序实时触发 `onNext`；② 流式 tool call 分片由 Spring AI 内部合并且 `internalToolExecutionEnabled(false)` 下零自动执行；③ 上游省略 `tool_call.id` 时由适配器补稳定回退 ID（如 `call-<runId>-<turn>-<idx>`），确保 `toolCallId` 恒非空。
- **理由**：复用 Spring AI 协议解析与 tool call chunk 归并，满足原则 III/IV，同时守住 Spring MVC + 虚拟线程架构红线。
- **被否**：
  - 让 `ProviderService` 直接返回 `Flux<RunEvent>` → 把 Reactor 泄漏到 `core` 与 `web`，污染整个同步虚拟线程栈。
  - 在 `sableos-provider` 绕过 Spring AI 手写 OpenAI SSE 客户端 → 重复造协议与工具分片拼接轮子，且与原则 III 背离。
  - 用 `chat(...)` 拿完全文后再按字符拆成多个 `TEXT_DELTA` → 违反 Edge Case 1 与 SC-001（「上游未发 B 时先到 A」）。

## D-02 单终态 CAS、并发取消/超时/完成竞态与锁顺序

- **问题**：一次运行可能同时面临「正常完成」「模型/工具异常」「60 秒截止到期」「用户并发发两次取消」四种收敛驱动。如何保证有且只有一个终态、零额外步骤、且不发生 JDK 21 虚拟线程 pinning 或死锁？
- **选择**：
  1. **状态机单调收敛**：非终态 `{ACCEPTED, RUNNING, WAITING_INPUT}`，终态 `{COMPLETED, FAILED, TIMED_OUT, CANCELLED}`。任何向终态的迁移都经过 `RunCoordinator.tryTransitionToTerminal(...)`。
  2. **内存 + 数据库双重 CAS**：
     - 内存侧按 `runId` 使用 64 条分条 `ReentrantLock`（与 `AgentService` 同款防内存泄漏设计；严禁 `synchronized`）保护活跃运行的内存状态与事件序号分配，**持锁期间绝不做任何阻塞 I/O**。
     - 落库侧执行条件更新：`UPDATE runs SET status = :target, terminal_reason = :reason, error_message = :err, partial_output_incomplete = :incomplete, last_seq = :seq, finished_at = :now, updated_at = :now WHERE run_id = :runId AND status IN ('ACCEPTED', 'RUNNING', 'WAITING_INPUT')`。仅当受影响行数为 `1` 时，才确认本次迁移胜出并向 `RunEventBus` 发布唯一 `RUN_TERMINAL` 事件；受影响行数为 `0` 时，回读已胜出的权威终态并返回（幂等）。
  3. **完成态发布时序（FR-003）**：`AgentService` 在会话锁内完成 `reActLoop.run(...)` 并成功 `sessionStore.save(session)`（增量写入 `messages_json` 与 `history_version + 1`）**之后**，才调用 `tryTransitionToTerminal(runId, COMPLETED, ...)` 并发布 `RUN_TERMINAL(COMPLETED)`。若在 `save` 之前 `CancellationToken` 已触发（取消/超时先到），则放弃保存半成品历史、保留已发生的 `llm_calls`/`tool_invocations` 审计、标 `partialOutputIncomplete = (emittedTextChunks > 0)` 并直接退出。
  4. **锁顺序不变量**：`AgentService` 持有 `sessionLock`（分条 `ReentrantLock`）串行化同一会话写入；`RunCoordinator` 的 `runLock` 仅在纯内存状态检查/序号递增时短暂持有后立即释放，**绝不在持有 `runLock` 时获取 `sessionLock` 或执行 JDBC/HTTP**，从根源消除 AB-BA 死锁与虚拟线程 pinning。
- **理由**：条件 SQL UPDATE 保证进程内/持久化事实唯一，分条 `ReentrantLock` 避免锁表增长和 JDK 21 pinning，先落库再发 `COMPLETED` 消除客户端立即查会话读到旧数据的竞态（TC-018-01）。
- **被否**：
  - 仅用内存 `AtomicReference` 判终态再无条件 `repository.save` → 可能与重启收敛或并发更新互相覆盖。
  - 在 `synchronized(run)` 内执行 `sessionStore.save` 与 `emitter.send` → JDK 21 虚拟线程 pinning，高并发吞吐雪崩。

## D-03 60 秒总时限（含排队与断线）与可注入 `Clock`

- **问题**：FR-005 与 TC-018-07 要求：普通 Web 流式运行默认自**受理时刻**起计 60 秒，同一会话的**排队等待时间**和执行时间均计入，连接断开不重置计时；测试需要在毫秒级推进模拟 25 秒排队与 60 秒到期，不能真睡 60 秒。
- **选择**：
  1. `RunCoordinator` 注入 `java.time.Clock`（生产默认 `Clock.systemUTC()`，测试注入可变 `MutableClock`）以及可替换的截止触发机制（默认单守护线程 `ScheduledExecutorService` 触发 `evaluateDeadline(runId)`，测试中也可在推进 `Clock` 后由调度器或显式 `sweepExpiredRuns()` 立即判定）。
  2. 受理时即固化：`acceptedAt = clock.instant()`，`deadlineAt = acceptedAt.plus(effectiveTimeout)`（默认 `sableos.run.default-timeout=60s`，一经受理不再因排队或断线修改）。
  3. **可中断有界排队**：`AgentService` 对带 `RunContext` 的运行，获取 `sessionLock` 时改用 `while (!lock.tryLock(sliceMs, TimeUnit.MILLISECONDS))`（短时间片如 50ms，每次醒来按 `clock.instant()` 检查 `deadlineAt` 与 `cancellationToken.isCancelled()`）：
     - 若排队期间已被取消 → 立即跳出，不进入 `ReActLoop`，收敛 `CANCELLED`；
     - 若排队耗去 25 秒后拿到锁 → 剩余预算天然只剩 35 秒；
     - 若排队已耗满 60 秒 → 直接触发 `RunTimedOutException` 收敛 `TIMED_OUT`，零模型/工具调用。
  4. 执行期间，每轮模型调用前、每次工具执行前、以及流式队列等待时均按 `deadlineAt - clock.instant()` 设定剩余超时，并在 watchdog 到期时触发 `cancellationToken.cancel(TIMED_OUT)` + 中断执行虚拟线程。
- **理由**：彻底把「受理后总时限」统一到单一 `deadlineAt` 锚点上，同时让 TC-018-07 在单元测试/集成测试中确定性毫秒级跑通，无 `Thread.sleep(60_000)` 抖动。
- **被否**：
  - 拿到会话锁后才开始算 60 秒 → 违反 FR-005 与 TC-018-07（排队 25 秒未计入）。
  - 复用 `SseEmitter` 的 servlet 超时控制运行截止 → 客户端一断线就提前取消或重置计时，违反 FR-006。

## D-04 SSE 订阅者隔离、有界队列与断线语义

- **问题**：缓慢消费方或网络断线不能阻塞正在跑的 Agent 或其他会话；断线不能取消运行；首版不做逐事件补发。
- **选择**：
  1. `RunEventBus` 按 `runId` 维护 `CopyOnWriteArrayList<RunEventSubscriber>`。
  2. 每个 SSE 连接对应一个独立 `RunEventSubscriber`，内部持有固定容量 `ArrayBlockingQueue<RunEvent>`（默认 256，可配 `sableos.run.subscriber-queue-capacity`）和独立虚拟线程泵（或非阻塞排空任务）把事件写入 `SseEmitter`。
  3. 生产者发布事件仅做 `subscriber.offer(event)`（非阻塞）：
     - 队列未满 → 入队；
     - 队列已满（慢消费方）→ 标记该订阅者溢出并立即从总线摘除、关闭其 `SseEmitter`（日志记录 `warn`，不阻断生产者、不影响其他订阅者或会话）。
  4. 当 `SseEmitter` 触发 `onCompletion` / `onTimeout` / `onError` 或发送抛 `IOException`（客户端断线）时，**仅**从 `RunEventBus` 移除该订阅者，绝不调用 `RunCoordinator.cancel(...)`。
  5. 客户端断线后通过 `GET /api/v1/runs/{runId}` 查询最新状态或终态；若仍活跃且前端希望继续看后续事件，可调 `GET /api/v1/runs/{runId}/events` 重新附着（只收附着后的实时事件，不做首版历史逐条回放）。
  6. 若订阅时运行已处于终态（如极快完成或重连时已结束），`GET /api/v1/runs/{runId}/events` 直接推送一条反映当前终态的 `RUN_TERMINAL` 后正常关闭流。
- **理由**：生产者与慢消费方完全解耦；断线仅退订不杀任务，严格符合 FR-006 与 Edge Case 4。
- **被否**：
  - 在 `ReActLoop` 线程直接同步调 `emitter.send(...)` → 慢客户端的 TCP 反压会直接卡死 ReAct 线程和会话锁。
  - 首版把每条 `TEXT_DELTA` 全量落 SQLite 做事件溯源重放 → 过度设计且增加 SQLite 写锁争用，违背 Edge Case 4（「首版逐事件补发留待后续」）。

## D-05 可信身份解析、对象授权与受保护会话跨入口防护

- **问题**：FR-004 要求：① 新入口必须由服务或可信部署入口验证调用者身份，拒绝未认证访问；② 客户端自报 `userId`、标识或内网 IP 均不能证明授权；③ 已验证主体按会话归属或显式授权逐次校验发起、订阅、查询、取消；④ 受保护会话通过旧入口读取、列出、修改或运行时同样核验权限；⑤ 既有无认证部署模式仍适用于独立可信工作区的未受保护会话（保证既有测试与本地零配置体验不回归）。
- **选择**：
  1. 在 `sableos-core` 定义 `com.sableos.core.security` 底座：`Principal`、`PrincipalType`、`PrincipalContext`（普通 `ThreadLocal`）、`AuthenticationResolver`、`AccessAuthorizer`、`SessionVisibility`（`PROTECTED` / `UNPROTECTED`）、`UnauthenticatedException`（401）、`ForbiddenException`（403）。
  2. 在 `sableos-web` 提供 `WebAuthenticationResolver` 支持三种可信凭证来源（按序解析，不信任任何未签名自定义头或请求体 `userId`，不按 IP/回环地址自动授信）：
     - **静态 Bearer Token**（`Authorization: Bearer <token>`）：与 `sableos.security.tokens` 配置项做常量时间比对（`MessageDigest.isEqual`），命中后构造可信 `Principal(id, type, roles, allowedAgents)`；
     - **HMAC 签名网关头**（部署于认证反向代理之后）：校验 `X-Sableos-Principal` + `X-Sableos-Roles` + `X-Sableos-Timestamp` + `X-Sableos-Signature`（使用共享密钥 `sableos.security.gateway.shared-secret` 的 HMAC-SHA256 且时间戳在 ±300 秒内）；
     - **mTLS 客户端证书**（可选开关 `sableos.security.mtls.enabled=true`）：读取 `jakarta.servlet.request.X509Certificate` 经容器校验后的 Subject。
     - 均未提供有效凭证时返回 `Principal.ANONYMOUS`（不抛异常于 Filter 层，以免影响 `/actuator/health`、`/api/v1/health`、静态 `/admin/**` 页面加载）。
  3. **双模式与受保护会话绝对防线**（`sableos.security.mode`：`enforced` | `unauthenticated-local`，默认 `enforced` 面向新入口；旧入口未显式开启认证且会话为 `unprotected` 时允许兼容）：
     - **所有新端点**（`/api/v1/sessions/{id}/runs/**`、`/api/v1/runs/**`、`/api/v1/agents/{name}/session/runs/**`）：无条件要求已验证非匿名 `Principal`，否则一律 `401 Unauthorized`（即使配置了 `unauthenticated-local` 也不放行匿名调用新流式/运行端点，除非测试/部署提供有效凭据）。
     - **会话归属绑定**：当已认证用户调用 `POST /api/v1/sessions` 创建会话时，服务端强制以 `principal.id()` 作为 `owner_principal_id` 并设 `visibility = PROTECTED`（若请求体传入不同的 `userId`，忽略其作为所有权声明，不凭请求体 `userId` 越权）。
     - **受保护会话跨旧入口防护**：任何 `visibility = PROTECTED` 的会话，无论通过旧入口 `GET /api/v1/sessions/{id}`、`POST /api/v1/sessions/{id}/messages`、`DELETE /api/v1/sessions/{id}`、`GET /api/v1/agents/{name}/session*`，还是新入口，一律经 `AccessAuthorizer` 核验：
       - 未认证 → `401 Unauthorized`；
       - 已认证但既非 `owner_principal_id`、也无显式授权/系统管理员角色 → `403 Forbidden`；
       - `GET /api/v1/sessions` 列表 → 存储层下推过滤：未认证只可见 `visibility = 'unprotected'` 会话；已认证非管理员可见「自己拥有的 `protected` 会话 + `unprotected` 会话」（或在 `enforced` 模式下仅可见自己有权的会话），**绝不泄露其他用户的 `protected` 会话**！
  4. **关于旧测试兼容性**：既有单元测试（如 `SessionApiControllerTest`）通过 `MockMvcBuilders.standaloneSetup` 直接构造 Controller 时，若使用默认兼容构造或 `unauthenticated-local` 测试档，旧 `unprotected` 会话回归用例零破坏；同时新增完备的 `TC-018-05` 集成测试覆盖 `User A`、`User B`、未认证方、伪造 `userId` 与旧入口越权。
- **理由**：满足 FR-004 全部安全红线，零外部认证中间件依赖，且为 022/024–031/034 奠定统一 `Principal` + `AccessAuthorizer` 复用契约。
- **被否**：
  - 引入完整 Spring Security + JWT/OAuth2 + 用户数据库表 → 超出核心阶段与 018 范围，违背原则 VIII（SSO/多租户留扩展阶段）。
  - 信任回环地址 `127.0.0.1` 或请求头 `X-User-Id` 自动免认证 → 直接违反 FR-004（「客户端自报的 `userId`、标识和内网访问本身均不能证明授权」）。

## D-06 `SensitiveDataSanitizer` 与工具安全摘要策略

- **问题**：工具输出（如 `http_get` / `shell` / `read_file`）可能包含 API Key、Bearer Token、配置密钥或超大文本；直接透传到 SSE `TOOL_FINISHED` 事件或错误消息会泄露凭据（FR-004 / SC-003）。
- **选择**：
  1. 在 `sableos-core` 实现 `SensitiveDataSanitizer`：
     - **动态已配密钥字面匹配**：启动装配时向脱敏器注册当前实例已知密钥（`sableos.providers[*].api-key`、`memory.mem0.api-key`、`sableos.security.tokens[*].secret`、`sableos.security.gateway.shared-secret` 等非空且长度 ≥ 6 的值），任何文本命中精确字面量即替换为 `[REDACTED]`。
     - **通用凭据模式正则匹配**：覆盖 `Authorization: Bearer ...`、`sk-[A-Za-z0-9_-]{12,}`、`gh[pousr]_[A-Za-z0-9]{16,}`、`AKIA[0-9A-Z]{16}`、`(?i)(api[_-]?key|secret|token|password|passwd|access[_-]?key)\s*[:=]\s*["']?[^\s"',;}{]+`、URL `://user:pass@host`、私钥块 `-----BEGIN .* PRIVATE KEY-----` 等，一律替换为 `[REDACTED]`。
     - **日志专用入口**：`sanitizeForLog(String)` 在脱敏后固定以 `result.replaceAll("[\r\n]", "_")` 收尾，保持 findsecbugs CRLF 规则可静态识别的字面形态（AGENTS.md §5.3）。
  2. **工具进度安全摘要（不透传原文）**：
     - `TOOL_STARTED` payload 仅包含 `toolCallId`、`toolName`、`argumentSummary`（仅列出顶层参数键名及经脱敏截断 ≤ 120 字符的安全预览，不原样倾倒敏感参数值）。
     - `TOOL_FINISHED` payload 仅包含 `toolCallId`、`toolName`、`success`、`durationMs`、`summary`、`truncated`、`redacted`；其中 `summary` 经 `SensitiveDataSanitizer` 脱敏、空白规整并截断至最多 240 字符（失败时对 `errorMessage` 同样脱敏截断）。
     - `RUN_TERMINAL` 的 `errorMessage` 与 `runs.error_message` 落库前同样经过 `SensitiveDataSanitizer`。
     - 完整审计：`tool_invocations` 保持原有审计关联（通过 `run_id` + `tool_call_id` 逐条对账），且建议对入库 `error_message` / `result_json` 按策略保护或至少绝不在对外 SSE/REST 事件中泄露任何未脱敏原文。
- **理由**：默认安全（deny raw output in progress events），零凭据出现于 SSE 事件、错误响应与管理台渲染（SC-003）。
- **被否**：仅在前端用正则隐藏密钥 → 浏览器 DevTools 网络面板仍能看到 SSE 原始帧中的明文凭据，不满足安全验收。

## D-07 取消语义与正在执行中的工具处理

- **问题**：用户发出取消时，可能刚好有一个阻塞工具正在执行（如 `TC-018-03` 阻塞在门闩上）。取消应如何处理在途工作、会话写入和后续消息？
- **选择**：
  1. `POST /api/v1/runs/{runId}/cancel` 调用 `RunCoordinator.cancel(runId)`：
     - 幂等校验：若已终态，直接返回当前终态（`alreadyTerminal=true`）。
     - 若处于 `ACCEPTED` / `RUNNING`：触发 `cancellationToken.cancel(USER_CANCELLED)`（立即执行已注册回调：dispose 流式 LLM 连接、中断运行虚拟线程）并执行单终态 CAS 迁移到 `CANCELLED`、发布唯一 `RUN_TERMINAL(CANCELLED)`。
  2. `ReActLoop` 纪律：
     - 每轮调 Provider 前、每个 `ToolCallRequest` 调 `ToolExecutor.execute(...)` 前，都检查 `runContext.isCancellationRequested()`；一旦为真立即抛出 `RunCancelledException`，**后续新步骤数为零**。
     - 已经在执行中的工具收到线程中断后可能立刻失败退出，也可能忽略中断直到门闩释放返回结果：无论哪种情况，`ToolExecutor` 照常把该次工具调用的实际成败与 `runId`/`toolCallId` 写入 `tool_invocations` 审计表（FR-003「已发生的模型和工具调用保留实际审计」）。
  3. **会话串行化收尾（TC-018-03）**：
     - 即使取消请求已即时返回 `CANCELLED`，该运行占有的 `sessionLock` 仍须等到运行线程退出当前在途工具并在 `finally` 释放锁后，同会话的下一条消息才能进入（保证同会话写入串行化，不与残留工作交叉写 `sessions`）。
     - 运行退出时因检测到 `CANCELLED`，跳过 `sessionStore.save(session)`（避免把被取消的半成品写入历史），随后释放 `sessionLock`；第二条消息随即拿到锁，读取上一完整快照并正常完成。
- **理由**：兼顾「取消立刻生效、绝不启新步骤」与「已启动动作审计真实、会话锁不破损」两项硬要求。
- **被否**：
  - 取消时强行不等在途工具退出就释放 `sessionLock` → 残留工具回调与第二条消息并发操作会话/上下文，破坏串行化不变量。

## D-08 重启孤儿运行收敛

- **问题**：单实例进程在运行中途崩溃或重启，数据库中会残留 `status IN ('ACCEPTED', 'RUNNING')` 的行。重启后用户按 `runId` 查询必须看到明确的失败状态，不能永远停留在 `RUNNING`（FR-006 / TC-018-04）。
- **选择**：
  1. 新增 `RunStartupReconciler`（`sableos-boot`，实现 `ApplicationRunner`），在 Spring 容器启动完成、Flyway 迁移完成后立即执行一次幂等清理：
     - `runStore.reconcileOrphanedRuns(clock.instant(), "RESTART_INTERRUPTED", "服务重启导致运行中断")`
     - SQL 条件限定 `WHERE status IN ('ACCEPTED', 'RUNNING')`（刻意不包含 `WAITING_INPUT`，为 022 交互恢复规则预留明确边界！）。
     - 将其收敛为 `status = 'FAILED'`、`terminal_reason = 'RESTART_INTERRUPTED'`、`finished_at = now`、`updated_at = now`、`partial_output_incomplete = CASE WHEN last_seq > 1 THEN 1 ELSE 0 END`。
  2. 写入 INFO 级日志记录本次收敛条数。
- **理由**：启动即收敛，耗时毫秒级，查询 `GET /api/v1/runs/{runId}` 无需特殊分支即可稳定返回 `FAILED`；且天然与 022 的 `WAITING_INPUT` 恢复机制兼容。
- **被否**：懒收敛（只在查询时判断内存 map 里没有就改库）→ 会导致未查询过的孤儿运行长期污染活跃列表与监控指标。

## D-09 审计持久化关联（`run_id` / `attempt_index` / `tool_call_id`）与历史兼容

- **问题**：同一会话、同一合法入站 `traceparent`（即相同 `sessionId` + `traceId`）下可能运行多次，每次有多次模型调用和工具调用。重启后必须能按 `runId` 精确拆分各自审计，并按 `toolCallId` 逐条对账工具事件与审计表，同时妥善表达 V8 之前的历史记录缺少运行关联（FR-007 / SC-004）。
- **选择**：
  1. Flyway `V8` 给 `llm_calls` 新增可空列 `run_id`、`attempt_index` 及索引 `idx_llm_calls_run_id`；给 `tool_invocations` 新增可空列 `run_id`、`tool_call_id`、`execution_mode` 及索引 `idx_tool_invocations_run_id`、`idx_tool_invocations_run_tool_call`。
  2. `LlmCallAuditor` 与 `ToolInvocationAuditor` 保留原 7 参签名不变，各追加接受不可变 `record`（`LlmCallAuditEntry` / `ToolInvocationAuditEntry`）的 `default` 方法。`JpaLlmCallAuditor` 与 `JpaToolInvocationAuditor` 覆盖新方法，并在旧 7 参方法内部通过 `RunContext.currentRunId()` 兜底填充 `run_id`，确保所有经 `AgentService`（含同步 Web、CLI、定时）发起的调用均落 `run_id`。
  3. **父子运行归属预留**：`RunContext` 区分 `runId` 与 `parentRunId`；模型与工具审计一律写当前 `RunContext.current().runId()`，不写 `parentRunId`，确保 023 子运行落地后天然分账。
  4. **历史记录兼容**：查询审计时，若 `run_id == null`，DTO 显式返回 `runId: null` 与 `runAssociationAvailable: false`；有 `run_id` 时返回 `runAssociationAvailable: true`。按 `runId` 查询严格使用 `WHERE run_id = :runId`，零串账。
  5. 既有同步入口（`POST /api/v1/sessions/{id}/messages`、`POST /api/v1/agents/{name}/session/messages`、`POST /api/v1/agents/{name}/invoke`）通过 `AgentCallExecutor` 同样创建一条轻量 `RunRecord`（`entryPoint = "web_sync"`），使其审计也具备真实 `run_id`，同时完全不改变同步接口的 5 字段信封、32KB 校验与 60 秒 504 行为。
- **理由**：100% 向后兼容既有单测与历史数据行，又能支撑同 `traceId` 多 run 严格对账（TC-018-06）。
- **被否**：
  - 用 `traceId` + 时间窗口推断审计归属 → 同 `traceId` 两次并发或紧邻运行必然串账，违反 SC-004。
  - 删除旧 7 参 `record(...)` 签名 → 破坏前序 16/17 节大量审计单测契约。

## D-10 虚拟线程 `RuntimeContextSnapshot` 传播与单 `TaskDecorator` 演进

- **问题**：现在跨线程需要传播的不止 `TraceContext`，还包括 `PrincipalContext`、`RunContext`、`ProfileContext`、`ToolExecutionContext`；同时 `AGENTS.md §5.2` 严禁注册第二个 `TaskDecorator` bean，也严禁使用 `InheritableThreadLocal`。
- **选择**：
  1. 在 `sableos-core` 新增 `com.sableos.core.run.RuntimeContextSnapshot`：
     - `capture()` 在提交线程一次性抓取 5 个 `ThreadLocal` 当前值（全部为不可变引用/快照）；
     - `openInCurrentThread()` 安装全部 5 个值（其中 `TraceSnapshot` 按既有规范递进新 `spanId`），返回 `AutoCloseable` 作用域，在 `close()` 时将 5 个 `ThreadLocal` 精准**恢复**为安装前原值（不暴力 `clear()`，避免破坏平台线程池复用线程）。
     - 提供 `wrapRunnable(Runnable)` 与 `wrapCallable(Callable<T>)`。
  2. 扩展 `sableos-boot` 中全容器唯一的 `TraceTaskDecorator`：`decorate(Runnable)` 改调 `RuntimeContextSnapshot.capture().wrapRunnable(runnable)`（保持同一 bean 名与 `ObservabilityConfig` 唯一注册，现有 `ObservabilityConfigTest` 100% 通过）。
  3. 同步确保 `logback-spring.xml` 的 MDC 白名单保持原有 5 个键不变（`runId` 不擅自加入未白名单化的 MDC 键，或若未来加入需同步更新 `logback-spring.xml` 与 `AGENTS.md §5.3`；本版以结构化日志参数与审计列记录 `runId`，避免 prod/dev MDC 漂移）。
- **理由**：一处收口全部线程上下文，无 `InheritableThreadLocal`、无第二个 `TaskDecorator`，且直接支撑 021 并行工具分发与 023 子运行传播。
- **被否**：
  - 再注册一个 `RunContextTaskDecorator` bean → Boot 的 `SimpleAsyncTaskExecutorBuilder` 调 `getIfUnique()` 会静默返回 `null`，导致全链路丢 `traceId`。
  - 把 `PrincipalContext` / `RunContext` 改为 `InheritableThreadLocal` → 池化线程复用或虚拟线程异步回调下必然串号且违反 `AGENTS.md §5.2`。
