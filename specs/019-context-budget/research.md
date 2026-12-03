# Research: 长对话与大结果管理（`019-context-budget`）

> 每条决策给出「问题 → 选择（Decision）→ 理由（Rationale）→ 被否方案（Alternatives considered）」，逐项消解实现期未知点与边界条件。

## D-01 上下文预算分配公式与硬分区（FR-001）

- **问题**：现行 `PromptBuilder.build(Session, Profile)` 仅靠 `profile.settings().maxHistoryTurns()`（默认 20 条）做条数切片，不感知模型上下文窗口、系统指令长度、工具定义体积与超长工具返回。需要确定一套确定性、可审计、可测试的预算分配公式。
- **选择（Decision）**：
  - 定义单次请求的模型总容量 `W = contextWindowTokens`，解析优先级为：
    1. 显式模型级配置 `sableos.context.models.<model>.context-window`；
    2. 若运行时装配了 020 `ModelCapabilityRegistry` 且该模型有非空声明，取 `ModelCapability.contextWindowTokens()`；
    3. 保守默认 `sableos.context.default-window-tokens`（默认 `8192`）。
  - 定义输出预留 `R = reservedOutputTokens`：取 `min(configuredReserveOutputTokens, floor(W * maxOutputReserveRatio))`（若配置项明确覆盖单模型 `reserve-output-tokens`，则按 `min(explicitReserve, W - 1)` 处理；默认 `reserveOutputTokens = 1024`、`maxOutputReserveRatio = 0.25`）。
  - 可用输入上限 `I_max = W - R`（`I_max <= 0` 时直接判预算不足）。
  - 输入区严格分为**必需段（Mandatory，永不截断）**与**可编排段（Flexible，受 `F = I_max - M` 约束）**：
    - 必需段合计 `M = T_system + T_memory + T_tools + T_currentTask + T_framing`：
      - `T_system`：`ContextLoader.systemPrompt(profile)` + 当前时间行；
      - `T_memory`：`MemoryProvider.memorySection(profile)`（**核心长期记忆，恒不可截断**）；
      - `T_tools`：本次 `availableTools` 的工具名、描述与 JSON schema 估算；
      - `T_currentTask`：当前轮任务边界提示语 + 最后一条 `USER` 消息（`lastUserIndex`）；
      - `T_framing`：段落分隔符、角色前缀与协议包装固定余量。
    - **边界判据**：
      - 当 `M + R <= W`（含**恰好等于上限** `M + R == W`，即 `F == 0`）：允许发送请求；
      - 当 `M + R > W`（即 `M > I_max`）：**预检失败**，立即抛 `BudgetExceededException`，零次模型调用。
    - 可编排段在剩余预算 `F = I_max - M` 内的优先级顺序：
      1. **当前轮工具调用配对组**（位于 `currentUserIndex` 之后的本轮 `ASSISTANT(toolCalls) + TOOL` 组）：单条工具结果若超过 `perToolResultMaxTokens = min(configuredPerToolResultMaxTokens, floor(F * perToolResultMaxShare))`（且不低于最小引用占位符成本），立即收缩为「受控片段 + `ToolResultRef` 引用」；
      2. **有效 `SessionSummary`**（Phase 2）：若存在覆盖 `[0, coveredUntilIndex)` 的有效摘要且装得下 `F` 剩余空间，置于较早历史位置；
      3. **近期历史完整单元**（`[summaryEnd .. currentUserIndex - 1]`）：受 `maxHistoryTurns` 与剩余预算双重约束，按 `HistoryUnit` 从新到旧装入，装不下则整组跳过，最终按原时间正序渲染。
- **理由（Rationale）**：固定公式把「绝不丢弃的内容」与「可降级/可裁剪的内容」用数学边界隔开，保证 `estimatedInput + reservedOutput <= W` 成为每次请求前可机械验证的不变量；同时 `M + R == W` 放行、`M + R > W` 拒绝直接对齐 `TC-019-02` 的等值与超限双边界。
- **被否方案（Alternatives considered）**：
  - 按比例同时截断系统指令和核心记忆 → 违反 FR-001「不可截断的核心记忆」与宪章「Memory 不与 Session 合并降级」红线；
  - 发给上游等返回 `context_length_exceeded` 再事后补救 → 违反 FR-004「停止发送注定超限的请求」（`TC-019-02` 要求超限样本 Mock 调用数为 0）。

## D-02 校准型 `TokenEstimator` 与未知模型保守估算（FR-001、Edge Cases）

- **问题**：SableOS 接入多 Provider（OpenAI 兼容、DashScope、DeepSeek、Mock 及自建模型），不同模型分词器各异，且部分响应可能不返回 `Usage.promptTokens()`（`Usage` 或字段为 `null`）。
- **选择（Decision）**：
  - 在 `com.sableos.core.prompt` 定义接口 `TokenEstimator` 与默认实现 `CalibratingTokenEstimator`：
    - **基础启发式（宁高勿低）**：扫描字符串字符类别——ASCII 字母/数字按 `ceil(asciiChars / 3.5)`、CJK 汉字及非 ASCII 字符按 `ceil(nonAsciiChars / 1.5)`、空白/标点按 `ceil(symbolChars / 3.0)`，再加上单条消息固定结构开销（`messageOverheadTokens = 6`）。
    - **安全倍率**：已知配置模型应用 `safetyMarginRatio`（默认 `1.10`）；未知模型（既不在 `sableos.context.models` 也不在 `ModelCapabilityRegistry` 中）额外叠加 `unknownModelSafetyMultiplier`（默认 `1.20`），并使用 `defaultWindowTokens`。
    - **在线真实用量校准**：每次 `ProviderService.chat(...)` 返回后，若 `response.usage() != null && response.usage().promptTokens() != null && response.usage().promptTokens() > 0`，`ReActLoop` 调用 `tokenEstimator.recordActualUsage(providerName, modelName, rawHeuristicPromptTokens, actualPromptTokens)`。
    - 校准器按 `(providerName, modelName)` 键在 `ConcurrentHashMap<ModelKey, CalibrationState>` 中以 EMA（`alpha = 0.30`）更新校准系数 `factor = clamp(observedRatio, 0.85, 3.00)`，使用 `ConcurrentHashMap.compute` 原子更新，**不使用阻塞 `synchronized`**（满足 JDK 21 虚拟线程约束）。
    - 当 `usage` 缺失时跳过校准更新，保持既有保守系数不变，确保在无真实 token 汇报的情况下估算输入加预留输出始终落于配置窗口内。
- **理由（Rationale）**：零额外第三方依赖、纯内存毫秒级、覆盖中英文混合与 JSON 工具 schema，并能用真实供应商返回的 `promptTokens` 自动收敛估算误差；`clamp` 上下界防止单次异常返回污染后续预算。
- **被否方案（Alternatives considered）**：
  - 引入 `jtokkit`（仅覆盖 OpenAI tiktoken）→ 无法准确计费 DashScope / DeepSeek / Qwen 中文分词，且引入额外依赖包；
  - 简单 `chars / 4` → 中文正文下严重低估（1 个汉字常占 1–2 token），极易导致超窗。

## D-03 工具调用配对的原子分组与裁剪顺序（FR-002）

- **问题**：当前 `PromptBuilder.tail(messages, limit)` 按单条 `SessionMessage` 切片，会把 `ASSISTANT(toolCalls=[A, B])` 与其后对应的 `TOOL(A)`、`TOOL(B)` 拆散，导致模型收到无头工具结果或无结果工具调用。
- **选择（Decision）**：
  - 引入包级不可变结构 `HistoryUnit`：
    - `SINGLE`：单条 `USER` 消息，或 `toolCalls().isEmpty()` 的 `ASSISTANT` 消息，或无法配对的孤立历史条目（兼容旧脏数据，不崩溃）。
    - `TOOL_PAIR_GROUP`：一条 `ASSISTANT`（`!toolCalls().isEmpty()`）及其紧随其后的连续 `TOOL` 消息（最多匹配该 `ASSISTANT` 声明的 `toolCalls().size()` 条；若 020 已写入 `toolCallId` 则优先按 `toolCallId` 匹配，兼容旧历史位置匹配）。
  - 将 `session.messages()` 切分为 `List<HistoryUnit>` 后，定位包含最后一条 `USER` 消息的 `currentTaskUnitIndex`：
    - `currentTaskUnitIndex` 对应的 `USER` 消息进入**必需段**；
    - `(currentTaskUnitIndex, units.size())` 内的本轮 `TOOL_PAIR_GROUP` 优先保留，其中任何单条超额 `TOOL` 消息先经 D-04 收缩为「受控片段 + `ToolResultRef`」；
    - `[summaryCoveredUnitIndex, currentTaskUnitIndex)` 内的较早历史按 `HistoryUnit` 粒度从新到旧逐组试装：整组 token 装得下才纳入，装不下则**整组跳过**，严禁只留 `ASSISTANT` 或只留部分 `TOOL`。
- **理由（Rationale）**：无论当前平铺文本协议（002）还是 020 原生多消息协议，工具调用与工具结果都必须成对成组，整组进退从根源上消除孤儿工具消息。
- **被否方案（Alternatives considered）**：
  - 裁剪后二次扫描修补孤儿消息 → 边界条件复杂，且可能反复改变预算占用，需要多轮迭代。

## D-04 `ToolResultRef` 存储、原文不篡改、权限隔离与 034 缓存衔接（FR-003）

- **问题**：长网页（如 `web_fetch` 返回 20,000 字符）超过单结果预算时，发给模型的内容必须收缩，但原工具返回记录、会话历史 `sessions.messages_json` 与工具审计 `tool_invocations.result_json` 必须保持完整可核查；跨会话不能互相读取引用；当 034 清理派生缓存后，原记录仍需按既有权限和保留策略可查，若源头也失效则呈现可识别的不可用状态。
- **选择（Decision）**：
  - **原文不篡改不变量**：
    - `ToolExecutor.execute(...)` 仍将工具实际返回值（已遵循工具自身边界，如 `WebFetchTools` 2MB 响应体上限与 `maxChars` 20,000/100,000 上限，以及既有 `sandbox.tool_result_max_chars` 截断口径）**原样写入** `tool_invocations.result_json`；
    - `ReActLoop` 仍将完整 `ToolResult` 原样追加进 `Session.appendToolResult(...)`，并由 `SessionStore.save(...)` 持久化到 `sessions.messages_json`；
    - 预算层只在组装 `ProviderRequest` 时生成视图级替换，绝不修改 `Session` 中的 `SessionMessage.content()`。
  - **确定性引用登记（`tool_result_refs` 表）**：
    - 当 `PromptBuilder` 发现索引为 `messageIndex` 的 `TOOL` 消息超出单结果预算时，按 `(sessionId, messageIndex)` 幂等查找或创建一条 `ToolResultRef`（`refId = "tref_" + 16位 hex`，保证同一条工具结果在多轮 ReAct 中复用同一个 `refId`，不重复膨胀表行）。
    - 记录同时保存：`session_id`、`run_id`（来自 018 `RunContext`，同步无 run 时可空）、`tool_invocation_id`（可空，若可得则填入）、`tool_call_id`（可空，对齐 018 V8）、`message_index`（定位 `sessions.messages[messageIndex]`）、`tool_name`、`original_chars`、`original_tokens_est`、`snippet_text`、`content_sha256`、`artifact_id`（外置派生缓存时关联 034 `temporary_artifacts.artifact_id`）、`status`、`expires_at`。
    - **为何不直接修改 `ToolInvocationAuditor.record(...)` 返回值**：既有 `ToolInvocationAuditor` 接口返回 `void` 且已有多处实现与测试；通过 `(session_id, message_index)` 精确锚定 `sessions.messages_json`，并辅以 `(session_id, run_id, tool_call_id)` 关联 `tool_invocations`，既零破坏既有接口又能 100% 追溯上下文裁剪前的原始返回记录。
  - **两类回查通道与强权限隔离**：
    1. **Web 受权查询**：`GET /api/v1/sessions/{sessionId}/tool-refs/{refId}` 必须先经 018 `AccessAuthorizer` 校验当前认证 `Principal` 对 `sessionId` 的读权限，再按 `(sessionId, refId)` 联合查询；未认证返回 `401`，无权或跨会话访问返回 `403`（不泄露其他会话是否存在该 `refId`）。
    2. **模型内置工具回查**：`ToolResultRefTools.readToolResult(refId, offsetChars, maxChars)` 从 `TraceContext.sessionId()` 读取当前运行会话 ID，强制以 `(currentSessionId, refId)` 查询；传入其他会话的 `refId` 直接返回权限/未找到拒绝提示，绝不越界读取。
  - **与 034 派生缓存失效的衔接**：
    - 当超大工具结果的派生缓存副本通过 034 `TemporaryArtifactRegistry`（`ArtifactCategory.TOOL_RESULT_CACHE`）登记并随后被清理/过期时，`JpaToolResultRefStore.readContent(...)` 先检查派生缓存；若缓存已失效，自动回退读取该会话原始 `sessions.messages_json[message_index]` 或 `tool_invocations` 审计记录，返回状态 `FALLBACK_RAW_RECORD`（仍受原权限与保留策略约束）；若原始记录也不可访问或已按保留策略清理，返回结构化状态 `EXPIRED` / `UNAVAILABLE` 及可读提示，绝不静默返回空内容。
- **理由（Rationale）**：彻底解耦「模型看到的压缩视图」与「系统持久化与审计的权威原文」，同时满足 `TC-019-01`（逐条对照原文）、`TC-019-03`（跨会话隔离 + 原文与审计未被替换）与 034 临时产物清理兼容性。
- **被否方案（Alternatives considered）**：
  - 在 `ReActLoop` 中直接把截断后的片段写进 `Session.appendToolResult` → 直接破坏原始历史，违反 FR-003 与 `TC-019-03`；
  - 仅用进程内 `Map` 存放 `ToolResultRef` → 进程重启后引用全部失效，无法满足持久化回查。

## D-05 必需输入超限的预检快速失败与 018 终态对齐（FR-004）

- **问题**：当系统/Agent 指令 + 核心记忆 + 工具 schema + 当前用户任务 + 预留输出合计超过模型窗口 `W` 时，必须阻止发送注定失败的模型请求，并在同步入口与 018 运行协调器中呈现可读失败与可调整来源。
- **选择（Decision）**：
  - `PromptBuilder.buildWithBudget(...)` 在构造出 `ProviderRequest` 并交给 `ProviderService.chat(...)` **之前**执行硬校验；若 `mandatoryTokens + reservedOutputTokens > modelWindowTokens`，立即抛出 `BudgetExceededException`。
  - `BudgetExceededException` 包含：
    - `BudgetBreakdown breakdown`（各段估算 token、窗口上限、预留输出、超额 token 数）；
    - `List<String> adjustableSources`（按占用占比从高到低列出非零可调整项：`currentTask`、`coreMemory`、`systemPrompt`、`toolSchemas`、`reservedOutput`）；
    - 人类可读消息（如 `"上下文预算不足：必需输入(1180) + 预留输出(200) = 1380 超过模型窗口(1024)，超出 356 tokens；可调整来源：currentTask(620), systemPrompt(340), coreMemory(150), toolSchemas(70)"`）。
  - `ReActLoop` 不吞掉 `BudgetExceededException`，直接向上抛出：
    - **018 运行路径**：`RunCoordinator` 捕获后原子落盘唯一终态 `RunStatus.FAILED`，设置 `errorCode = "CONTEXT_BUDGET_EXCEEDED"` 与上述可读消息，发射 `RUN_TERMINAL` 事件；
    - **同步 Web 路径**：`GlobalExceptionHandler` 捕获后返回 HTTP `400 Bad Request` 与 5 字段 `ApiResponse`（`code=400`, `message=ex.getMessage()`, `traceId=...`）；
    - 整个失败路径中 `ProviderService.chat(...)` 调用次数恒为 **0**，不产生无效的 `llm_calls` 记录，但保留用户消息或按现有事务口径回滚（注意：`AgentService.process` 中 `sessionStore.save(session)` 在 `reActLoop.run(...)` 返回后执行，预检失败抛异常不会把未成功处理的半截状态写脏会话）。
- **理由（Rationale）**：零浪费 token、零无效上游错误，且给运维与用户明确指明「为什么超限」和「改哪里能解决」。
- **被否方案（Alternatives considered）**：
  - 自动截断 `currentTask` 或 `coreMemory` 强行发送 → 违反 FR-001（核心记忆不可截断）与 FR-004（必需内容装不下必须报预算不足）；
  - 返回伪造的正常文本回复（如 `"输入太长"` 当作普通 `COMPLETED`）→ 违反 018「预算不足属于可读失败」的终态语义。

## D-06 Phase 2 版本化会话摘要与重启续接（FR-005）

- **问题**：多轮长会话跨重启后需要继续利用较早对话的决定与上下文，同时不能因为历史版本漂移、并发写入或非配对边界切分导致摘要与近期历史错位或重复。
- **选择（Decision）**：
  - **版本与边界双锚定**：
    - 每条 `SessionSummary` 记录所属 `session_id`、单调递增 `summary_version`（同会话内从 1 递增）、生成时观测到的 `history_version`（来自 018 V8 `sessions.history_version`）、`covered_until_index`（半开区间 `[0, covered_until_index)`，**必须对齐完整 `HistoryUnit` 结束边界**，绝不落在 `TOOL_PAIR_GROUP` 内部）以及 `covered_digest`（对 `[0, covered_until_index)` 消息序列计算的 SHA-256 十六进制指纹）。
    - 重启后加载 `Session` 时，同时查出该会话最新 `ACTIVE` 摘要，检验三条有效条件：
      1. `0 < covered_until_index <= currentUserIndex`；
      2. `summary.historyVersion() <= session.historyVersion()`；
      3. 当前 `session.messages().subList(0, covered_until_index)` 的指纹等于 `summary.coveredDigest()`。
    - 任一条件不满足（例如历史被异常重建）则判定该摘要为过期（标记 `INVALIDATED`），退回无摘要路径重新编排，不误用错位摘要。
  - **增量摘要策略**：
    - 当 `sableos.context.summary.enabled=true` 且 `[existingCoveredUntil .. currentUserIndex)` 内未覆盖历史单元数 `>= minUnitsToSummarize`（默认 `4`）且其估算 token 超过 `floor(F * summaryTriggerRatio)`（默认 `0.70`）时，在 `AgentService` 持有的会话条纹 `ReentrantLock` 内同步触发 `SessionSummarizer.summarize(...)`（不持有 `synchronized` 锁，避免钉住 JDK 21 虚拟线程）。
    - 保留至少最近 `keepRecentUnits`（默认 `2` 个完整 `HistoryUnit`，即最近 1 轮完整问答或工具对）原样进入近期历史，仅将更早的完整单元纳入本次摘要覆盖范围。
    - 新摘要落库成功后，在同一数据库事务内将旧 `ACTIVE` 摘要更新为 `SUPERSEDED`、新摘要写入为 `ACTIVE`。
- **理由（Rationale）**：`history_version` + `covered_until_index` + `covered_digest` 三重锚定既满足 018 V8 字段契约，又彻底杜绝重启或历史迁移后的静默错位；保留原样近期单元直接满足 `TC-019-04`「旧事实与近期消息均可核对」。
- **被否方案（Alternatives considered）**：
  - 用摘要文本直接替换 `sessions.messages_json` 中的旧消息 → 破坏原始可查询历史，违反 FR-003、017 回归基线与 `TC-019-04`；
  - 摘要在后台异步线程独立跑完后回写 → 容易与后续请求并发竞态产生脏 `covered_until_index`，增加复杂度且难以稳定验收。

## D-07 摘要调用审计、异常回退与长期记忆严格隔离（FR-006、Edge Cases）

- **问题**：摘要需要调用 LLM，必须满足既有 `llm_calls` 审计与 018 `run_id` 关联；摘要调用本身可能失败；且摘要不能混淆为长期记忆。
- **选择（Decision）**：
  - **统一走 `ProviderService.chat(...)`**：`ProviderBackedSessionSummarizer` 构造不含可用工具（`availableTools = List.of()`）的纯文本摘要 `ProviderRequest`，使用目标 `Profile`（默认复用当前 Agent 的 `Profile.provider`；若部署者显式配置了 `sableos.context.summary.provider` 与 `sableos.context.summary.model`，则构造临时摘要 `Profile`），通过 `providerService.chat(session.id(), effectiveProfile, request)` 调用模型。
  - **审计与 018 `run_id` 关联**：因调用发生在当前 `RunContext` 与 `TraceContext` 作用域内，`LlmCallAuditor` 自动写入 `llm_calls`（带 `session_id`、`trace_id`、`run_id`、`success`、`error_message`、`prompt_tokens` 等）。此外，`SessionSummaryStore` 对成功与失败两种结果均落库记录：
    - 成功：写入 `status = ACTIVE`、`run_id`、`llm_call_id`（若可得）及摘要文本；
    - 失败：写入一条 `status = FAILED`、`run_id`、`error_message` 的审计行，**不动既有 `ACTIVE` 摘要**，也不修改 `sessions.messages_json`。
  - **失败回退链**：摘要异常（`ProviderFailureException`、超时、空输出）被 `PromptBuilder` 捕获后记录 WARN 日志 → 沿用最近一条有效 `ACTIVE` 摘要（若有）→ 将剩余未覆盖可裁减历史在预算 `F` 内按 `HistoryUnit` 裁剪 → 若必需段仍装不下，抛 `BudgetExceededException`。
  - **长期记忆零耦合**：`SessionSummarizer` 及其所有协作者不注入 `MemoryService`、`LongTermMemoryStore` 或 `MemoryTools`；长期事实自动提炼由独立规格 `027-memory-candidates-recall` 处理。
- **理由（Rationale）**：复用 `ProviderService.chat` 零改动既有审计主链路，同时 `session_summaries` 留存成败两态满足 `TC-019-04`「摘要成功与失败各有会话关联、失败回退不改原文、长期记忆无新增」全部断言。
- **被否方案（Alternatives considered）**：
  - 摘要失败直接中断整个用户对话 → 违反 Edge Cases「摘要失败时沿用最近可用的摘要或在有界范围内裁剪可裁减数据」；
  - 把摘要顺手写入 `MEMORY.md` → 严重违反 FR-006 与宪章「Memory 不与 Session 合并」红线。

## D-08 与 `PromptBuilder` / `ReActLoop` 及 020 多消息协议的兼容边界

- **问题**：当前主线 `PromptBuilder.build(Session, Profile)` 返回平铺文本的 `ProviderRequest(content, availableTools)`，而 `020-provider-message-capabilities` 将扩展结构化多消息 `ChatMessage` 列表。同时仓库已有大量 002/014 单测直接 `new PromptBuilder(loader, catalog, memory)`。
- **选择（Decision）**：
  - **向后兼容构造与方法**：保留现有 `PromptBuilder(ContextLoader, ToolCatalog, MemoryProvider)` 与 `PromptBuilder(ContextLoader, ToolCatalog, MemoryProvider, ZoneId)` 构造器及 `public ProviderRequest build(Session, Profile)` 方法；新增完整构造器接受 `ContextBudgetPolicy`、`TokenEstimator`、`ToolResultRefStore`（可空，默认内存实现或禁用引用落库）、`SessionSummaryStore`（Phase 2，可空）、`SessionSummarizer`（Phase 2，可空）。
  - **新主入口**：新增 `public PromptBuildResult buildWithBudget(Session session, Profile profile)`（及带显式 `ContextBudgetPolicy` 重载），供 `ReActLoop` 调用。`PromptBuildResult` 返回 `ProviderRequest`、`BudgetBreakdown`、本轮涉及的 `List<ToolResultRef>`、所采用的 `SessionSummary`（可空）与 `rawHeuristicPromptTokens`（供收到 `ProviderResponse.usage()` 后回传 `TokenEstimator.recordActualUsage(...)`）。
  - **渲染与预算解耦**：预算规划器先产出结构化计划 `AssembledPromptPlan(systemPrompt, coreMemory, summarySection, List<HistoryUnit> selectedUnits, List<SableTool> availableTools, BudgetBreakdown breakdown)`，再由渲染器输出 `ProviderRequest`。未来 020 切换到 `List<ChatMessage>` 时只需替换渲染步，预算、配对、引用与摘要逻辑零重写。
- **理由（Rationale）**：既有单测零破坏，同时为 020 预留干净的结构化接入点。
- **被否方案（Alternatives considered）**：
  - 强行删除旧 `PromptBuilder` 构造器 → 会导致 002/014 既有测试大量编译失败；
  - 预算计算只对最终拼接完的 `String` 做字符串切分 → 无法区分系统/核心记忆/工具配对/当前任务，且与 020 多消息协议完全不兼容。
