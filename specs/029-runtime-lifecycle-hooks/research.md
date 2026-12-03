# Phase 0 Research: 生命周期 Hook（`029-runtime-lifecycle-hooks`）

> 本文档固化 `029-runtime-lifecycle-hooks` 全部关键技术决策（`D-01`–`D-08`），对齐 [spec.md](./spec.md)、[constitution.md](../../.specify/memory/constitution.md)、[018 契约](../018-live-run-events/contracts/run-events-and-core.md) 与 [021 契约](../021-tool-discovery-concurrency/contracts/tool-authz-and-discovery.md)。

---

## D-01: 三个 Hook 节点与确定性优先级排序

### Decision

首版固定定义三个生命周期节点（`HookPoint`）：
1. `PRE_TOOL`：工具实际执行前的阻断性决策点；
2. `POST_TOOL`：工具实际执行并落 `tool_invocations` 审计后的观察性扩展点；
3. `RUN_END`：018 `RunCoordinator` 完成单终态 CAS 且发布唯一 `RUN_TERMINAL` 后的观察性扩展点。

规则匹配采用显式白名单范围（`HookScope`：`profileNames` 与 `toolNames`；空集合表示匹配该维度全部对象，其中 `RUN_END` 仅匹配 `profileNames` 且禁止声明 `toolNames`），命中集合按**全序键 `(priority ASC, createdAt ASC, hookId ASC)`** 确定性排序：
- `PRE_TOOL` 按该顺序**串行求值**：每条规则记录 `executionOrder`（1-based）；一旦某条规则返回 `DENY` 或触发 fail-closed（异常 / 超时 / 不可识别决定），立即短路终止，阻断工具执行；仅当全部命中规则均明确返回 `ALLOW` 时才进入第 4 步复检。
- `POST_TOOL` 与 `RUN_END` 为每条命中规则赋予确定性 `executionOrder`，在有界虚拟线程上独立受控执行（单条失败或超时绝不阻断其余兄弟规则，详见 `D-04`）。

规则读路径采用 `AtomicReference<List<HookRule>>` 不可变快照（模仿既有 `WhitelistSandbox`），启动时从 `HookRuleStore` 加载，管理员经 API 增删改写库成功后立即原子刷新快照——热路径零锁、零数据库读放大。

### Rationale

- 需求 FR-001 与 TC-029-01 要求「明确适用对象、事件顺序」，引入 `(priority ASC, createdAt ASC, hookId ASC)` 三级稳定键可确保即使管理员配置相同 `priority`，跨重启与不同数据库（SQLite / PostgreSQL）的顺序也完全一致。
- `PRE_TOOL` 串行短路既能准确审计「规则 1 允许 → 规则 2 拒绝/超时」的顺序，也能在规则 1 已拒绝时避免后续规则产生多余开销。

### Alternatives Considered

- **在 `AGENT.md` frontmatter 中内嵌 Hook 定义**：被拒绝。Hook 属于部署运维跨 Agent 治理规则（如全局合规校验、统一运维告警），放进 `AGENT.md` 会把部署级防线交给 Agent 作者修改，且违背「由部署管理员统一管理与审计」的 FR-001 定位。
- **使用 `LinkedHashMap` 按插入顺序排序**：被拒绝。缺乏显式优先级字段无法由管理员调整规则先后，且数据库查询未显式 `ORDER BY` 时行为不确定。

---

## D-02: 首版有界动作类型（`HookActionType`）与安全能力矩阵

### Decision

首版严格收敛为三种有明确契约的内置动作类型，**不引入任意脚本引擎（无 Groovy / SpEL / JS / Shell 执行）**：

| `HookActionType` | 允许绑定的 `HookPoint` | 语义与安全约束 |
| --- | --- | --- |
| `RULE_VALIDATE` | 仅 `PRE_TOOL` | 纯内存声明式断言：`requiredFields`、`forbiddenFields`、`fieldAllowlist`（字段允许枚举值）、`fieldDenylist`（字段禁用枚举值）、`argumentRegexAllow`、`argumentRegexDeny`、`maxArgumentChars`。全部条件均基于**经 `HookContextProjector` 白名单投影与净化后的输入**求值；全部通过返回 `ALLOW`，任一不满足返回 `DENY` 并附明确可读原因。 |
| `AUDIT_LOG` | `PRE_TOOL`、`POST_TOOL`、`RUN_END` | 将净化后的 `HookContext` 摘要写入结构化 SLF4J 日志（自定义 `loggerCategory` 受 `[A-Za-z0-9._-]+` 白名单限制，所有值经 `SensitiveDataSanitizer.sanitizeForLog` + `replaceAll("[\r\n]", "_")`）并落 `hook_executions`；在 `PRE_TOOL` 上成功时恒返回 `ALLOW`，异常或超时按 fail-closed 阻断。 |
| `NOTIFY_CHANNEL` | 仅 `POST_TOOL`、`RUN_END` | 按名引用全局 `NotifyChannelStore` 中的已注册渠道发送净化摘要消息。**三重硬前提**：(1) 创建/更新规则时管理员必须显式设置 `allowExternalSideEffect=true`；(2) `NORMAL` 模式下经 `HookNotifyDispatcher`（`sableos-tool` 实现）先调用 `WhitelistSandbox.enforce(HTTP_REQUEST, url)` 再调用 `NotifyChannelAdapter.send`；(3) `PREFLIGHT` 模式下受 `D-08` 强制拦截（模拟或跳过）。禁止绑定到 `PRE_TOOL`，防止未复检/未执行的动作产生提前外部通知副作用。 |

**正则与配置防 ReDoS 保护**：
- 管理员提交规则时预编译正则表达式，语法非法直接返回 `400`；正则长度上限 `512` 字符；单条规则正则项总数上限 `16`；
- 执行期对参与正则匹配的字段值截断至 `sableos.hooks.max-regex-input-chars`（默认 `2048`），并在虚拟线程中受 `timeoutMs` 硬限时中断保护（使用可中断 `CharSequence` 包装，在 `Thread.currentThread().isInterrupted()` 时抛中断异常，避免 JDK 正则回溯无视中断）。

**受控测试/扩展 SPI**：
- `com.sableos.core.hook.HookActionHandler` 作为内部受控 SPI 供三种内置动作实现与自动化测试夹具（如 TC-029-01 模拟缺失/未知决定、TC-029-02 门闩暂停、TC-029-03 超时夹具）注入，不向外部 REST API 暴露任意代码加载。

### Rationale

- 严格遵守 FR-001（「首版从有明确契约的校验、记录与通知动作开始」）、Spec 范围边界（「自定义无限制脚本由对应需求另行定义」）与宪法 VIII。
- `NOTIFY_CHANNEL` 禁止绑定 `PRE_TOOL` 避免了「Hook 发出了外部通知，但随后的第 4 步复检撤权导致工具根本没执行」的语义错位。

### Alternatives Considered

- **允许 SpEL / CEL / JavaScript 表达式**：被拒绝。引入外部依赖或动态求值攻击面，违反首版有界契约要求，且难以保证零凭据泄露与确定性有界耗时。

---

## D-03: 严格 6 步工具执行管道与 `PRE_TOOL` fail-closed + 执行前即时复检

### Decision

在 `ToolExecutor.execute(String sessionId, ToolCallRequest call)` 中固化不可调换的 **6 步管道顺序**：

```text
(1) 021 基础授权校验 (ToolAuthorizationService.authorizeExecution)
        │ DENY -> 写 tool_invocations(execution_mode=DENIED)，零副作用返回
        ▼ ALLOW
(2) 022 所需审批校验 (InteractionService，仅当工具/策略需要审批)
        │ 未批准/拒绝/取消/超时 -> 写 tool_invocations(execution_mode=DENIED/SKIPPED)，零副作用返回
        │ （不触发 PRE_TOOL Hook）
        ▼ APPROVED（携带锁定的 approvalId + targetVersionFingerprint）
(3) PRE_TOOL Hooks (LifecycleHookEngine.evaluatePreTool)
        │ 逐条按 (priority, createdAt, hookId) 限时执行：
        │   - decision == DENY              -> fail-closed 阻断
        │   - 抛出异常 / Timeout / Interrupted -> fail-closed 阻断
        │   - decision == null / 不可识别     -> fail-closed 阻断
        │ 均记录 hook_executions + tool_invocations(execution_mode=DENIED)，零副作用返回
        ▼ 全部规则显式返回 ALLOW（仅表示无异议，绝不赋予任何新权限）
(4) 执行前即时复检（Immediate Pre-Execution Re-Check）
        │ 4a. 重跑 021 实时授权：authorizeExecution(profile, liveGrant, toolName)
        │     （捕获 PRE_TOOL 暂停期间的撤权或工具禁用）
        │ 4b. 若经 022 审批：重算实时目标与配置版本指纹，与已批准版本比对；
        │     若目标或版本已变更 -> 原审批失效，触发重审或明确拒绝（零执行）
        │ 4c. 检查 CancellationToken.isCancelled()
        │ 4d. 工具入口首行继续执行 WhitelistSandbox.enforce(...)（读最新策略快照）
        ▼ 全部通过
(5) 实际工具执行 (SableTool.execute) → 写 tool_invocations(execution_mode=REAL) → 发布 TOOL_FINISHED(eventId)
        │
        ▼
(6) POST_TOOL Hooks (LifecycleHookEngine.dispatchPostTool，携带同一 eventId 与实际结果摘要)
```

**关键安全不变量**：
- **Fail-closed 全覆盖**：`PRE_TOOL` 处理器若返回 `null`、`HookDecision` 以外的异常态、抛 `RuntimeException`、`TimeoutException` 或被取消，统一收敛为拒绝原因 `[DENIED:HOOK_PRE_TOOL:<status>:<hookName>] ...`，写入 `hook_executions` 与 `tool_invocations(execution_mode=DENIED)`，真实工具执行计数严格为 `0`。
- **对账可追溯**：步骤 4a（撤权）写 `[DENIED:TOOL_REVOKED]`、步骤 4b（目标/版本变化）写 `[DENIED:APPROVAL_TARGET_CHANGED]`（或由 022 挂起重新审批，旧批准失效且本次零执行），`tool_invocations` 与 `hook_executions` 通过同一 `run_id` + `tool_call_id` 完整对账（直证 TC-029-02）。
- **零 `synchronized` 阻塞**：`PRE_TOOL` Hook 执行与等待均不在任何 `synchronized` 块内，且 `ToolExecutor` 不持有任何全局锁，确保门闩暂停或并行只读调用（021）在 JDK 21 虚拟线程下不钉住载体线程。

### Rationale

- 直接满足 FR-002、FR-003、SC-001、TC-029-01 与 TC-029-02：把「审批时到实际执行前」这一时间窗（包括被 `PRE_TOOL` Hook 拉长的窗口）内的撤权与目标漂移彻底封死。
- 复用 `ToolExecutor` 作为唯一收敛处，确保无论来自串行 ReAct、021 `ParallelToolDispatcher` 还是 022 恢复路径，都绝无绕过可能。

### Alternatives Considered

- **在 `PRE_TOOL` 之前不做 021 授权，只靠执行前校验**：被拒绝。违反 FR-003「基础权限及适用审批先行」，也会让未授权调用把参数泄露给前置 Hook 或产生伪造 Hook 审计。
- **信任步骤 1/2 的结果，前置 Hook 通过后直接执行工具**：被拒绝。无法防御 Hook 暂停或长耗时期间发生的撤权、白名单移除或渠道目标变更（直接挂 TC-029-02）。

---

## D-04: `POST_TOOL` 与 `RUN_END` 隔离、有界并发与唯一终态保障

### Decision

1. **有界虚拟线程执行器（零第二 `TaskDecorator`）**：
   - `DefaultLifecycleHookEngine` 内部持有独立的虚拟线程执行器（`Executors.newVirtualThreadPerTaskExecutor()`）与有界信号量 `Semaphore(sableos.hooks.max-concurrent-post-hooks)`（默认 `8`），绝不向 Spring 容器注册新的 `TaskDecorator` bean。
   - 提交每个 Hook 任务前，调用 `RuntimeContextSnapshot.capture()` 捕获 5 个线程上下文（`TraceContext` / `ProfileContext` / `ToolExecutionContext` / `PrincipalContext` / `RunContext`），在虚拟线程内通过 `try (RuntimeContextSnapshot.Scope scope = snapshot.openInCurrentThread())` 安装并在 `finally` 精确恢复原线程状态。
2. **单 Hook 超时隔离与兄弟独立性**：
   - 对同一次 `POST_TOOL` 或 `RUN_END` 事件命中的全部规则，引擎在调用线程为每条规则派发受单规则限时 `min(rule.timeoutMs, maxPostHookTimeoutMs)` 约束的独立子任务，每个子任务各自 `try/catch` 捕获全部异常与 `TimeoutException`（超时触发 `future.cancel(true)` 中断子任务并记录 `status=TIMEOUT`）。
   - **兄弟不互阻**：规则 1 超时绝不取消或阻塞规则 2（健康处理）；并行限时等待全部命中规则收敛（单事件总等待上限 `<= max(命中规则有效 timeoutMs) + 宽限缓冲`，且单批绝不无限阻塞，保证 TC-029-03 既能确定性观察到健康兄弟完成，又能及时记录超时失败而不卡死其他运行）。
   - 若并发信号量饱和（极端高压下在等待配额超过 `sableos.hooks.dispatch-acquire-timeout-ms`，默认 `500ms`），该后置 Hook 直接记 `status=FAILED, reason="Hook 并发配额耗尽，跳过执行"`，绝不无限阻塞业务运行线程。
3. **不篡改原结果与 018 唯一终态**：
   - `POST_TOOL` 在 `ToolExecutor` 完成工具执行、`tool_invocations` 落库和 `TOOL_FINISHED` 事件发布之后触发，且整个 `dispatchPostTool` 外层包裹不可逃逸异常保护，返回值被忽略——`ToolExecutor` 返回给 `ReActLoop` / `Session` 的 `ToolResult` 恒为原始真实结果。
   - `RUN_END` 仅在 `RunCoordinator` 执行 `runStore.transitionToTerminal(...)` **返回 `true`**（赢得唯一终态 CAS）并发布唯一 `RUN_TERMINAL` 事件**之后**触发；`dispatchRunEnd` 无法写回 `runs` 表，也不向 `RunEventSink` 再发布任何 `RUN_TERMINAL` 事件——每次运行严格保持**唯一真实终态**。

### Rationale

- 满足 FR-004、FR-005、SC-002 与 TC-029-03：后置超时或崩溃完全限制在 `hook_executions` 内，原工具结果与运行终态 100% 真实、唯一且可对账。
- 使用「同批每条规则独立限时并发 + 有界收敛等待」而非「串行累加超时」或「纯火后不管（fire-and-forget）」，既防止规则 1 超时拖慢或阻断规则 2，又保证测试和运维在运行返回/查询时可确定性观测到当次事件已收敛的 Hook 审计结果，无竞态丢失。

### Alternatives Considered

- **纯异步 fire-and-forget 不做有界汇聚**：被拒绝。在进程退出、SQLite 测试清理或紧接着调用 `GET /api/v1/runs/{runId}/hooks` 时会出现不可控竞态，且无法稳定验证「健康处理完成、超时处理单独记录」。
- **使用 Spring `@Async` 线程池**：被拒绝。与现有业务异步池共享队列容易互相拖垮，且极易误引入第二个 `TaskDecorator` 破坏 `ObservabilityConfigTest` 红线。

---

## D-05: 稳定 `event_id` 与基于 `UNIQUE (hook_id, event_id)` 的原子去重

### Decision

1. **稳定 `event_id` 生成规则（跨审计、事件与重放完全一致）**：
   - `POST_TOOL`：直接复用 018 `TOOL_FINISHED` 的 `RunEvent.eventId()`；若当前为非流式无事件槽路径，生成确定性键 `post_tool:<runId>:<toolCallId>`（同步写入本次 `HookContext.eventId()`）。
   - `RUN_END`：直接复用 018 `RUN_TERMINAL` 的 `RunEvent.eventId()`；若无事件槽路径，使用确定性键 `run_end:<runId>`。
   - `PRE_TOOL`：使用确定性键 `pre_tool:<runId>:<toolCallId>`（如未关联 `runId` 的遗留单测调用则退化为 `pre_tool:<sessionId>:<toolCallId>`）。
2. **原子占坑 + 短事务更新（Claim-Then-Update）去重协议**：
   - `hook_executions` 表在 SQLite 与 PostgreSQL 上均定义唯一约束 `UNIQUE (hook_id, event_id)`。
   - `DefaultLifecycleHookEngine` 在执行任何 `POST_TOOL` / `RUN_END` 规则处理器**之前**，先调用 `HookExecutionAuditor.tryClaim(...)` 在独立短事务中向 `hook_executions` 插入一条 `status='RUNNING'` 记录：
     - 若插入成功：获得该 `(hook_id, event_id)` 的唯一执行权，释放数据库事务后再执行 Hook 动作（避免 SQLite 在 HTTP/门闩等待期间长持写锁），完成后在第二个短事务中调用 `HookExecutionAuditor.complete(...)` 更新最终 `status` / `reason` / `duration_ms` / `finished_at`。
     - 若触发唯一约束冲突（`DataIntegrityViolationException`）：说明同一 `(hook_id, event_id)` 已被执行过或正在执行，引擎**直接跳过处理器执行（真实副作用计数严格为 0）**，返回 `HookExecutionResult.deduplicated(...)`，并保持首条权威审计记录不变。
   - 对于 `PRE_TOOL`：同一次 `(runId, toolCallId)` 正常只求值一次；若因外部重试以相同 `eventId` 重放 `evaluatePreTool`，可按已落库决定复核或拒绝（注意：022 重审生成新 `toolCallId` 或新调用轮次时自然拥有新 `eventId`，不会与旧调用碰撞）。

### Rationale

- SQLite `transaction_mode=IMMEDIATE` 下，把数据库写操作拆分为「毫秒级占坑事务」+「毫秒级收尾更新事务」，既彻底避免持 DB 事务等待网络/门闩造成的 `SQLITE_BUSY`，又利用数据库唯一约束提供跨线程、跨重放、跨进程重启的强去重保证（直证 TC-029-04）。

### Alternatives Considered

- **仅在内存使用 `ConcurrentHashMap<String, Boolean>` 去重**：被拒绝。进程重启或无界增长会带来内存泄漏与去重失效；且无法在 `hook_executions` 表层面提供数据完整性保证。
- **执行完动作再插入审计表**：被拒绝。并发重放同一 `event_id` 时两个线程会同时穿透并向外部接收端发送两次通知，无法满足「至多一次去重」。

---

## D-06: 输入投影、`SensitiveDataSanitizer` 脱敏与日志卫生

### Decision

1. **最小可见投影（`HookContextProjector`）**：
   - Hook 处理器**永不接触**原始 `Session`、原始 `Profile`（含模型/API 配置）、原始工具 `JsonNode` 全量对象或原始 `ToolResult.content()`。
   - 仅构造不可变摘要记录 `HookContext`：
     - **公共标识**：`eventId`、`hookPoint`、`runId`、`sessionId`、`traceId`、`profileName`、`runMode`、`timestamp`；
     - **工具调用标识（`PRE_TOOL` / `POST_TOOL`）**：`toolCallId`、`toolName`、`sideEffectClass`；
     - **`PRE_TOOL` 参数投影**：
       - 首先剥离所有**不可见/敏感键**：以 `_` 或 `__` 开头的内部键，以及名称（不区分大小写）包含 `secret`、`token`、`password`、`passwd`、`pwd`、`apikey`、`api_key`、`authorization`、`auth`、`cookie`、`credential`、`private_key`、`access_key`、`bearer` 的键；
       - 再按该规则显式配置的 `allowedInputFields` 白名单进行二次过滤（**缺省空列表 = 仅暴露非敏感顶层键名 `argumentKeys` 与截断安全预览，不暴露任何具体参数值映射**）；
       - 保留下来的字符串值全部经 `SensitiveDataSanitizer.sanitize(val)` 脱敏（匹配已配置密钥字面量及常见凭据模式 `sk-*` / `Bearer *` / `ghp_*` / `AKIA*` / `xoxb-*` / `password=*` 等，替换为 `[REDACTED]`），再做 CRLF 规整与长度截断（单字段 ≤ `512` 字符，总预览 ≤ `sableos.hooks.max-input-preview-chars` 默认 `240` 字符）。
     - **`POST_TOOL` 结果投影**：仅传递 `toolSuccess`、`toolDurationMs`、`toolExecutionMode`、`resultSummary`（复用 018 `SensitiveDataSanitizer.summarizeToolResult`，脱敏 + 规整空白 + 截断 ≤ `240` 字符）与脱敏后的 `errorSummary`。
     - **`RUN_END` 终态投影**：仅传递 `terminalStatus`、`terminalReason`、`errorSummary`（脱敏）、`partialOutputIncomplete`、`finishedAt`。
2. **CRLF 净化形态（findsecbugs 合规）**：
   - 所有写入日志、审计 `reason`、外发通知文本的字符串末步均经过 `value.replaceAll("[\r\n]", "_")`（严格保持 `String.replaceAll` 字面量形态，满足 `AGENTS.md §5.3` 与 SpotBugs/FindSecBugs CRLF 规则）。
3. **审计自证留痕**：
   - `hook_executions.input_summary_json` 保存实际传递给该 Hook 的已净化 `HookContext` 摘要 JSON，确保审计表自身同样零凭据泄露且可供 TC-029-04 机器断言。

### Rationale

- 满足 FR-006、SC-002 与 TC-029-04（「工具参数和结果中植入假凭据、不可见字段和换行……只包含安全摘要及必要标识，假凭据未出现」）。
- 复用 018 `SensitiveDataSanitizer`，全系统脱敏模式与已配置密钥集合保持单一真相源。

### Alternatives Considered

- **把原始参数 JSON 传给 Hook，仅在写日志时脱敏**：被拒绝。外发通知 Hook 或 `RULE_VALIDATE` 拒绝原因会把原始密钥泄露到外部接收端或审计表，直接违反 FR-006 与 SC-002。

---

## D-07: 管理 API 鉴权、5 字段信封与配置热生效

### Decision

1. **统一接入 018 可信身份与对象授权**：
   - `GET/POST/PUT/DELETE /api/v1/hooks` 与 `/api/v1/hooks/{hookId}` 属于全局部署规则管理接口：调用 `AccessAuthorizer.requireAuthenticated(principal)`（未认证 → `401`），并校验 `principal.isAdmin()`（非管理员 → `403`）。
   - `GET /api/v1/runs/{runId}/hooks` 属于运行审计读接口：调用 `AccessAuthorizer.requireAuthenticated(principal)`（`401`），加载 `RunRecord`（不存在 → `404`），再调用 `AccessAuthorizer.requireRunAccess(principal, run, RunAction.READ)`（归属者或管理员放行，其他用户 → `403`）。
2. **严格 5 字段 `ApiResponse` 信封**：
   - 全部成功与错误响应（含 `400` / `401` / `403` / `404` / `409` / `500`）均返回固定 5 字段 `ApiResponse`（`code` / `message` / `data` / `timestamp` / `traceId`，不加 `@JsonInclude(NON_NULL)`）。
3. **无重启热生效与超时硬封顶**：
   - 规则 CRUD 写库提交后立即触发 `LifecycleHookEngine.reloadRules()` 原子替换内存快照，下一次工具调用或运行结束即刻生效。
   - 创建/更新规则时校验 `timeoutMs` 必须满足 `100 <= timeoutMs <= maxTimeoutFor(hookPoint)`（`PRE_TOOL` 上限默认 `10000ms`，`POST_TOOL`/`RUN_END` 上限默认 `15000ms`），超界直接 `400` 拒绝；同时引擎执行期仍以 `Math.min(rule.timeoutMs(), globalCap)` 做二次硬封顶，防止库记录被外部修改绕过上限。

### Rationale

- 对齐 018 鉴权模型与 `AGENTS.md §5.3` 信封契约；确保运维调整 Hook 规则无需重启服务，同时规则超时始终有界。

### Alternatives Considered

- **沿用旧接口无认证模式（仅依赖反代）**：被拒绝。018 起所有新增端点强制走 `AuthenticationResolver` + `AccessAuthorizer`，Hook 规则直接影响工具阻断与外发通知，必须强制管理员鉴权。

---

## D-08: 030 试跑模式（`RunMode.PREFLIGHT`）外发约束与 `WhitelistSandbox` 协同

### Decision

1. **`RunMode.PREFLIGHT` 守卫（承接 029 Edge Case 3 与 030 FR-005）**：
   - `HookContext` 显式携带来自 `RunContext.current().mode()` 的 `RunMode`（缺省 `NORMAL`）。
   - 当 `runMode == RunMode.PREFLIGHT` 时：
     - `RULE_VALIDATE`：正常执行（只读策略校验，让试跑真实暴露前置阻断规则）；
     - `AUDIT_LOG`：正常执行（落 `hook_executions`，标注 `run_mode='PREFLIGHT'`、`execution_mode='REAL'`）；
     - `NOTIFY_CHANNEL`：**严禁向任何正式外部渠道发起真实 HTTP 请求**。由配置 `sableos.hooks.preflight-outbound-mode`（默认 `SIMULATE`，可选 `SKIP`）决定行为：
       - `SIMULATE`：不调用 `NotifyChannelAdapter.send`，但解析目标渠道名称与净化摘要，记录 `hook_executions`（`status='SIMULATED'`、`execution_mode='SIMULATED'`、`reason="PREFLIGHT 模式已模拟外发：channel=<name>"`）；
       - `SKIP`：不调用外发，记录 `hook_executions`（`status='SKIPPED'`、`execution_mode='SKIPPED'`、`reason="PREFLIGHT 模式已跳过外发：channel=<name>"`）。
   - 上述记录均通过 `run_id` 与 030 试跑运行关联，030 报告可直接查询 `GET /api/v1/runs/{runId}/hooks`（或 `HookExecutionAuditor.findByRunId`）展示每条外发 Hook 的模拟/跳过状态。
2. **`NORMAL` 模式下的沙箱强校验**：
   - `SandboxCheckedHookNotifyDispatcher`（位于 `sableos-tool`）每次执行现查 `NotifyChannelStore.find(channelName)`（不缓存旧 URL，渠道变更立即生效），先调用 `sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, target.url()))`，通过后再调用 `adapter.send(target, sanitizedMessage)`。
   - 若抛出 `SandboxViolationException`，`NotifyChannelHookHandler` 捕获并记录 `status='SANDBOX_DENIED'`，真实 HTTP 请求计数为 `0`，且作为后置 Hook 不破坏原工具结果与运行终态。

### Rationale

- 完整打通 029 与 030 的试跑契约，确保「正式渠道零投递 + 试跑报告可核查每条 Hook 的模拟/跳过状态」，同时保证正常模式下外发 Hook 绝不成为绕过 `WhitelistSandbox`（包括禁用 30x 自动重定向的 `RestClient`）的旁路。

### Alternatives Considered

- **在 `PREFLIGHT` 模式下直接禁用整个 Hook 引擎**：被拒绝。会导致试跑无法发现 `PRE_TOOL` 阻断规则，也无法在试跑报告中明确呈现外发 Hook 的模拟/跳过留痕（违反 030 FR-005 与 029 Edge Case 3）。
