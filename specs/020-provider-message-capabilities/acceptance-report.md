# 验收报告：020 模型接入、消息表达与用量增强

**路线图**：03 · 020 模型接入、消息表达与用量增强  
**规格**：`specs/020-provider-message-capabilities/`  
**分支**：`020-provider-message-capabilities`  
**日期**：2026-12-03  
**环境**：OpenJDK 21.0.3（Java HotSpot 21.0.3+7-LTS-152），Apache Maven 3.9.8，Windows 10 Pro  
**提交**：见本文件末尾「提交」一节（验收材料与实现在同一 PR）。

## H0 开工与依赖

019 上下文预算（PR #28，`cf30717`）已在 main 落地。本项没有重做 019：`PromptBuilder.buildWithBudget` 的预算 / 引用 / 摘要语义保持不变，只在同一组装结果上追加结构化消息输出。

交付范围：

- **US1（P1）**：原生多角色消息与工具配对（`ChatMessage`）、`PromptBuilder` 结构化输出与旧会话无伪造降级、`ReActLoop` 回填 `call.id()`、Spring AI 消息映射、mock 双模式。
- **US2（P2）**：`ModelCapability` / `ModelCapabilityRegistry` 三层解析与前置门禁、`Usage` 缓存三态、`FinishReason` 归一化、Flyway **V10** 三列与审计落库、Web 400 映射。

`TC-020-04` 的新协议部分按规格条件适用：**本轮未纳入 Anthropic Messages / OpenAI Responses**，未新增任何第三方依赖；既有三类（`mock` / `openai` / `dashscope`）通过验收。

## H1 设计保真

对照 `spec.md`、`plan.md`、`research.md`、`data-model.md`、`contracts/`、`quickstart.md` 实现。已知偏差（均为计划过期、按代码实际修正）：

- **`chatStream` 签名**：`plan.md`/`contracts` 写 4 参 `Consumer<String>`，而 018 已落地为 5 参（`StreamDeltaConsumer` + `CancellationToken`）。实现沿用 5 参，不做回退；`ProviderService` 未改接口。
- **`LlmCallAuditor` 扩展**：计划写新增 `FinishReason` 重载；实际 018 已用 `LlmCallAuditEntry` record 扩展。实现同时补了 7 参 + `FinishReason` 的默认方法和 `LlmCallAuditEntry.finishReason()`（旧九参构造器保留），`JpaLlmCallAuditor` 两者都实现。
- **结构化消息的 content**：`ProviderRequest` 同时携带 `content`（拍平，供 019 估算与兼容回退）与 `messages`（结构化）。上游只按 `messages` 发送；`content` 不参与 wire 传输。
- **系统段承载**：`SYSTEM` 消息包含系统指令、核心记忆、摘要与当前任务边界；用户/助手/工具消息按历史原序。这样在不破坏 019「必需段永不裁剪」语义的前提下接入原生消息。
- **`ModelCapability` 保守兜底的 `supportsStreamingText`**：按契约取 `type == openai`。mock 类型的内置基线固定为 `false`（确认其本就整段交付）。

## H2 跨功能回归

`mvn -B -o clean verify` 全绿（默认排除 `@Tag("integration")`，本地按仓库约定跳过 OWASP）。模块实跑数：

| 模块 | Tests run | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- |
| sableos-core | 243 | 0 | 0 | 0 |
| sableos-provider | 40 | 0 | 0 | 0 |
| sableos-tool | 217 | 0 | 0 | 0 |
| sableos-storage | 83 | 0 | 0 | 0 |
| sableos-memory | 42 | 0 | 0 | 0 |
| sableos-channel-cli | 2 | 0 | 0 | 0 |
| sableos-web | 128 | 0 | 0 | 0 |
| sableos-cli | 10 | 0 | 0 | 0 |
| sableos-boot | 53 | 0 | 0 | 0 |

合计 818。重点回归：

- **019 工具配对与预算**：`PromptBuilderBudgetTest`、`PromptBuilderStructuredMessageTest`、`SessionSummarizerTest` 随 verify 全绿；`ContextBudgetIntegrationTest`（`@Tag("integration")`，默认排除）按 019 quickstart 另行手动跑，见 019 验收报告。
- **018 运行/流式**：`ReActLoopTest`、`ReactAssemblyTest`、`WebSmokeIT`（7，未标 integration）随 verify 全绿；`RunEventsIT`（`@Tag("integration")`）手动跑，见 018 验收报告。
- **017 会话**：`ExplicitNewSessionHttpTest`（7）。
- **mock 全链路**：`MockAgentE2ETest`、`MockProviderFlowTest`、`MultiAgentIsolationTest`、`ScheduledTaskE2ETest` 全绿（结构化消息下 mock 仍只执行一次 `save_memory`）。

## H3 依赖核实

没有新增第三方依赖。`Provider` 新增的 `models` 配置与 V10 迁移都只使用既有 Spring Boot / Spring Data JPA / Flyway。`javap` 核实的锁定版本 API 与 `research.md` 记录一致（`OpenAiApi.Usage.promptTokensDetails().cachedTokens()`、`DashScopeApiSpec.TokenUsage.promptTokenDetailed()` 的 `cachedTokens` / `cacheCreationInputTokens` / `cacheCreation().ephemeral_5m_input_tokens()`）。唯一新增的是 `sableos-provider/pom.xml` 的 `spotbugs-annotations`（`provided`，用于一处带理由的定点抑制），与 core 既有用法一致，不进入运行时。

## H4 全局不变量

- core 不依赖其他 `com.sableos.*` 模块；`ChatMessage` / `ModelCapability` / `FinishReason` / `Usage` 全部落在 `com.sableos.core.provider`，`ArchitectureTest` 通过。
- **工具执行权**：`ToolSchemaAdapter.TranslatingToolCallback.call()` 恒抛；`StructuredToolRoundTripTest` 断言 provider 层零执行。`ReActLoop` 仍是唯一调度入口。
- **显式 Provider 路由**：`ProviderChatModelFactory` 遍历 `sableos.providers` 显式构造，零类型扫描；`ConfiguredModelCapabilityRegistry` 只读清单。
- **审计 day one**：成功/失败两态都落 `llm_calls`；失败路径 `finish_reason=ERROR` 且原异常优先；成功路径 fail-open。
- **缓存三态不重复累计**：`prompt/completion/total` 保持原口径；`cache_read/write` 是分解列，对象、JSON、SQL 三处严格区分 `null` / `0` / 正数。
- **健康探测零模型调用**：`HttpProviderHealthProbe` 未改动。
- **虚拟线程与锁**：无新增 `synchronized`；能力注册表是只读快照。
- 日志 CRLF 净化与 5 字段信封不变；`ModelCapabilityViolationException` 消息不含密钥或用户输入。

## H5 实现质量

`mvn -B -o clean verify`：BUILD SUCCESS，九模块全绿。Spotless、P3C PMD、Checkstyle、SpotBugs + FindSecBugs 全部通过。OWASP 本地跳过，以 CI 为准。

本轮门禁修复记录：

| 关卡 | 问题 | 处理 |
| --- | --- | --- |
| Spring 配置绑定 | `Provider` 增加第二构造器后，`@ConfigurationProperties` 无法确定绑定构造器（`sableos.providers[0].name/type` unbound） | 在规范构造器上显式 `@ConstructorBinding` |
| PMD | `BuiltinModelCapabilities` 模型名前缀字面量、`FinishReasonNormalizer` 的 `"null"`、`streamOpenAi` 超 80 行、`appendWireMessages` 4 分支 switch | 提为命名常量；拆出 `streamHttpRequest`；switch 拆为 per-role 分支判断 |
| SpotBugs | `FinishReasonNormalizer.toLowerCase` 触发 `IMPROPER_UNICODE` | 改为逐字符 ASCII 小写 `asciiLower` |
| SpotBugs | `MockChatModel` 冗余 null 判断（`Prompt` / `ToolResponseMessage` / `UserMessage` 非空契约） | 删除冗余判断 |
| SpotBugs | `ProvidersProperties.Provider.models()` 暴露内部表示（EI_EXPOSE_REP） | 类级定点抑制 + 构造器折成 `LinkedHashMap` 副本，理由写进注解 |
| SpotBugs | `SpringAiProviderServiceImpl.finishReasonOf` 对 `getResult()` 冗余判空 | 改为单次非空分支 |

## H6 用例证据

| 用例 | 证据 | 适用说明 |
| --- | --- | --- |
| TC-020-01 | `StructuredToolRoundTripTest#structuredRoundTripKeepsRolesAndPairing`：本地 `HttpServer` 捕获二轮 wire JSON，断言 `system → user → assistant(tool_calls=[call_oa_1, call_oa_2]) → 两条 role="tool"`（`tool_call_id` 精确配对、`name` 正确），`tools` 翻译为 2 条且 provider 层零执行；审计两轮各 1 条（`TOOL_CALLS` / `STOP`）。`StructuredMessageMapperTest`：连续 `TOOL_RESULT` 合并、旧两参回退。`MockChatModelTest` + `MockProviderFlowTest`：mock 双模式仍只执行一次 `save_memory`。 | DashScope 的 wire 形态由 `SpringAiMessageMapper` 走 Spring AI 官方 `DashScopeChatModel` 序列化器覆盖（`research.md` H3 已 `javap` 核实同源），未另建 DashScope HTTP 桩。 |
| TC-020-02 | `PromptBuilderStructuredMessageTest`：完整配对产出原生消息；旧会话缺 `toolCallId` 时整组降级为兼容文本（`noneMatch TOOL_RESULT`、保留全部事实、原文不改）；结果数不足同样降级。`LegacySessionDeserializationTest`：旧 JSON 零迁移回读，`toolCallId == null`。`ModelCapabilityRegistryTest`：三层来源解析、部分覆写、不支持模型带工具请求 → `ModelCapabilityViolationException` 且 `verifyNoInteractions(model)`；`GlobalExceptionHandlerTest#capabilityViolationMaps400`：HTTP 400、`code=400`、消息点名 `text-only` 与「原生工具调用」。 | 旧会话样本用与运行期一致的 mapper 反序列化（`JpaSessionManager.parseMessagesForTest`），未落整库。 |
| TC-020-03 | `LlmCallCacheUsageMigrationTest`：V10 已应用（`flyway_schema_history` 含 `10`、`pragma table_info` 含三列）；三态落库（600/150、0/0、null/null）且 `prompt=1000 / total=1200` 不重复累计；失败路径 `finish_reason=ERROR`、usage 全空。`StructuredToolRoundTripTest` 断言 OpenAI wire 的 `cached_tokens` 透传为 `cacheReadTokens=600`、`cacheWriteTokens=null`。`UsageAndMessageContractTest`：三态与旧三参构造器。`FinishReasonNormalizerTest`：方言归一。 | DashScope 的 `cache_creation_input_tokens` 路径由 `UsageExtractor` 单测覆盖（`javap` 核实字段存在）；未造真实 DashScope 回执。 |
| TC-020-04 | 条件未触发：本轮未纳入 Anthropic Messages / OpenAI Responses，`sableos-provider/pom.xml` 无新增协议依赖。既有三类验收：`ProviderChatModelFactoryTest`（显式映射 + 关闭自动工具执行）、`HttpProviderHealthProbeTest`（HEAD 探测、零模型调用）、`ProviderServiceTest`（成败审计）、`StructuredToolRoundTripTest`（工具往返）。`ProvidersPropertiesTest` 覆盖非法 `type` 启动即失败。 | 按 `contracts/provider-config-and-onboarding.md` §3.2 情形 1 记录。 |

## 条件与后续

- 结构化消息仅在 `hasStructuredMessages()` 时生效；任何未迁移调用方（如 `AgentLifecycleService.generate` 的单轮文本）保持 16 节行为。
- 旧会话降级是**只读**的：原 `sessions.messages_json` 永不重写，旧组仍按文本参与预算裁剪。
- `ModelCapability` 当前只用于前置校验与流式能力判定；019 的 `ContextBudgetPolicy` 仍按自己的配置解析窗口，020 没有强行替换其来源（`quickstart.md` 3.5 第 2 点建议的「供 019 预算消费」留作 020 已提供接口、由 031/后续接入统一能力注册表时收敛）。
- Anthropic / OpenAI Responses 的准入清单已文档化，未提前引入依赖。
- 本地没有跑 OWASP；CI 的 dependency-check job 仍是依赖 CVE 门禁。

## 提交

实现、测试、文档与本报告在同一 PR（分支 `020-provider-message-capabilities`），提交哈希以 PR 页面为准。
