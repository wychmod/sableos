# Phase 0 Research: 受控子 Agent 委派（023-controlled-agent-delegation）

> 记录本特性全部关键架构决策（`D-01`–`D-08`），逐项收口会话身份、幂等去重、审计零串账、三方权限交集、并发/深度/防环、预算共享与 022 互动转发、取消与上下文传播，以及跨 Agent/并行写入条件门禁。

---

## D-01：子会话身份复用 `SessionManager.sessionId` 单点扩展，零影响既有会话身份

### Decision

- **唯一拼接点不变**：子会话 `session_id` 必须通过 `SessionManager.sessionId(channel, userId, targetProfileName, "wo-" + workOrderId)` 生成（可在 `SessionManager` 上提供一个 `static String childSessionId(String channel, String userId, String targetProfileName, String workOrderId)` 便捷方法，其内部**唯一调用** `sessionId(channel, userId, targetProfileName, "wo-" + workOrderId)`）。
- **沿用 017 显式新开机制**：每次合法新工单创建一条全新 `active` 空历史会话行，绝不复用或修改以下任何既有会话：
  - 用户的粘性三段式会话（`cli:<user>:<profile>` / `web:<user>:<profile>`）；
  - 定时任务会话（`scheduler:...`）；
  - 管理台固定会话（`web:admin:<profile>` 等）。
- **继承所有权与可见性（018 对齐）**：子会话通过 018 的 `SessionManager.openOwned(...)`（或带显式 `instance` 参数的内部创建路径）落库，继承父会话的 `ownerPrincipalId` 与 `visibility`（若父会话为 `protected`，子会话必为 `protected` 且归属同一 `Principal.id()`）。
- **子会话拒绝外部直接发消息写入**：子会话仅供对应工单的子运行写入（及授权主体只读查看历史与审计）；Web/CLI 常规发消息入口不得向 `wo-*` 子会话直接追加用户对话，除非通过 022 互动答复通道恢复该子运行。

### Rationale

- 严守全局不变量 H4④（`SessionManager.sessionId` 是全代码库唯一拼接点）与 017/FR-002 要求。
- 以 `"wo-" + workOrderId` 作为第四段 `instance`，既复用 017 的 4 段式结构（`channel:user:profile:instance`），又保证同一工单的 `child_session_id` 可预测、唯一且可从 ID 识别子会话来源。
- 继承父会话 `ownerPrincipalId` 与 `visibility` 防止子会话在 018 鉴权体系下变成裸露的 `unprotected` 行被未认证或越权用户读取。

### Alternatives considered

- **在 `DelegationService` 里自行拼接 `parentSessionId + ":child:" + uuid`**：直接违反 H4④ 单点拼接约束，且会让 `session_id` 段数随深度膨胀、破坏 `SessionManager` 统一解析。
- **复用父会话并靠消息标签区分父子轮次**：违反 FR-001/FR-002，会导致父会话上下文被子任务中间工具噪音污染，也破坏单会话线性历史与 019 摘要边界。

---

## D-02：基于 `(parent_run_id, idempotency_key)` 唯一约束的幂等工单创建

### Decision

- **数据库唯一约束作最终裁决**：`work_orders` 表建立复合唯一约束 `UNIQUE (parent_run_id, idempotency_key)`。
- **幂等键来源**：`delegate_task` 入参接受显式 `idempotency_key`（推荐，便于模型或调用方重放，测试 `TC-023-01` 直接传入）；若调用方未显式提供，则回落到当前工具调用标识 `toolCallId`（来自 018 `RunContext` / `ToolCallRequest.id()`）。
- **参数指纹一致性检查**：创建工单时计算规范化请求指纹 `request_fingerprint = sha256(targetProfileName | mode | taskPrompt | sorted(requestedTools) | canonicalJson(taskData) | asyncBudgetMs)`。
  - 若 `(parent_run_id, idempotency_key)` 已存在且 `request_fingerprint` 一致：视为合法重放，**直接返回既有 `WorkOrder`**（`deduplicated = true`），绝不新建子会话、绝不新建子运行、绝不产生额外模型或工具调用；若该既有工单仍处于同步运行中则等待或返回当前状态，若已终态则直接返回原结果摘要与真实终态。
  - 若 `(parent_run_id, idempotency_key)` 已存在但 `request_fingerprint` 不一致：拒绝请求并抛出 `DelegationConflictException(IDEMPOTENCY_KEY_CONFLICT)`（不创建任何新实体）。
- **SQLite / PostgreSQL 并发插入范式**：沿用 `JpaSessionManager.getOrCreate` 已验证的模式——**不在外层包裹 `@Transactional`**，先 `saveAndFlush` 插入新 `WorkOrderEntity`，捕获 `DataIntegrityViolationException` / `JpaSystemException` 并严格校验为唯一键冲突（非 `NOT NULL` 等其他错误）后再回查既有行，避免外层事务被标为 `rollback-only`。
- **ID 生成无 `UUID.randomUUID()`**：`workOrderId`（前缀 `wo_`）与 `childRunId`（前缀 `run_`）统一使用 `ThreadLocalRandom` + 时间戳十六进制拼接（与 `TraceIds` 同范式），避免虚拟线程下共享 `SecureRandom` 锁竞争。

### Rationale

- 仅靠内存 `Map` 去重在并发请求或进程重启后会失效，只有数据库 `UNIQUE (parent_run_id, idempotency_key)` 能在并发重放与重启后同时维持严格一次创建语义（FR-001、SC-002）。
- 校验 `request_fingerprint` 可防止客户端/模型误用旧幂等键发起完全不同的任务却静默拿到旧结果。

### Alternatives considered

- **用 JVM 内存 `ConcurrentHashMap` 做幂等缓存**：进程重启即失忆，无法覆盖跨重启重放与持久化核对。
- **按 `(parent_session_id, idempotency_key)` 全局唯一**：会限制同一长粘性会话在后续不同轮次（不同 `parent_run_id`）里使用语义清晰的短键（如 `"fetch-docs"`）；按 `parent_run_id` 作用域既满足同父运行去重又不污染跨轮次复用。

---

## D-03：主会话仅保留工单摘要，子运行审计按真实 `runId` 独立记账与下钻对账

### Decision

- **主会话零历史回灌**：`delegate_task` 返回给父 `ReActLoop`（从而落入父会话 `messages_json` 的 `TOOL` 消息）的内容被严格限定为结构化摘要 JSON/文本，仅含：
  - `workOrderId`、`childRunId`、`childSessionId`、`targetProfile`、`status`、`terminalReason`、`summary`（经 `SensitiveDataSanitizer` 脱敏与长度上限截断，默认 ≤ 1024 字符）、`activeDurationMs`、`usage`（`promptTokens` / `completionTokens` / `totalTokens`）。
  - **严禁**将子会话的 `SessionMessage` 列表或原始长工具输出复制进父会话 `messages_json`。
- **审计逐项归属真实子 `runId`（018 对齐）**：
  - 子运行进入执行前，通过 `RunCoordinator` 创建独立的 `RunRecord`，写入 `run_id = childRunId`、`parent_run_id = parentRunId`、`session_id = childSessionId`、`trace_id = parentTraceId`（保留同一链路追踪 `traceId`，新开 `spanId`）。
  - 子运行内部所有 `ProviderService` 调用落 `llm_calls` 时，`run_id = childRunId`、`session_id = childSessionId`；所有 `ToolExecutor` 调用（含成功、失败与权限拒绝 `DENIED`）落 `tool_invocations` 时，`run_id = childRunId`、`session_id = childSessionId`。
  - 父运行自身调用 `delegate_task` 的工具审计落 `run_id = parentRunId`、`session_id = parentSessionId`、`tool_name = "delegate_task"`。
  - 由此，父运行 `audit` 只包含父自身模型与 `delegate_task` 调用，子运行 `audit` 只包含子运行自身的模型与工具调用，通过 `GET /api/v1/runs/{parentRunId}/work-orders` → `GET /api/v1/work-orders/{workOrderId}/audit` 可逐个子运行下钻对账，**绝不串账**。
- **异步工单结果向主会话的后续串行呈现（预留）**：当未来开启异步模式且父运行已先终结时，子运行状态与最终结果以 `runs` + `work_orders` 持久化记录为准；向主会话追加工单终态摘要通知时，必须获取父会话的串行锁（`AgentService` 会话条纹锁）并 `refreshFromStore` 后再追加单条摘要记录并保存，防止覆盖主会话并发更新。

### Rationale

- 满足 FR-002 / FR-003 / SC-001：主会话保持简洁干净的推理轨迹，不因多张子工单的检索明细撑爆主上下文窗口（与 019 协同）；同时审计对账做到父子完全独立又双向可追。

### Alternatives considered

- **把子运行审计统一记在 `parentRunId` 下**：违反 FR-003 与 `TC-023-01`「按各 `runId` 查询父子历史、耗时、用量与审计，无串账」，会导致无法区分两张并发子工单各自耗费的 token 与工具调用。

---

## D-04：三方工具权限交集、直调/委派权分离与逐次沙箱校验

### Decision

- **父方直接执行权与可委派权严格分离（FR-005）**：
  - 复用 021 定义的 `ToolGrant(directTools, delegatableTools, discoverableCatalog, revokedTools)`。
  - 父 Profile 的 `tools` 声明的是父 Agent 的**直接执行工具池**（进入 `directTools`）；父 Profile 的 `delegation.delegatable_tools` 声明的是父 Agent **获准委派给子运行的工具池**（进入 `delegatableTools`）。
  - 若父 Profile 未配置 `delegation.enabled: true` 或 `delegatable_tools` 为空，则父运行**没有派工授权**，调用 `delegate_task` 直接拒绝。
  - 按 021 不变量，`delegatableTools` 永不并入父 `directTools`；同理，父的 `directTools` 永不自动并入 `delegatableTools`（父能写文件不代表父有权把写文件委派给子运行）。
- **三方交集计算公式**：
  ```text
  effectiveChildTools =
      parentRunGrant.delegatableTools          // 1. 已授予父方的委派授权
    ∩ targetProfile.tools                      // 2. 目标 Profile 所声明能力
    ∩ requestedWorkOrderTools                  // 3. 本次工单显式请求授权（为空时需按策略显式拒绝或仅取允许子集，建议要求非空或默认取前两者交集中的只读子集）
    ∩ availableRegistryTools                   // 4. 当前 ToolCatalog 已注册且可用
    \ { "delegate_task" }                      // 5. v1 强制剥离再委派能力（见 D-05）
  ```
  - **v1 只读硬过滤**：在并行写入门禁（D-08）未开启前，再对 `effectiveChildTools` 做一次强制属性过滤：仅保留 `tool.executionAttributes().readOnly() && sideEffectClass() == SideEffectClass.READ_ONLY` 的工具（`query_work_order` 与 `ask_user` 例外：`ask_user` 在有人值守且父方显式允许委派交互时允许，否则排除；任何 `WRITE` / `EXTERNAL_NOTIFY` / `UNKNOWN` 工具均被剔除）。
  - 若本次工单请求的 `requestedTools` 包含未被交集覆盖的工具：
    - 策略选择：派发阶段在 `WorkOrder.grantedTools` 仅固化**交集结果**（或当请求包含明确越权写工具时直接拒绝该工具进入子 `ToolGrant`）；
    - 更关键的是**运行期防线**：即便子运行内的模型尝试幻觉调用目标 Profile 上存在但未进交集的写工具（例如 `TC-023-02` 中目标 Profile 同时拥有读 A 和写 B，而父仅可委派读 A），子运行的 `ToolGrant.directTools` 仅含 `{读 A}`；子运行每调一次工具都实时经过 021 `ToolAuthorizationService.authorizeExecution(targetProfile, childGrant, toolName)`，命中步骤 3 `RUN_GRANT_DENIED`（或步骤 4 `TOOL_REVOKED`）立即拦截，**实际执行次数恒为 0**，并在 `tool_invocations` 落一条 `run_id = childRunId, execution_mode = 'DENIED', success = false` 审计记录。
  - **逐次沙箱校验不放宽**：所有通过授权交集的涉外工具进入执行体时，照旧执行首行 `sandbox.enforce(...)`，不因「已获委派授权」跳过白名单。

### Rationale

- 精确满足 FR-005 / FR-006 / SC-002 与 `TC-023-02`：既做到「目标 Agent 的额外工具同样受约束」（不能借跨 Agent 委派提权），又做到「父有写权但只获准委派读权时，子运行请求写工具必拒且留痕」。

### Alternatives considered

- **直接沿用目标 Profile 的完整 `tools` 列表给子运行**：存在严重的混淆代理人（Confused Deputy）提权漏洞——低权限父运行可借高权限目标 Agent 绕过自身工具限制。
- **只在派发前做一次静态校验，子运行内不再检查**：无法拦截子模型在推理中自行拼出未授权工具名或中途工具被禁用/撤权的场景。

---

## D-05：配额、并发槽位、1 层深度限制、防环规则与父/子锁分层防死锁

### Decision

- **明确配额限制（FR-004）**：
  - 单父运行最大工单数：`sableos.delegation.max-work-orders-per-run`（默认 `8`，可在 Profile `delegation.max_work_orders` 进一步收窄，取 `min`）；幂等重放不重复计入配额。
  - 并发槽位限制：`sableos.delegation.max-concurrent-per-parent`（默认 `2`，`TC-023-03` 可配为 `1`）与全局并发上限 `sableos.delegation.max-concurrent-global`（默认 `16`）。
  - **并发控制实现**：采用 `Semaphore`（配合非阻塞 `tryAcquire` 或带剩余预算上限的 `tryAcquire(remainingMs, MILLISECONDS)`，并在 `finally` 归还）与 `ReentrantLock` 维护父运行槽位映射（引用计数归零时移除避免内存泄漏），**严禁**在 `synchronized` 块中持有锁做等待或 I/O。
  - 超出并发槽位或单父运行总数配额时：按策略拒绝（`QUOTA_EXCEEDED` / `CONCURRENCY_LIMIT_EXCEEDED`），返回明确失败原因给父运行，不创建子运行、不产生额外执行（SC-002）。
- **1 层深度硬门禁 + 未来多层防环规则（Edge Case 2）**：
  - `RunContext` 携带不可变祖先链 `List<String> ancestorRunIds`（顶层运行为空表，1 层子运行为 `[parentRunId]`），深度 `depth = ancestorRunIds.size()`。
  - v1 硬约束：`maxDepth = 1`；若当前运行 `depth >= maxDepth`（即已是子运行），不仅在 `ToolGrant` 中剥离 `delegate_task` 与清空 `delegatableTools`，`DelegationPolicy` 入口也再次硬校验 `currentDepth < maxDepth`，双重防线拦截嵌套派发。
  - 未来多层防环规则（直接写入 `DelegationPolicy` 骨架并单测钉住）：若某日配置 `maxDepth > 1`，校验待派发目标不得出现在 `ancestorRunIds`（防运行级回环），且在祖先调用栈 `(profileName, normalizedTaskFingerprint)` 中不得出现自指/互指环路（防 A→B→A 无限递归）。
- **父/子会话锁深度分层，消除 64 条纹碰撞死锁**：
  - 代码现状核查发现：`AgentService` 使用 `LOCK_STRIPES = 64` 的 `ReentrantLock[] sessionLocks` 串行化会话写入。若同步委派在子虚拟线程调用 `AgentService.process(childSession, ...)` 而父线程正持着 `parentSession` 的某条纹等待子线程结束，一旦 `Math.floorMod(childSessionId.hashCode(), 64) == Math.floorMod(parentSessionId.hashCode(), 64)`，将发生 1/64 概率的**线程死锁**。
  - **解法**：在 `AgentService`（或 `RunCoordinator`）中按运行深度隔离锁池——顶层运行（`depth == 0`）使用既有 `sessionLocks[64]`，委派子运行（`depth >= 1`）使用独立的 `childSessionLocks[64]`（且新创建的独占 `wo-*` 子会话不存在并发写竞争）。两套锁池互不相交，数学上彻底消除同步委派条纹死锁，同时保持对既有 `AgentService` 顶层并发串行化零破坏。

### Rationale

- 在设计阶段通过阅读真实 `AgentService.java` 提前识别并根除了隐蔽的 1/64 条纹死锁隐患；同时把配额、深度、防环全部收口到纯内存无 IO 依赖的 `DelegationPolicy` 与 `DelegationQuotaManager`，易于确定性单测。

### Alternatives considered

- **在父线程直接同步内联执行子运行而不切子虚拟线程**：虽可借 `ReentrantLock` 重入避免同线程死锁，但无法在父运行被取消/超时时独立中断子运行阻塞步骤，也不利于后续统一扩展到并发双工单与异步工单。

---

## D-06：同步预算共享（仅计一次）与父会话路由 022 互动转发

### Decision

- **同步预算共享，绝不双计（FR-004 / `TC-023-03` / `TC-023-04`）**：
  - 引入与 018/022 共用的活跃执行预算追踪器 `RunBudget`（基于注入 `Clock`）：记录 `totalActiveBudgetMs`（默认 60,000 ms）、`consumedActiveMs` 与当前活跃段起点 `activeSegmentStartedAt`（等待期间置为 `null`，暂停计时）。
  - 发起**同步委派**时，子运行**不分配独立新预算**，而是直接绑定父运行的同一个 `RunBudget` 共享句柄（`childDeadline = now + parentBudget.remainingActiveMs()`）：
    - 在同步子运行执行期间，父运行线程处于 `WAITING_CHILD`（不单独累加父侧活跃计时），活跃时间只在共享 `RunBudget` 上记录**一次**。
    - 举例（对应 `TC-023-04`）：父活跃 5s → 同步子运行活跃 10s → 子运行提问停等 90s（墙钟推进，共享预算**暂停**不扣）→ 恢复后子运行再活跃 15s 结束 → 父收尾活跃 2s，则累计活跃预算精确为 `5 + 10 + 15 + 2 = 32s`（而非 `32 + 25 = 57s`），且恢复后原剩余预算不重置。
    - 若同步子运行内工具/模型耗时越过父运行剩余预算，子运行立即触发 `TIMED_OUT`，并向父运行反馈超时（不继续启动新步骤）。
  - **异步工单预算（条件启用）**：拥有自己独立的 `RunBudget(asyncBudgetMs)`，与父运行生命周期及预算完全解耦。
- **父会话路由 022 互动转发（FR-007 / `TC-023-04`）**：
  - **有人值守判定**：仅当父运行本身是具备可验证交互人的交互式运行（如显式启用 022 Web 交互的运行，或交互式 CLI 运行），且父授权允许子运行使用交互能力时，同步子运行才允许触发 022 `WAITING_INPUT`。
  - **无人值守快速失败**：若父运行来自定时任务（`entryPoint = "scheduler"`）、原同步非交互 HTTP 入口（`web_sync`）或无交互人上下文，子运行触发提问/审批时立即走 022 快速失败分支（返回不支持/失败结果），**绝不创建 `run_interactions` 行、绝不进入 `WAITING_INPUT`**（SC-003）。
  - **父会话呈现、子 `runId` 绑定**：
    1. 同步子运行调用 `ask_user` 或命中需审批动作时，通过 `ChildInteractionRouter` 向 022 `InteractionService` 创建 `RunInteraction`：实际绑定 `run_id = childRunId`、`session_id = childSessionId`，同时在扩展元信息/路由映射中登记 `parentRunId`、`parentSessionId`、`workOrderId`。
    2. `WorkOrder` 状态更新为 `WAITING_INPUT`；同时父运行按 022 约定进入关联的 `WAITING_INPUT` 状态（暂停共享 `RunBudget` 活跃计时，释放同步 HTTP 阻塞与父会话写锁，并在父运行事件流发布 `RUN_WAITING`，携带 `workOrderId`、`childRunId`、`requestId`）。
    3. 父会话待处理互动查询视图聚合展示该问题/审批，并明确标注来源工单与子运行标识。
    4. 授权主体提交答复或审批时，022 服务端按 018 身份 + 022 答复/审批权限核验，并通过 022 单决定条件 CAS 把合法决定**精准落到 `childRunId` 对应的 `requestId` 上一次**（相同决定幂等重放，不同决定返回 `409`）。
    5. 决定成立后先恢复子运行继续执行（使用未重置的原剩余共享活跃预算），同步推动 `WorkOrder` 回到 `RUNNING`，父运行随之恢复并在子运行终结后继续完成父推理。

### Rationale

- 精确回应 FR-004、FR-007、`TC-023-03` 与 `TC-023-04` 中最容易出错的两个细节：一是父子时间双计或预算偷偷重置，二是答复误归到父 `runId` 导致子运行永远挂死或审计错归。

### Alternatives considered

- **让子运行单独再配一套 60 秒默认预算**：直接违反 FR-004「同步委派与父运行共享剩余执行预算，同一时间段仅计一次」，会让父运行通过连续委派把 60 秒上限无限放大。
- **把子提问重新包装成父运行的 `RunInteraction(runId = parentRunId)`**：违反 FR-007「决定绑定实际请求的子运行」与审计可追溯性，重启恢复时也无法准确定位到被挂起的子执行帧。

---

## D-07：取消级联传播与 `RuntimeContextSnapshot` 显式跨线程传播

### Decision

- **父→子取消级联（Edge Case 3 / `TC-023-03`）**：
  - 每次创建受父运行控制的同步子运行（以及配置为随父联动的子运行）时，将其 `childCancellationToken` 通过 `parentCancellationToken.onCancel(() -> childCancellationToken.cancel(parentCause))` 注册一次性回调；子运行终结后在 `finally` 中 `close()` 该注册句柄，防止长生命周期父运行内存泄漏。
  - 父运行取消时：
    1. `DelegationService.dispatch(...)` 入口首行调用 `parentRunContext.cancellationToken().throwIfCancelled()`，立即停止派发新工单；
    2. 所有活跃受控子运行的 `CancellationToken` 被立即触发，中断在途 Provider 流式请求与后续 ReAct 迭代，子 `RunRecord` 与 `WorkOrder` 通过单终态 CAS 迁移为 `CANCELLED`；
    3. 已在取消生效前完成并落库的外部动作保留在子 `runId` 审计记录中，取消后的新步骤恒为零（SC-002）。
  - 独立取消单张工单（`POST /api/v1/work-orders/{workOrderId}/cancel`）：仅取消该子运行与该工单，幂等返回唯一终态，不强制杀死父运行（父运行收到该工单 `CANCELLED` 结果后可在剩余预算内决定如何收尾）。
- **跨线程上下文显式传播（H4 红线）**：
  - 派发子虚拟线程前，在父线程调用 `RuntimeContextSnapshot.capture()` 捕获 `TraceSnapshot`、`Principal` 等上下文。
  - 在子虚拟线程入口使用 `try-with-resources` 安装子运行专属帧：
    - `TraceContext`：沿用父 `traceId`，新生成 16 位 `spanId`（`TraceIds.newSpanId()`），业务 MDC 投影为 `sessionId = childSessionId`、`profileName = targetProfile.name()`、`channel = childSession.channel()`；
    - `PrincipalContext`：透传父运行已验证 `Principal`；
    - `ProfileContext` & `ToolExecutionContext`：绑定为 `targetProfile` / `targetProfile.name()`（确保 `recall_memory` / `save_memory` 归属目标 Agent）；
    - `RunContext`：绑定为子运行专属 `RunContext(childRunId, parentRunId, childSessionId, ...)`；
    - `finally` 块无条件逐一恢复原线程状态。
  - 绝不依赖 Logback MDC 继承、绝不使用 `InheritableThreadLocal`、绝不新增第二个 `TaskDecorator`。

### Rationale

- 既满足 JDK 21 虚拟线程下 MDC 与业务上下文零串台、零丢失（`AGENTS.md` §5.2），又保证取消信号毫秒级下达子运行，杜绝「父已取消、子仍在后台烧 token/调工具」的失控风险。

### Alternatives considered

- **用 `ExecutorService.shutdownNow()` 粗暴中断池线程**：会波及同一执行器上的其他无关子运行，且无法优雅触发 018 单终态 CAS 与上游 HTTP 流 dispose。

---

## D-08：跨业务 Agent 与并行写入的条件启用门禁（衔接 025）

### Decision

- **跨业务 Agent 委派门禁（FR-006 / `TC-023-02`）**：
  - 默认配置：`sableos.delegation.cross-agent-enabled: false`（v1 仅允许 `targetProfileName.equals(parentProfileName)`）。
  - 启用条件：`sableos.delegation.cross-agent-enabled=true` **且** 父 Profile 的 `delegation.allowed_targets` 显式列出该 `targetProfileName`。
  - 最小数据传递：每个 `allowed_targets` 规则可声明 `allowed_data_fields` 白名单与 `allowed_tools` 列表；`DelegationService` 在构建子运行任务输入时，**仅透传**命中 `allowed_data_fields` 的键值并剔除其余字段（且绝不附带父会话原始对话历史），对未授权字段拒绝或过滤留痕；对未在 `allowed_targets` 登记的目标 Agent 直接拒绝（`TARGET_AGENT_NOT_ALLOWED`），执行次数为零。
  - 记忆隔离：子运行内 `ToolExecutionContext.setAgentName(targetProfile.name())`，确保目标 Agent 只读写自身的 `.sableos/agents/<target>/MEMORY.md` 与自身 `childSessionId`，绝不混入父 Agent 的记忆或会话。
- **并行写入门禁（FR-004 / `TC-023-03` / 衔接 025）**：
  - 默认配置：`sableos.delegation.parallel-write-enabled: false`。
  - 硬前置条件：仅当 `025-safe-file-changes` 交付的 `TaskWorkspaceManager` / `TaskWorkspaceStore` 已在容器中装配，且 `sableos.delegation.parallel-write-enabled=true` 时，才允许委派工单请求 `SideEffectClass.WRITE` 工具。
  - 隔离保证：获准写入的工单在派发时通过 025 分配唯一 `TaskWorkspace`（记录 `work_orders.workspace_id`），并将该子运行的 `WhitelistSandbox` 文件路径白名单收窄为**仅允许访问该工单专属任务目录**；两个并发写入工单各自目录与白名单完全独立，跨目录访问在 `sandbox.enforce(...)` 被拦截。
  - 未满足条件时的退化行为：任何请求写工具的委派均在授权交集阶段被拦截，拒绝写入并落审计，保证 v1 零写副作用风险。

### Rationale

- 严格对齐 `spec.md` Assumptions 与验收用例 `TC-023-02` / `TC-023-03` 的「条件适用」约定：首版验收最小闭环清晰无膨胀，同时为 025 落地后的跨 Agent 与并行研发写入保留无破坏演进路径。

### Alternatives considered

- **在 023 内自行顺手实现一套简版任务目录和文件锁**：会与 `025-safe-file-changes`（`V14__file_change_records_and_workspaces.sql`）重复造轮子并产生两套不一致的文件安全边界；通过接口解耦并挂条件门禁是更干净的模块化方案。
