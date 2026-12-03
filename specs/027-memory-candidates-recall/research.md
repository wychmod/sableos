# Phase 0 Research & Design Decisions: 自动记忆候选与按需召回

**Feature**: `027-memory-candidates-recall` | **Date**: 2026-12-03

> 本文档记录 Phase 0 调研与关键架构决策（`D-01`–`D-08`），逐一消解 `spec.md` 中的并发、安全、三档后端兼容、崩溃恢复与 018/019/030 规格衔接问题。

---

## D-01: Per-Agent 显式开启与运行资格范围配置（`AGENT.md` `memory_extraction`）

### Decision

自动候选提取采用**双层显式开启（Opt-in）+ 不可绕过安全门禁**：
1. **实例级总开关**：`sableos.memory.extraction.enabled`，默认 `false`（符合 `spec.md` Assumptions「默认由部署者显式开启候选功能」）。总开关为 `false` 时，任何 Agent 均不触发自动提取，也不启动后台提取工作。
2. **Agent 级声明**：在 `.sableos/agents/<name>/AGENT.md` 的 YAML frontmatter 新增可选段 `memory_extraction`（映射为 `Profile.memoryExtraction`，缺省为 `MemoryExtractionConfig.disabled()`）：
   ```yaml
   memory_extraction:
     enabled: true
     provider: openai           # 可选，省略则沿用该 Agent 显式 provider.name
     model: gpt-4o-mini         # 可选，省略则沿用该 Agent 显式 provider.model
     allowed_channels: [web, cli]          # 可选，空集合表示允许所有非排除渠道
     allowed_visibilities: [protected, unprotected] # 可选，默认两者皆可（仍受 018 读取权限约束）
     default_ttl_days: 90       # 可选，建议有效期默认值（null 表示无默认过期）
     max_candidates_per_run: 5  # 可选，默认 5，硬上限 20
     sensitive_policy: FLAG_FOR_REVIEW     # SKIP | FLAG_FOR_REVIEW，默认 FLAG_FOR_REVIEW
   ```
3. **硬排除门禁（不可被 Agent 配置覆盖）**：
   - `RunMode.PREFLIGHT`（030 预检/试验运行）**一律拒绝触发提取**并记可读跳过原因（`PREFLIGHT_RUN_EXCLUDED`）。
   - 非 `RunStatus.COMPLETED` 的运行（`FAILED`、`TIMED_OUT`、`CANCELLED`、`WAITING_INPUT`）**一律不触发提取**。
   - 源会话被归档/不可访问，或全部有效内容被策略排除时，跳过候选生成并记结构化日志/跳过审计原因，不抛异常。
   - 敏感数据命中 018 `SensitiveDataSanitizer` 时：
     - `sensitive_policy = SKIP`：直接跳过该条事实并记录可读跳过原因（不含明文密钥）；
     - `sensitive_policy = FLAG_FOR_REVIEW`：对事实文本执行 `SensitiveDataSanitizer.sanitize(...)` 脱敏（明文凭据替换为 `[REDACTED]`），将候选标记 `sensitive_flagged = true` 与可读原因，交由管理员人工核查，严禁明文入库。

### Rationale

- 满足 FR-001「按 Agent 配置是否启用自动候选，以及可处理的会话或运行范围」与 Edge Case 1「源会话不可访问、试验运行或敏感数据被策略排除时跳过或交给管理员核查」。
- 双层开关保证旧部署升级后行为零漂移，同时满足多 Agent 共存时 A 开启、B 关闭的验收要求（`TC-027-01`）。
- 保留 `Profile` 既有 10 参构造器委托给 11 参主构造器（默认 `MemoryExtractionConfig.disabled()`），确保全部既有单测零改动编译通过。

### Alternatives Considered

- **仅用全局配置统一开启所有 Agent**：违背 FR-001「按 Agent 配置」与 `TC-027-01`（A 启用、B 不启用）。
- **允许 `PREFLIGHT` 运行通过配置开启提取**：与 030 预检运行「零副作用、不污染正式状态」定位冲突，故硬排除。

---

## D-02: 有界异步提取执行器、显式上下文传播与独立模型审计

### Decision

1. **终态后异步触发**：
   - 在 `sableos-core` 定义 `PostRunMemoryExtractionListener` 回调接口，由 `RunCoordinator`（018 终态 CAS 成功后，即 `sessionStore.save(session)` 与 `RUN_TERMINAL` 发布之后）及兼容同步入口 `AgentService.process(...)`（`sessionStore.save(session)` 之后）调用。
   - 触发回调外层捕获一切 `Throwable`（仅记 sanitized 警告日志），确保**提取提交失败、执行器饱和、提取模型超时或抛错，绝对不会影响主运行的返回值、终态、事件流或会话历史**（满足 018 唯一终态与 FR-001）。
2. **有界虚拟线程执行器（禁止第二个 `TaskDecorator`）**：
   - `MemoryExtractionExecutor`（`sableos-memory`）内部使用 JDK 21 虚拟线程（`Executors.newVirtualThreadPerTaskExecutor()`）配合显式 `Semaphore(maxConcurrency)`（默认 4）与有界等待队列（`ArrayBlockingQueue(queueCapacity)`，默认 128）及后台调度器。
   - 队列满时执行非阻塞丢弃（`offer == false`），记录警告日志与计数指标，绝不在主线程阻塞或调用 `CallerRunsPolicy`。
   - 遵守 `AGENTS.md` §5.2 与 `ObservabilityConfig` 红线：**不注册第二个 Spring `TaskDecorator` bean**。
3. **显式上下文传播（零 `InheritableThreadLocal`）**：
   - 在提交线程立即调用 018 `RuntimeContextSnapshot.capture()`，捕获 `TraceSnapshot`、`Profile`、`ToolExecutionContext.agentName()`、`Principal`；同时构造提取专用的子 Span（保留原 `traceId` 实现端到端链路关联，派生新 `spanId`）并**显式剥离主运行的 `RunContext`**（避免后台提取误向已关闭的主运行 `RunEventSink` 发射事件或触发主运行 `CancellationToken`）。
   - 在提取工作线程内以 `try-with-resources` 打开捕获后的上下文（`TraceContext` + `ProfileContext` + `ToolExecutionContext` + `PrincipalContext`），并在 `finally` 逐一恢复原值。
4. **独立可追溯模型审计**：
   - `LlmMemoryExtractor` 使用显式解析的提取 `ProviderRef` 构造受限 `Profile` 与单轮 `ProviderRequest(prompt, List.of())`，调用既有 `ProviderService.chat(sourceSession.id(), extractionProfile, request)`（不走 `ReActLoop`，`internalToolExecutionEnabled(false)`）。
   - `LlmCallAuditor` 沿既有链路由 018 重载落库到 `llm_calls`：保留 `session_id = sourceSession.id()`、`trace_id = 主运行 traceId`，`run_id` 记录来源 `sourceRunId`（若无则 null），且返回/可关联本次调用的 `extraction_llm_call_id` 写入 `memory_candidates`，并与主运行 LLM 调用可清晰区分审计。
   - 提取任务受独立超时约束（`sableos.memory.extraction.timeout`，默认 `30s`），不共享主运行截止时刻。

### Rationale

- 精确回应 `TC-027-01` 的门闩测试场景：主运行先结束返回终态，后台提取阻塞在受控提取模型门闩上；释放门闩后生成候选并查到独立 `llm_calls` 审计记录，且跨线程保留 `traceId` 与 `Agent` 上下文。
- 严格避免 JDK 21 虚拟线程 `synchronized` 钉住载体线程问题与 `InheritableThreadLocal` 泄露风险。

### Alternatives Considered

- **复用 Spring `@Async` + 新增自定义 `TaskDecorator`**：直接违反 `AGENTS.md` §5.2 红线（第二个 `TaskDecorator` 会使 `SimpleAsyncTaskExecutorBuilder.getIfUnique()` 静默失效）。
- **同步在主请求结束前执行提取**：会拖慢主运行响应时间，并可能因提取超时/异常污染主运行结果，违反 FR-001 与 018 唯一终态。

---

## D-03: 候选可见性与授权边界（绑定源会话/运行 018 鉴权）

### Decision

1. **创建时固化来源鉴权快照**：
   - 生成候选时，从源 `Session` 与源 `RunRecord` 固化四元组到 `memory_candidates`：`source_session_id`、`source_run_id`、`source_owner_principal_id`、`source_visibility`（`protected` / `unprotected`）。
2. **新端点一律走 018 `AccessAuthorizer`**：
   - 所有 `/api/v1/agents/{name}/memory/candidates/**` 与 `/api/v1/agents/{name}/memory/entries/**` 端点第一步必须执行 `accessAuthorizer.requireAuthenticated(principal)`，匿名或无效凭证返回 HTTP `401`（5 字段 `ApiResponse`）。
3. **源会话可见性过滤（FR-002）**：
   - 查询候选列表 `GET /api/v1/agents/{name}/memory/candidates` 时：
     - 首先要求主体具备目标 Agent 的访问/管理权限（`ADMIN` 角色，或 `principal.allowedAgents().contains(name)`）；否则返回 `403`。
     - 其次对每条候选按实时源会话权限二次判定：若源会话仍存在，调用 `accessAuthorizer.canViewSession(principal, sourceSession)`；若源会话已被清理/不存在，则基于候选固化的 `(source_owner_principal_id, source_visibility)` 判定（`protected` 仅允许 `owner` 或系统 `ADMIN` 查看）。**无权查看来源的候选绝不向调用方返回其 `factSummary` 或任何来源片段**。
   - 对单条候选执行 `approve` / `reject` / `reconcile` 时，若调用方既无该 Agent 管理权、或对该候选的源会话无查看权，返回 `403`（跨 Agent 访问返回 `404` 避免探测存在性）。
4. **写入与作废权限（FR-003、FR-006）**：
   - 批准写入、手工新增条目与作废已确认事实均要求 Agent 管理权限（`principal.isAdmin()` 或 `roles` 含 `AGENT_ADMIN` 且 `allowedAgents` 允许该 Agent）；普通用户或无权身份尝试作废已确认事实时一律返回 `403 ForbiddenException`（覆盖 `TC-027-03` 与 `TC-027-04`）。

### Rationale

- 避免「A 用户和 Agent 对话产生候选 → 无权查看 A 会话的 B 操作员通过候选列表窥探 A 的私密对话内容」的越权泄露路径。
- 复用 018 既定 `Principal` / `AccessAuthorizer` 底座，不发明第二套鉴权体系。

### Alternatives Considered

- **只要有 Agent 列表权限就展示该 Agent 全部候选**：违背 FR-002「仅向获准查看来源的人呈现其内容」，存在跨用户 `protected` 会话信息泄露风险。

---

## D-04: 管理员编辑、显式 Scope 确认与候选状态机

### Decision

1. **确认前零正式写入**：
   - 提取产物只写 `memory_candidates`（初始状态 `PENDING`），绝不自动调用 `LongTermMemoryStore.append`。
   - 处于 `PENDING`、`REJECTED`、`EXPIRED` 状态的候选对长期记忆后端的写入次数恒为 `0`。
2. **显式 Scope 与编辑能力（FR-003）**：
   - 批准请求 `ApproveCandidateRequest` 必须显式传入 `scope`（`CORE` 或 `ARCHIVAL`，缺省或非法值直接返回 HTTP `400`——**系统不猜测写入分区**，延续 `LongTermMemoryStore` 契约三）。
   - 管理员可在批准时覆盖 `content`（编辑后的事实摘要，非空且经长度与敏感校验）、`category`、`expiresAt`（可传 `null` 表示不过期，或显式 ISO-8601 未来时间）。
3. **过期候选门禁**：
   - 若候选存在 `expiresAt != null && !expiresAt.isAfter(clock.instant())`，在读取或批准前懒切换为 `EXPIRED`；尝试批准已过期候选返回 HTTP `409 Conflict`（错误码 `CANDIDATE_EXPIRED`），绝不写入长期记忆。
4. **完整确认审计字段**：
   - 确认记录在 `memory_candidates` 行上持久化 `reviewed_by`（操作者 `Principal.id()`）、`reviewed_at`、`target_scope`、`approved_content`、`correlation_id`、`written_entry_id`，同时把 `confirmedBy` / `confirmedAt` / `sourceRunId` / `sourceSessionId` 同步写入目标记忆后端元信息（支持双向核对）。

### Rationale

- 完整覆盖 `TC-027-02`（待确认/拒绝/已到期零写入，编辑并显式选 scope 批准，目标 scope 与操作者可核对）。

### Alternatives Considered

- **独立建 `memory_confirmations` 子表存确认记录**：对于单候选至多产生一次有效确认的 1:0..1 关系，拆表会增加跨表事务复杂度且不利于单行 CAS 原子迁移；将确认字段与 `attempt_count`/`write_stage` 放在 `memory_candidates` 同一行上，单条 SQL 条件 `UPDATE` 即可原子锁态。

---

## D-05: 确定性 `correlation_id`、重复事实去重与两阶段提交 / `PENDING_RECONCILIATION` 恢复协议

### Decision

本决策直接解决 FR-004 与 `TC-027-05`（提交后回执丢失 + 进程重启恢复）。

1. **确定性写入关联键与重复指纹**：
   - 写入关联键（唯一标识一次「候选 → 目标 Agent + Scope」的正式落盘意图）：
     ```text
     correlation_id = sha256Hex(candidateId + ":" + profileName + ":" + targetScope.name())
     ```
     同一候选在同一目标 Agent 和同一 `targetScope` 下重复批准或安全重试，始终生成完全相同的 64 位小写十六进制 `correlation_id`。
   - 语义/规范化内容指纹（用于识别不同候选提取出的重复事实，FR-004）：
     ```text
     normalized = NFKC(content).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT)
     fact_fingerprint = sha256Hex(profileName + ":" + targetScope.name() + ":" + normalized)
     ```
     批准前先查目标 Agent + Scope 下是否已存在未作废、未过期的同指纹正式记忆或同指纹已批准候选：若已存在，不执行重复写入，直接将候选标记 `APPROVED`（`write_stage = DEDUPLICATED`，`written_entry_id` 指向已有条目，`status_reason = "DUPLICATE_FACT_REUSED"`）并返回幂等成功。
2. **并发控制（无 `synchronized` 阻断虚拟线程）**：
   - `MemoryConfirmationServiceImpl` 使用 64 条纹 `ReentrantLock`（按 `candidateId` 哈希定位），仅保护内存级互斥，**绝不在 `synchronized` 内执行 DB/文件/HTTP I/O**；持久化层面以 SQL 条件 `UPDATE ... WHERE id = :id AND status = :expected` 作为最终并发屏障。
3. **两阶段提交状态推进（区分「提交前失败」与「提交后失联」）**：
   - **Stage 1（预声明，DB Tx 1）**：条件更新 `PENDING → WRITING`，写入 `target_scope`、`approved_content`、`correlation_id`、`reviewed_by`、`reviewed_at`、`write_stage = PRE_SUBMIT`、`attempt_count = attempt_count + 1`。
     - 若目标候选已为 `APPROVED` 且请求 `targetScope` 一致：直接幂等返回已有结果（写入次数 0）。
     - 若目标候选已为 `APPROVED` 但请求不同 `targetScope`，或状态为 `REJECTED`/`EXPIRED`：抛出 `ConflictException`（HTTP `409`）。
     - 若目标候选已为 `PENDING_RECONCILIATION`：直接转入下方 **Stage 3 对账流程**，绝不盲目追加！
   - **Stage 2a（即将发往后端前，DB Tx 2）**：将 `write_stage` 从 `PRE_SUBMIT` 更新为 `SUBMITTING` 并立即提交事务。
     - 若在进入后端写入前（如参数校验、本地准备、连接尚未发出前明确拒绝 `ConnectException`）即失败，则属于**可确认未提交**：将状态回退至 `PENDING`、`write_stage = FAILED_RETRYABLE`，记录 `status_reason`，允许安全重试。
   - **Stage 2b（调用后端 `appendWithMetadata`）**：携带 `correlation_id` 及完整 `MemoryFactMetadata` 写入目标后端。
     - **成功收到回执**：DB Tx 3 更新 `WRITING → APPROVED`、`write_stage = CONFIRMED`、`written_entry_id = result.entryId()`。
     - **SQLite 后端的特殊强保证**：`memory_entries.correlation_id` 具备部分唯一索引；若重试命中唯一键冲突，先按 `correlation_id` 查回已有行 ID 后收敛为 `APPROVED`，天然幂等。
     - **收到歧义失败（连接中断 / SocketTimeout / EOF / 5xx 未知是否落盘）**：DB Tx 3 立即更新 `WRITING → PENDING_RECONCILIATION`、`write_stage = AMBIGUOUS`，记录可读原因，并返回状态为 `PENDING_RECONCILIATION` 的视图（**不回退到 `PENDING`，不自动盲目追加**）。
   - **崩溃中断场景（写入后端后、DB Tx 3 更新 `APPROVED` 前进程重启）**：
     - 重启时 `StartupMemoryReconciler` 扫描所有遗留 `status = 'WRITING'` 行：
       - `write_stage == PRE_SUBMIT`（崩溃发生在发往后端前）→ 安全恢复为 `PENDING`（`write_stage = FAILED_RETRYABLE`）；
       - `write_stage == SUBMITTING`（崩溃发生在调用后端期间或已落盘未收口）→ 强制转为 `PENDING_RECONCILIATION`（`write_stage = AMBIGUOUS`），再进入 Stage 3 对账。
4. **Stage 3（基于可核验证据的对账协议，`MemoryReconciliationProbe`）**：
   - 触发入口：启动期自动对账（可配开关 `sableos.memory.reconciliation.on-startup=true`）、管理员显式调用 `POST .../candidates/{candidateId}/reconcile`、或重启后对 `PENDING_RECONCILIATION` 候选再次调用 `approve`。
   - 调用 `MemoryReconciliationProbe.probeByCorrelationId(profileName, targetScope, correlationId)`，返回三态结果 `ProbeResult`：
     - **`FOUND(entryId)`**：后端存在带完全匹配 `correlation_id` 的持久化记录 → 直接更新 `PENDING_RECONCILIATION → APPROVED`（`write_stage = RECONCILED`、`written_entry_id = entryId`），**零额外写入**。
     - **`NOT_FOUND`**：仅当后端完成**权威全量核查**且未发生截断/网络错误，确证该 `correlation_id` 不存在（如本地完整读完 `MEMORY.md`、SQLite 查表返回 0 行、或 Mem0 未触及分页上限且 200 OK 返回全量无匹配）→ 安全重试写入一次（携带同一 `correlation_id` 重新走 `WRITING` → `APPROVED`）。
     - **`INDETERMINATE(reason)`**：后端回查被禁用/配置关闭、网络不可达、返回 4xx/5xx 或 Mem0 触及 `MAX_PAGES` 分页截断无法证明不存在 → **强制保留 `PENDING_RECONCILIATION` 状态**，更新 `status_reason = reason`，**严禁盲目追加**！

### Rationale

- 逐字契合 FR-004 与 `TC-027-05` 的全部四条断言：
  1. 远程 Mem0 持久化后断开回复 + 允许回查 → `FOUND` 收敛为 `APPROVED`，真实条数 = 1；
  2. 远程 Mem0 持久化后断开回复 + 禁止回查 → `INDETERMINATE` 保留 `PENDING_RECONCILIATION`，无盲目追加，真实条数 = 1；
  3. 本地 SQLite / Markdown 写入后、状态更新前模拟重启 → 启动期或重复批准触发探针命中 `correlation_id` → 恢复 `APPROVED`，真实条数 = 1；
  4. 提交前可确认未写入的失败（`TC-027-02`）→ 回退 `PENDING`/`FAILED_RETRYABLE` 后重试仅写入 1 次。

### Alternatives Considered

- **仅在本地记录写前日志、重启无条件重放写入**：一旦 Mem0 远端已落盘但回执丢失，无条件重放必然产生两条重复事实，直接违反 FR-004 与 `TC-027-05`。
- **把 Mem0 改为同步先查后写且不设 `PENDING_RECONCILIATION` 状态**：当回查接口不可用或被策略禁用时，无处安放不确定状态，要么假成功要么重复写。

---

## D-06: 按需召回评分、核心区不截断与失效标记、及 019 预算/摘要隔离

### Decision

1. **`CORE` 与 `ARCHIVAL` 分区契约严格保持**：
   - `CORE`（核心记忆）：
     - 永不截断（满足 `MemoryStoreContractTest` 契约二与 019 `BudgetBreakdown.mandatoryInputTokens()`）。
     - 未作废（`invalidatedAt == null`）的核心事实始终全量渲染；若 `expiresAt != null && !expiresAt.isAfter(now)`，**保留核心事实完整原文**，但在渲染行附加显式失效标记：
       `- [2026-10-01] [已过期·待复核 expiredAt=2026-11-01T00:00:00Z] <原文>`
       并在存在已过期核心事实时附一段固定提示头：「`以下标注 [已过期·待复核] 的核心记忆已超过有效期，仅供核对参考，请勿作为当前有效事实直接执行，待授权用户更新或作废。`」。
     - 已授权作废（`invalidatedAt != null`）的核心事实不再注入有效上下文（归入已作废审计视图）。
   - `ARCHIVAL`（归档记忆）：
     - 任何 `invalidatedAt != null` 或 `expiresAt != null && !expiresAt.isAfter(now)` 的归档事实，在 `load(...)`、`memorySection(...)`、`recallByKeyword(...)` 及按需任务召回中**全部排除**，绝不注入当前任务。
     - 既有无有效期（`expiresAt == null`）的旧手工记忆持续视为有效（满足 Edge Case 3）。
2. **按需召回评分模型（`MemoryProvider.memorySection(Profile, MemoryRecallQuery)`）**：
   - `PromptBuilder` 组装上下文时提取当前用户任务文本，构造 `MemoryRecallQuery(taskText, maxArchivalEntries, maxArchivalChars, clock.instant())`，调用 `memoryProvider.memorySection(profile, query)`（旧调用方直接调 `memorySection(profile)` 时走默认兼容路径）。
   - **Agent 隔离硬过滤**：仅加载 `entry.profileName.equals(profile.name())` 的条目，跨 Agent 私有事实绝不进入候选集（`TC-027-03`）。
   - **综合打分公式**（面向归档区有效条目）：
     ```text
     score = relevance(query, entry) * sourceValidity(entry) * freshness(entry, now)
     ```
     - `sourceValidity(entry)`：若已作废或跨 Agent 为 `0.0`（剔除）；若来自手工写入或有效来源确认为 `1.0`。
     - `freshness(entry, now)`：若已过期（`expiresAt != null && !expiresAt.isAfter(now)`）为 `0.0`（剔除）；否则为 `1.0`（可乘轻微时近系数 `0.85 + 0.15 * exp(-ageDays / 90.0)` 作同分排序）。
     - `relevance(query, entry)`：
       - 对中文/英文混合文本执行确定性分词与 2-gram/词项重叠率（BM25 简化/Jaccard + 子串加权），结果归一化到 `[0.0, 1.0]`；
       - Mem0 后端若通过语义搜索返回 `score`，可与本地关键词相关度融合；
       - `relevance < minScore`（默认 `0.15`）的无关条目不注入，避免把无关归档塞进上下文。
   - 按 `score` 降序截断至 `maxArchivalEntries`（默认 8）与 `maxArchivalChars`（默认 2000，同时服从既有 `MAX_ARCHIVE_CHARS = 4000` 及 019 `ContextBudgetPolicy` 可编排预算）。
3. **与 019 上下文预算 & 会话摘要的清晰边界**：
   - `CORE` 记忆段仍计入 019 的 `coreMemoryTokens`（必需输入，永不截断）；按需召回的 `ARCHIVAL` 段计入可裁剪的记忆/预算切片，确保 `totalEstimatedInputTokens + reservedOutputTokens <= modelWindowTokens`。
   - 019 `SessionSummarizer` 只读写 `session_summaries` 表，不接触 `memory_candidates` 或 `memory_entries`；027 `MemoryExtractor` 只写 `memory_candidates`，绝不修改 `session_summaries` 或 `sessions.messages_json`。

### Rationale

- 同时满足 FR-005、SC-002、`TC-027-03` 与 019 宪章不变量，既保证相关性与时效过滤，又不在核心区偷偷丢字。

### Alternatives Considered

- **直接删掉或隐藏已过期的 `CORE` 记忆**：违背 FR-005「核心分区内容继续依契约保留，已过期事实明确标记为失效，供获准用户处理」和 `TC-027-03`「核心原文仍在且标记失效」。
- **在核心阶段引入向量数据库做召回**：违背宪章 VI（向量检索属扩展阶段）与单二进制无外部中间件约束。

---

## D-07: 三档后端元信息兼容与旧记录零破坏（Markdown / SQLite / Mem0）

### Decision

在 `LongTermMemoryStore` 上新增带 `default` 回退的扩展方法，保持原 `append(content, scope, profileName)`、`load(profileName)`、`recallByKeyword(keyword, profileName)` 签名和行为 100% 不变：

| 维度 | `MarkdownMemoryStore` | `SqliteMemoryStore` | `Mem0MemoryStore` |
| --- | --- | --- | --- |
| **旧记录兼容** | 无 HTML 注释的行解析为 `expiresAt=null, invalidatedAt=null, correlationId=null`，`entryId` 按稳定位置/内容哈希派生 | V15 新增列全部可空，旧行均为 `NULL`，直接按有效无过期手工记忆处理 | 缺少 `expires_at` / `invalidated_at` / `correlation_id` 的旧 Mem0 记录继续按 `metadata.scope` 正常读写 |
| **元信息载体** | 行尾追加单行紧凑 JSON 注释：`<!-- sableos:mem {"id":"...","cid":"...","cat":"...","run":"...","sess":"...","exp":"...","by":"...","at":"..."} -->` | Flyway `V15` 在 `memory_entries` 新增 7 列及 `uq_memory_entries_correlation_id` 部分唯一索引 | `add` 请求体 `metadata` 映射携带 `scope`, `correlation_id`, `candidate_id`, `source_run_id`, `source_session_id`, `category`, `expires_at`, `confirmed_by`, `confirmed_at`, `created_at`（仍保持 `infer=false`） |
| **渲染输出** | `load(...)` / `recallByKeyword(...)` 剥离 `<!-- sableos:mem ... -->` 注释，避免把内部 JSON 暴露进 LLM 提示词；过期 `CORE` 行注入 `[已过期·待复核]` 标注 | `load(...)` 渲染格式仍为 `- [<createdAt>] <content>`，过期 `CORE` 行附 `[已过期·待复核]`；`recallByKeyword` 过滤作废与过期归档 | 客户端按 `metadata.scope` / `expires_at` / `invalidated_at` 过滤；过期 `CORE` 附 `[已过期·待复核]`；过期/作废 `ARCHIVAL` 排除 |
| **并发与原子性** | 按目标文件路径哈希的 64 条纹 `ReentrantLock` + 写临时文件后原子替换 `MEMORY.md`（零 `synchronized`） | SQLite/PG ACID 事务 + `correlation_id` 部分唯一索引 | 无状态 `RestClient` 调用，无本地锁 |
| **对账探针** | 读目标 Agent `MEMORY.md` 扫描全部带 `cid` 标签行；读取成功命中返 `FOUND(id)`，未命中返 `NOT_FOUND`；I/O 异常返 `INDETERMINATE` | 查询 `SELECT id FROM memory_entries WHERE profile_name=? AND scope=? AND correlation_id=?`；命中返 `FOUND`，0 行返 `NOT_FOUND`，DB 异常返 `INDETERMINATE` | 调用 `fetchAll(profileName)` 检查 `metadata.correlation_id`；若命中返 `FOUND(id)`；若**未触及 `MAX_PAGES` 分页上限且无错误**返 `NOT_FOUND`；若配置禁探针/网络失败/分页截断一律返 `INDETERMINATE` |
| **授权作废** | 条纹锁内定位目标 Agent 文件中匹配 `id` 的行，在注释写 `"inv":"<iso>","invBy":"<principal>"`（保留审计但排除有效召回）；跨 Agent 返回 `false`（404） | `UPDATE memory_entries SET invalidated_at=:now, invalidated_by=:actor WHERE id=:id AND profile_name=:profile AND invalidated_at IS NULL`；影响 0 行返 `false` | 先通过 `fetchAll(profileName)` 校验 `id` 归属当前 `userIdOf(profileName)`，再调用 `DELETE /v3/memories/{id}/`（Platform）或 `DELETE /memories/{id}`（OSS）；非本 Agent 归属拒绝并返回 `false` |

### Rationale

- 既让既有 `MemoryStoreContractTest`、`MarkdownMemoryStoreTest`、`SqliteMemoryStoreTest`、`Mem0MemoryStoreTest`、`MemoryToolsTest` 全部零修改通过，又让三档后端都完整兑现 `TC-027-04` 与 `TC-027-05`。
- 特别堵住了 Mem0 分页上限（`MAX_PAGES = 10`）可能导致误判 `NOT_FOUND` 的隐患：只要分页被截断或 HTTP 失败，探针一律保守返回 `INDETERMINATE`。

### Alternatives Considered

- **只对 SQLite 实现候选与元信息，Markdown/Mem0 降级为不支持**：直接违背 FR-006、SC-002 与 `TC-027-04` / `TC-027-05`。

---

## D-08: 授权作废、清理边界与配置治理

### Decision

1. **已确认事实的授权作废与清理（FR-006）**：
   - 提供 `DELETE /api/v1/agents/{name}/memory/entries/{entryId}`：
     - 鉴权：018 `requireAuthenticated`（`401`）+ Agent 管理权检查（`403`）。
     - 隔离：必须同时匹配 `profileName == name` 与 `entryId`，防止管理员 A 通过猜测 ID 作废 Agent B 的记忆（越界返回 `404`）。
     - 幂等与可审计：SQLite 与 Markdown 保留 `invalidated_at`、`invalidated_by` 审计信息，随后所有有效读取/召回均排除该条；Mem0 验证归属后调用远端删除接口并记录作废审计日志。
2. **授权手工写入入口**：
   - 提供 `POST /api/v1/agents/{name}/memory/entries`：供管理员或集成夹具直接以显式 `scope`、可选 `category`、`expiresAt` 写入记忆条目并返回 `entryId`，复用与候选确认一致的元信息格式与权限边界。
3. **配置开关与安全默认值**：
   - `sableos.memory.extraction.enabled=false`（默认关闭）
   - `sableos.memory.extraction.max-concurrency=4`
   - `sableos.memory.extraction.queue-capacity=128`
   - `sableos.memory.extraction.timeout=30s`
   - `sableos.memory.extraction.provider=`（默认空，回退 Agent 自身显式 provider）
   - `sableos.memory.extraction.model=`（默认空，回退 Agent 自身显式 model）
   - `sableos.memory.reconciliation.on-startup=true`
   - `sableos.memory.reconciliation.probe-enabled=true`（测试夹具或受限环境可显式置 `false` 验证禁止回查时的 `PENDING_RECONCILIATION` 行为）
   - `sableos.memory.recall.max-archival-entries=8`
   - `sableos.memory.recall.max-archival-chars=2000`
   - `sableos.memory.recall.min-score=0.15`

### Rationale

- 所有运行阈值与安全门禁可配置、可测试、默认安全；`probe-enabled` 开关为生产禁用高开销全表/远端回查及 `TC-027-05`「禁止回查写入证据」提供一等契约支持。

### Alternatives Considered

- **开放 `DELETE /memory/entries/{entryId}` 给普通对话用户**：违背 FR-006 与 `TC-027-03`「尝试以无权身份作废已确认事实 → 越权作废拒绝」。
