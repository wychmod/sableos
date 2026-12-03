# Phase 0 Research & Decisions: 模型故障按原因恢复（032-provider-failure-recovery）

> 本文档记录 `032-provider-failure-recovery` 在进入接口与数据结构设计前解决的全部技术决策（`D-01`–`D-08`），逐条对齐 `spec.md`、`constitution.md` v1.0.1、`AGENTS.md` 第 5 节以及 018 / 019 / 020 / 022 既定契约。

## D-01 · 确定性故障分类器与协议映射边界

- **Decision**:
  - 在 `sableos-core` 定义中立接口 `ProviderErrorClassifier` 与不可变结果 `ClassifiedProviderFailure`，将所有模型失败或截断响应确定性映射为四类枚举 `FailureCategory`：
    1. `RATE_LIMIT`：明确的临时限流（HTTP `429` 且非账单/配额耗尽型错误、OpenAI `rate_limit_exceeded`、DashScope `Throttling` / `Throttling.RateQuota` / `Throttling.AllocationQuota` 等）。
    2. `CONTEXT_TOO_LONG`：明确的输入上下文超限（OpenAI `context_length_exceeded` / `string_above_max_length`、HTTP `413`、DashScope `InvalidParameter` 且消息明确命中上下文/token 超限信号等）。
    3. `OUTPUT_TRUNCATED`：响应正常返回但归一化 `FinishReason == LENGTH`（进一步由 `safeToContinue` 区分纯文本可续写 vs 含工具调用/残缺参数不可续写）。
    4. `UNRECOVERABLE`：除上述三类明确信号外的一切情况——包括 HTTP `401`/`403`（鉴权/权限）、`400`（参数/工具 Schema 错误）、`404`（模型或端点不存在）、`429` 但错误码为 `insufficient_quota`/`Arrearage`（欠费/永久配额用尽，等待无意义）、`500`/`502`/`503`/`504`（服务端错误或请求状态不可确认）、连接/读写超时与断流（无法确认服务端是否已受理执行）、`FinishReason.CONTENT_FILTER`/`ERROR`/`UNKNOWN` 以及任何未知/含糊错误。
  - 具体实现 `SpringAiProviderErrorClassifier` 位于 `sableos-provider`（依赖倒置，满足 `ArchitectureTest`），按已注册的显式协议类型（`openai` / `dashscope` / `mock`）精确提取 HTTP 状态码、响应头与错误体 JSON 字段；**严禁跨 Provider 自动切换**（遵守宪法原则 IV 与规格边界）。
- **Rationale**:
  - 规格 FR-001、Edge Cases 与 Assumptions 明确要求「区分临时限流、输入超长、输出截断与不可恢复故障」「未知错误、认证或权限错误及不可确认的请求状态退出恢复」「无法识别的错误采用明确失败」。
  - `insufficient_quota` 虽然部分兼容端点也返回 HTTP `429`，但本质上是账户欠费/额度耗尽而非瞬时限流，归为 `UNRECOVERABLE` 可避免白白消耗等待预算。
  - 将分类器实现放在 `sableos-provider` 使 `sableos-core` 对 `RestClientResponseException`、Spring AI 和 DashScope SDK 保持零依赖。
- **Alternatives considered**:
  - *在 `ProviderChatModelFactory` 开启 Spring `RetryTemplate` 自动重试*：否决。`RetryTemplate` 无法写入逐次独立 `llm_calls` 审计、无法感知 018 `CancellationToken` / `deadlineAt`、无法发布 `RECOVERY_STAGE` 事件、也无法针对 `CONTEXT_TOO_LONG` 调 019 重组上下文，且违背宪法原则 II/III。
  - *把 HTTP 5xx / 网络超时也归入可重试*：否决。5xx 与断连属于「不可确认的请求状态」，盲目重试既违背规格 Edge Case 约束，也可能放大上游雪崩与账单风险。
  - *仅凭异常 `message` 字符串模糊正则匹配*：否决。跨协议维护脆弱且易误判；必须优先看结构化 HTTP 状态码 + 上游错误体 `code`/`type` + `FinishReason`，仅对无专用错误码的网关（如 DashScope 复用 `InvalidParameter`）辅以严格受限的关键词组合。

## D-02 · 每模型步骤最多 1 次恢复预算与 018 / 022 时限衔接

- **Decision**:
  - **显式开启条件（Opt-in）**：配置键 `sableos.provider.recovery.enabled` 默认为 **`false`**；显式设为 `true` 时激活自动恢复，且 `sableos.provider.recovery.max-recoveries-per-step` 默认为 **`1`**（允许显式配置范围 `0..3`，`0` 等价于关闭）。支持按原因细粒度开关（`rate-limit.enabled`、`context-too-long.enabled`、`output-truncated.enabled`，顶层开启后三者默认 `true`）。
  - **单步跨原因共享计数器**：在 `ReActLoop` 的每一次模型步骤（一次 iteration）内，维护单一计数器 `recoveriesUsedInStep`（从 `0` 起）。即使同一模型步骤内连续出现不同原因（例如第 1 次尝试 `RATE_LIMIT` 恢复后，第 2 次尝试又触发 `CONTEXT_TOO_LONG` 或 `OUTPUT_TRUNCATED` 或再次 `RATE_LIMIT`），依然共享同一个 `recoveriesUsedInStep < maxRecoveriesPerStep` 预算上限；默认上限 `1` 下，第 2 次尝试失败即立刻耗尽并结束，**绝不发起第 3 次尝试**。
  - **与 018 活动执行预算共享、与 022 人工等待正交**：
    - 剩余时间严格按 `Duration.between(clock.instant(), runContext.deadlineAt())` 计算；
    - 018 的 `deadlineAt` 自 `acceptedAt` 固化，天然覆盖排队耗时与恢复等待耗时，且客户端 SSE 断开绝不重置 `deadlineAt`；
    - 当运行经 022 挂起（`WAITING_INPUT`）并恢复（`RUN_RESUMED`）后，022 已将新的活动段截止时刻 `segmentDeadlineAt` 写回 `RunContext.deadlineAt()`，因此 032 自动消费的是活动执行预算，与 022 独立的人工等待预算（`run_interactions.expires_at`）完全正交；
    - 在无 `RunContext` 的历史同步/CLI 路径（若显式启用了恢复），以步骤开始时刻 `clock.instant()` + `fallbackStepBudget`（默认 `60s`）作为局部截止时间，同样受统一时钟与剩余预算门禁约束。
- **Rationale**:
  - 默认 `enabled=false` 既严格满足 FR-001「受明确开启条件约束」与 TC-032-01（「启用恢复」）/ TC-032-02（「禁用恢复」组），又确保 001–031 全部既有回归测试零破坏。
  - 跨原因共享每步计数器直接满足 Edge Case 3（「数个恢复原因连续出现仍共享同一次运行预算和每步次数约束」）。
  - 复用 `RunContext.deadlineAt()` 避免了引入第二套并行计时器，消除 018/022/032 之间的时限口径漂移。
- **Alternatives considered**:
  - *每种故障原因各自允许 1 次恢复（最多 3 次）*：否决。直接违背 FR-001「默认每个受影响模型步骤至多发起一次自动恢复尝试」与 Edge Case 3。
  - *恢复等待暂停 018 执行计时*：否决。直接违背规格范围边界（「普通流式运行的剩余时间按受理时间和原截止时间计算，包含排队、恢复等待，订阅断开不重置」）。

## D-03 · 可取消限流等待、`Retry-After` 安全解析与虚拟线程无钉锁实现

- **Decision**:
  - **上游等待提示解析优先级**：
    1. HTTP `Retry-After` 响应头：支持非负整数/小数秒（向上取整到毫秒，如 `"2"` → `2000ms`）以及 RFC 1123 HTTP-date（`DateTimeFormatter.RFC_1123_DATE_TIME` 相对注入 `Clock.instant()` 计算差值，过去时刻钳位为 `0ms`）；
    2. OpenAI 兼容限流重置头：`x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens`（安全定界解析 `ms`/`s`/`m` 复合时长，拒绝异常超长字符串与非法格式）；
    3. 若上述均缺失或格式不可解析，判定为「缺失等待提示」，按 `sableos.provider.recovery.rate-limit.missing-hint-strategy` 执行：
       - `BOUNDED_WAIT`（默认）：采用 `defaultWaitMs`（默认 `1000ms`）；
       - `FAIL_FAST`：直接终止恢复（`0` 等待、`0` 追加调用）。
  - **等待前置预算校验（零浪费原则）**：
    - 计划等待时长 `plannedWait` 必须同时满足：
      1. `plannedWait <= policy.rateLimit().maxWait()`（默认 `10s`，防止上游返回如 `Retry-After: 3600` 长时间占住会话锁）；
      2. `remainingBudget.minus(plannedWait).compareTo(policy.minRemainingBudget()) >= 0`（默认 `minRemainingBudget = 500ms`，确保等待结束后仍有起码的余量发完第二次请求）。
    - 任一不满足，**立即拒绝等待并结束恢复**（`wait = 0ms`，`extra LLM calls = 0`，原因码 `WAIT_EXCEEDS_BUDGET` 或 `WAIT_EXCEEDS_MAX_CAP`）。
  - **JDK 21 虚拟线程安全等待器（`RecoverySleeper`）**：
    - 生产实现 `InterruptibleRecoverySleeper` 使用 `ReentrantLock` + `Condition.awaitNanos(...)` 循环等待至目标截止点，并在等待前向 `CancellationToken.onCancel(...)` 注册唤醒回调（`finally` 注销），**全程不使用 `synchronized`**（遵守 AGENTS §5.2，防止 JDK 21 虚拟线程载体钉住）。
    - 一旦收到取消信号或唤醒后发现 `token.isCancelled()` / `!clock.instant().isBefore(deadlineAt)`，立即中止，**绝不发起追加模型请求**（满足 TC-032-02「等待中取消」组 0 追加调用）。
    - 测试可注入确定性 `RecoverySleeper` 直接推进 `MutableClock`（或在等待中途触发取消），使 `TC-032-01`（2 秒等待）与 `TC-032-02` 在毫秒级确定性完成，无 flaky 风险。
- **Rationale**:
  - 将等待能力抽象为 1 个方法的 `RecoverySleeper` SPI，既彻底消除了虚拟线程 `synchronized` 钉住隐患，又解耦了真实墙钟等待与测试时钟推进。
  - 在进入等待前就判定 `plannedWait` 是否超过剩余预算，避免「白等 5 秒直到超时才发现没时间重试」的资源浪费。
- **Alternatives considered**:
  - *直接使用 `Thread.sleep(plannedWait)`*：否决。一方面无法在 `CancellationToken.cancel()` 未调用 `Thread.interrupt()` 时即时唤醒，另一方面难以与可控测试时钟配合导致测试慢且不稳定。
  - *超过剩余预算时把等待时间截断到剩余预算的一半强行重试*：否决。违背上游限流提示且直接违背规格 US1 验收场景 2 与 `TC-032-02`（「限流等待超过剩余预算……无追加调用」）。

## D-04 · `CONTEXT_TOO_LONG` 复用 019 预算引擎与零重复发送超限输入

- **Decision**:
  - 当第 1 次尝试返回 `FailureCategory.CONTEXT_TOO_LONG` 且步骤恢复预算可用时，协调器不自造第二套裁剪逻辑，而是构造一份**激进预算覆写策略** `aggressivePolicy` 并再次调用 019 的 `PromptBuilder.buildWithBudget(session, profile, aggressivePolicy)`：
    - **窗口收缩**：目标有效输入上限设为 `min(upstreamReportedContextWindow, (int) Math.floor(previousAttemptInputTokens * policy.contextTooLong().shrinkRatio()))`（默认 `shrinkRatio = 0.75`，且不低于最小合理下限）；若上游未返回具体上限，严格基于上一次实际发出的估算输入量按比例收缩，确保新窗口**严格小于**刚刚失败的输入规模；
    - **激进工具结果引用化**：将 `perToolResultMaxTokens` 收紧至原值一半（下限 `128`）、`perToolResultMaxShare` 收紧至 `0.20`，使历史大块工具结果通过 019 `ToolResultRefStore` 转为受控片段+引用 ID，保留原始结果完整可回查；
    - **有界会话摘要**：当 `policy.contextTooLong().allowSummary() == true` 且 019 `SessionSummarizer` 已装配时，将 `summaryEnabled = true`、`minUnitsToSummarize = 2`、`keepRecentUnits = 1` 交给 `PromptBuilder` 执行一次版本化摘要。摘要调用经 `ProviderAttemptContext.open(1, RecoveryAction.SUMMARY_COMPRESSION)` 走既有 `ProviderService.chat(...)`，独立记入本 `runId` 的 `llm_calls`，且严格遵循 019 不变量——**绝不写入长期记忆、保留当前任务目标与完整 `ASSISTANT(toolCalls) + TOOL_RESULT(toolCallId)` 原子单元配对**。
  - **两道防重发闸门（保证重复发送超限输入次数严格 = 0）**：
    1. 若 `PromptBuilder.buildWithBudget(...)` 判定必需内容（`systemPrompt + coreMemory + toolSchemas + currentTask + framing + reservedOutput`）已超过目标窗口并抛出 `BudgetExceededException`，协调器立即发 `RECOVERY_STAGE(ABORTED, MANDATORY_CONTENT_EXCEEDS_BUDGET)` 并向上抛出，**发起 0 次追加模型请求**；
    2. 即使 `buildWithBudget` 返回了结果，协调器仍强制核验 `recoveredBuild.rawHeuristicPromptTokens() < failedBuild.rawHeuristicPromptTokens()` 且 `recoveredBuild` 序列化体量严格变小；若未能实质缩小（例如历史已空、全部为必需内容且本地估算恰好偏低），同样立即终止并报告 `CONTEXT_BUDGET_EXCEEDED`，**严禁把等价或更大的超限输入再发一次**。
- **Rationale**:
  - 100% 复用 019 已定稿的 `PromptBuilder.buildWithBudget(session, profile, overridePolicy)`、原子轮次配对保护与 `SessionSummaryStore`，消除双套上下文裁剪实现造成的语义漂移。
  - 双重闸门直接保证 `TC-032-03` 的两个刚性判据：「可恢复组保留任务与工具配对且回到窗口内」「必需组报告预算不足，重复发送超限输入次数为零」。
- **Alternatives considered**:
  - *在 `ProviderRecoveryCoordinator` 内直接截断 `ProviderRequest.messages()` 头部消息*：否决。容易劈裂 `ASSISTANT(toolCalls)` 与 `TOOL_RESULT` 配对、误删系统提示或核心记忆，且绕开了 019 的 `ToolResultRef` 与版本化摘要审计。
  - *裁剪系统提示词或核心记忆（`MEMORY.md`）来腾空间*：否决。直接违反 019 契约「必需输入（system/coreMemory/toolSchemas/currentTask）永不静默截断」与 FR-003「必需内容仍无法容纳时结束并报告预算不足」。

## D-05 · `OUTPUT_TRUNCATED`（`FinishReason.LENGTH`）安全续写、流式去重与残缺工具拦截

- **Decision**:
  - **工具调用完整性强拦截（零容忍原则）**：
    - 在 `sableos-provider` 引入 `ToolCallCompletenessValidator`，对每个 `ToolCallRequest` 校验：`name` 非空白，且 `argumentsJson` 经 Jackson `ObjectMapper` 严格解析为完整合法的 JSON Object（允许空对象 `{}`，但拒绝截断 JSON、非法语法、未闭合引号/括号或非对象根节点）。
    - **双条件拦截**：只要响应满足 `finishReason == FinishReason.LENGTH` 且（`!toolCalls.isEmpty()` **或** 流式聚合期间观测到任何 `tool_calls` 分片），**或者** 任意 `ToolCallRequest` 未通过 `ToolCallCompletenessValidator` 校验：
      - 标记为 `FailureCategory.OUTPUT_TRUNCATED` 且 `safeToContinue = false`（`reasonCode = INCOMPLETE_TOOL_CALL`）；
      - 本次尝试落库 `llm_calls(success=false, finish_reason=LENGTH, failure_category=OUTPUT_TRUNCATED, recovery_action=NONE)`；
      - **绝不发起续写**，**绝不将残缺工具调用返回给 `ReActLoop` / `ToolExecutor`**（残缺工具调用执行数严格为 **0**），**绝不把该残缺助手轮写入 `Session`**；
      - 向上以 `ProviderRecoveryAbortException(OUTPUT_TRUNCATED, INCOMPLETE_TOOL_CALL)` 收敛为唯一 `RUN_TERMINAL(FAILED)`，若截断前已流式推送过文本则自动标记 `partialOutputIncomplete = true`。
  - **纯文本安全续写条件（全部满足方可触发）**：
    1. 恢复已开启且 `recoveriesUsedInStep < maxRecoveriesPerStep`；
    2. `finishReason == FinishReason.LENGTH`，`response.toolCalls().isEmpty()`，流中无工具分片，且 `response.content()` 非空白（确有完整可续写的正文前缀 `P`）；
    3. 未收到取消且剩余活动预算 `>= policy.minRemainingBudget()`；
    4. 续写请求经 019 `TokenEstimator` 快速核验仍位于模型窗口内（不因追加前缀 `P` 与续写指令本身导致新的超窗）。
  - **步骤内续写构造与流式增量去重（`ContinuationDeltaDeduplicator`）**：
    - 续写请求基于第 1 次尝试的 `ProviderRequest` 临时派生（**不提前修改 `Session`**）：结构化模式下追加 `[ChatMessage.assistant(P, List.of()), ChatMessage.user(CONTINUATION_PROMPT)]`（明确要求从上文末尾无缝继续、不要重复已输出文字、不要重复调用已执行工具）；旧纯文本模式下同样以受控分隔拼接。
    - 续写调用通过 `ContinuationDeltaDeduplicator(prefixText = P, maxOverlapChars, minOverlapChars)` 包装上游 `StreamDeltaConsumer`：
      - 仅在续写响应开头缓存至多 `min(P.length(), maxOverlapChars)`（默认 `128` 字符）用于比对 `P` 的尾部后缀与续写开头前缀的最长公共重叠；
      - 命中重叠（长度 `>= minOverlapChars`，默认 `4`，或当 `P.length() < minOverlapChars` 时精确命中完整 `P`）则剥离重复前缀，**仅将净新增片段 `C_net` 推送为 `TEXT_DELTA`**；
      - 未命中或超出重叠窗口后立即进入直通模式，保持实时流式低延迟；
      - 若第 2 次尝试最终正常完成（`STOP` 或带完整合法 `toolCalls` 的 `TOOL_CALLS`），协调器返回合并后的 `ProviderResponse(P + C_net, attempt2.toolCalls(), mergedUsage?, attempt2.finishReason())`（注意：`llm_calls` 中两次尝试各自记录自己的精确 `usage`，绝不把两次账混写到同一行）；
      - 若第 2 次尝试再次截断、失败或被取消，因 `P` 已推送至流，018 `RunContext.hasEmittedText() == true`，最终唯一的 `RUN_TERMINAL` 自动带 `partialOutputIncomplete = true`。
- **Rationale**:
  - 完整覆盖 FR-004、Edge Case 1（「已流式展示的文本不因重试重复展示。无法安全恢复正在展示的片段时，流式结果以未完成终态表达」）以及 `TC-032-04`。
  - 拒绝续写任何带工具调用的 `FinishReason.LENGTH` 响应，从根源杜绝「前半段 JSON 在尝试 1、后半段在尝试 2 拼接出错导致错误参数触发真实工具执行」的高危隐患。
- **Alternatives considered**:
  - *尝试把截断的 `argumentsJson` 塞进 prompt 让模型补全后半截 JSON 再拼接解析*：否决。极易产生字段错位、转义失真或执行未验证参数，违背 FR-004「残缺工具请求不可执行」。
  - *流式模式下先把第 1 次尝试全部缓存等看到 `FinishReason` 再推给前端*：否决。直接破坏 018 `TC-018-01`「真实协议增量实时交付」核心承诺。采用「先实时推 `P`，续写仅推净新增 `C_net`，不可恢复则标 `partialOutputIncomplete=true`」兼顾实时性与零重复。

## D-06 · 步骤级恢复作用域与已完成副作用零重放

- **Decision**:
  - 恢复完全内聚在 `ReActLoop` 单次迭代的模型调用步骤 `ProviderRecoveryCoordinator.executeModelStep(...)` 内部。
  - 在进入第 `i` 轮模型步骤时，第 `0 .. i-1` 轮产生的 `ASSISTANT(toolCalls)` 与 `TOOL_RESULT(toolCallId, result)` 已经安全写入 `Session` 并落库 `tool_invocations`。
  - 无论第 `i` 轮发生 `RATE_LIMIT` 重试、`CONTEXT_TOO_LONG` 压缩重试还是 `OUTPUT_TRUNCATED` 续写或中止：
    - **绝不回滚或重放第 `0 .. i-1` 轮的任何工具调用**；
    - 压缩后的上下文依然基于 `Session` 中已记录的工具结果（或 019 引用片段/摘要）向模型呈现「这些通知/写入已经完成」的事实；
    - 第 `i` 轮未得到完整有效响应前，**绝不调用 `session.appendAssistantMessage(...)` 或 `toolExecutor.execute(...)`**。
- **Rationale**:
  - 直接锚定 FR-006、SC-002 与 `TC-032-04`（「前一轮已发通知、已写文件……残缺工具调用执行数为零，之前的通知、写入各恰好一次」）。
  - 同时与 022 挂起恢复语义自然兼容：022 恢复后的后续模型步骤同样走 `executeModelStep(...)`，不会重放已确认执行的审批动作。
- **Alternatives considered**:
  - *在 `AgentService` 外层捕获 `ProviderFailureException` 并重跑整个 `ReActLoop.run(...)`*：否决。会重新执行前一轮已经完成的 `notify` 与 `write_file`，直接违反 FR-006 与 SC-002。

## D-07 · 逐次尝试不可变审计（V8 + V10 + V19）与重启独立对账

- **Decision**:
  - Flyway **`V19__llm_calls_recovery.sql`** 在 `llm_calls` 表追加两个可空列：`failure_category` 与 `recovery_action`（SQLite `TEXT` / PostgreSQL `VARCHAR(32)`），与既有 V1、V8（`run_id`, `attempt_index`）、V10（`cache_read_tokens`, `cache_write_tokens`, `finish_reason`）完整正交。
  - **Append-Only 不可变写入原则**：每次对上游发起的物理模型请求在结束瞬间即写入一条不可变 `llm_calls` 行：
    - 初始尝试：`attempt_index = 1`，`recovery_action = 'NONE'`；若失败或截断则同时记录 `failure_category`（如 `'RATE_LIMIT'` / `'CONTEXT_TOO_LONG'` / `'OUTPUT_TRUNCATED'` / `'UNRECOVERABLE'`）；
    - 摘要压缩辅助尝试（019 `SessionSummarizer` 触发）：`attempt_index = 1`，`recovery_action = 'SUMMARY_COMPRESSION'`，挂在同一 `run_id` 下；
    - 恢复尝试：`attempt_index = 2`（一般为 `k + 1`），`recovery_action` 记为触发本次尝试的具体恢复动作（`'RETRY_AFTER_BACKOFF'` / `'COMPRESS_AND_RETRY'` / `'CONTINUE_TRUNCATED'`）；成功时 `failure_category = NULL`，再次失败时同步记录该次失败的 `failure_category`。
  - **零破坏上下文传递**：使用普通 `ThreadLocal` 的 `ProviderAttemptContext`（`try-with-resources` 打开与恢复，严禁 `InheritableThreadLocal`）在 `ProviderRecoveryCoordinator` 与 `SpringAiProviderServiceImpl` 之间传递 `(attemptIndex, recoveryAction)`，不改动 `ProviderService` 既有签名；审计查询统一通过 `RunAuditReader.readByRunId(runId)` 按 `WHERE run_id = :runId ORDER BY id ASC` 读取，确保重启后与同 `session_id`、同 `trace_id` 的历史运行严格隔离、绝不串账（TC-032-01）。
- **Rationale**:
  - 避免 `UPDATE llm_calls` 既保住了审计日志的不可篡改性，也消除了进程在第 1 次尝试后、恢复决定前崩溃时的半更新态。
  - 按 `run_id`（而非 `session_id` 或 `trace_id`）聚合对账，直接覆盖 `TC-032-01`「另有同会话同 traceId 的历史运行……重启后按当前 runId 查两条尝试审计和终态，无历史串账」。
- **Alternatives considered**:
  - *把多次尝试合并为一条 `llm_calls` 记录，只加一个 `retry_count` 列*：否决。直接违背 FR-005（「每次原尝试及恢复尝试持久关联实际 `runId`。尝试记录可彼此区分，含分类、时间和用量」）与 SC-001（「限流后成功用例包含两条调用审计」）。
  - *新建独立表 `llm_call_attempts` 取代 `llm_calls`*：否决。违背跨功能基线（V19 明确分配为 `ALTER TABLE llm_calls`）并割裂宪法原则 VI 既有 `llm_calls` 审计视图。

## D-08 · `RunEventType.RECOVERY_STAGE` 非终态进度事件与 018 唯一终态守恒

- **Decision**:
  - 激活 018 已预留的 `RunEventType.RECOVERY_STAGE`（`isTerminal() == false`），由 `ProviderRecoveryCoordinator` 通过当前 `RunContext.eventSink()` 发布：
    - 分类后计划等待 → `stage = "WAITING"`（附 `waitMs`、`remainingBudgetMs`、`failureCategory`、`recoveryAction`、`reasonCode`）；
    - 触发上下文压缩 → `stage = "COMPRESSING"`（附压缩前后估算 token、裁剪单元数、是否触发摘要）；
    - 触发纯文本续写 → `stage = "CONTINUING"`（附已保留前缀字符数与剩余预算）；
    - 恢复尝试成功 → `stage = "RECOVERED"`（标明已通过第 N 次尝试恢复，仍为非终态）；
    - 恢复被拒绝、取消或耗尽 → `stage = "ABORTED"`（附可读且脱敏的 `reasonCode` 与 `message`）。
  - 协调器**绝不直接发布 `RUN_TERMINAL`**；终态收敛权唯一归属 018 的 `RunCoordinator` 单终态条件 CAS（`COMPLETED` / `FAILED` / `TIMED_OUT` / `CANCELLED`），确保每条 `runId` 严格有且仅有 **1 条** `RUN_TERMINAL`。
  - 所有事件 `message` 字段均经 `SensitiveDataSanitizer.sanitize(...)` 脱敏与 CRLF 净化，不泄露上游响应体中的密钥、Bearer Token 或用户敏感原文。
- **Rationale**:
  - 复用 018 预留枚举使既有 SSE 协议与前端/客户端前向兼容机制零改动生效；同时满足 FR-005「成功恢复前的事件表达为阶段性状态，整次运行只生成一个最终终态」与 `TC-032-02` 的阶段事件验证要求。
- **Alternatives considered**:
  - *为每种恢复状态新增 4 个独立 `RunEventType`（`RECOVERY_WAITING` / `RECOVERY_COMPRESSING` / `RECOVERY_CONTINUING` / `RECOVERY_FAILED`）*：否决。018 契约与跨功能基线已冻结 `RunEventType` 8 元集合并专门预留了 `RECOVERY_STAGE`；使用 `payload.stage` 子字段表达阶段变化既符合基线又便于客户端统一渲染。
