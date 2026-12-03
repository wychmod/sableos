# Implementation Plan: 模型接入、消息表达与用量增强

**Branch**: `020-provider-message-capabilities` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/020-provider-message-capabilities/spec.md`

## Summary

把 SableOS 的模型适配层从「单条拍平 `UserMessage` + 三字段基础用量」升级为**结构化原生消息往返、显式模型能力注册与前置校验、缓存分解用量记账、跨协议 `FinishReason` 归一化**，并保持 100% 向后兼容既有 `Profile`、旧会话历史与既有三类 Provider（`mock`、`openai`、`dashscope`）：

1. **原生多角色消息与工具配对（FR-001 / FR-002 / FR-003）**：在 `com.sableos.core.provider` 引入中立的 `ChatMessage`（`SYSTEM` / `USER` / `ASSISTANT(toolCalls)` / `TOOL_RESULT(toolCallId, toolName)`），演进 `ProviderRequest` 与 `SessionMessage`（补齐可选 `toolCallId`，零库表迁移兼容旧 JSON）；`PromptBuilder` 在保留旧会话原文的同时校验配对完整性，对缺失配对字段的旧片段安全降级为兼容表达，**严禁伪造 call ID**；`sableos-provider` 将结构化消息映射为 Spring AI 原生 `SystemMessage` / `UserMessage` / `AssistantMessage(toolCalls)` / `ToolResponseMessage`，全程硬锁 `internalToolExecutionEnabled(false)` 与 `ToolSchemaAdapter.call()` 拒绝执行，工具调度权唯一留在 `ReActLoop` + `ToolExecutor`。
2. **模型能力注册与前置校验（FR-004）**：新增 `ModelCapability` 与 `ModelCapabilityRegistry`（core 契约 + provider 实现），按「显式配置 `sableos.providers[*].models.*` → 内置已知模型基线 → 保守兜底」三层解析上下文窗口、最大输出、文本增量、原生工具调用与缓存用量支持度，供 019 上下文预算、018 流式运行与首次调用前能力校验共同消费；所选模型不支持所需能力时在发往上游前抛出可诊断的 `ModelCapabilityViolationException`（上游调用次数为 0）。
3. **缓存用量记账与 `FinishReason` 归一化（FR-005）**：扩展 `Usage` 增加可空 `cacheReadTokens` / `cacheWriteTokens`，三态严格区分「正数实测值 / 明确零 `0` / 缺失 `null`（不可用）」，且 `promptTokens` / `completionTokens` / `totalTokens` 保持原口径、严禁重复相加；新增 `FinishReason` 枚举（服务 032 故障恢复）；通过 Flyway 双轨脚本 `V10__llm_calls_cache_usage.sql` 为 `llm_calls` 新增三列可空字段并同步 JPA 实体与 `LlmCallAuditor`。
4. **条件准入新协议（FR-006）**：先确保既有三类 Provider（`mock` / `openai` / `dashscope`）通过全套回归与验收（含 018 流式正文增量与 019 预算配对）；在 `sableos-provider` 内通过显式 `ProviderProtocolAdapter` 注册表预留协议扩展点，**不提前引入** Anthropic / OpenAI Responses 第三方依赖，仅在书面确认上游接入需求时按 `contracts/provider-config-and-onboarding.md` 准入门槛启用并跑通 `TC-020-04`。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受 PMD 6.55 `targetJdk=17` 限制，源码禁写 Java 18–21 语法（如 record pattern、pattern switch）；Java 17 `record`、`sealed` 与 `switch` 表达式允许使用。

**Primary Dependencies**:
- Spring Boot `3.5.16`（EOL 过渡期锁定，本规格不升级 Boot 4.x）
- Spring AI `1.1.8`（`spring-ai-openai` / `spring-ai-model`，**仅使用** Provider 抽象、协议转换、`@Tool` schema 生成）
- Spring AI Alibaba `1.1.2.4-security-fix`（`spring-ai-alibaba-starter-dashscope`，维持既有 RAG / OpenNLP / OkHttp 排除项与 `spring.ai.dashscope.enabled=false`）
- Spring Data JPA + Flyway（双轨迁移，本规格分配版本 **`V10`**）
- Jackson（既有 `ObjectMapper`，`FAIL_ON_UNKNOWN_PROPERTIES=false` 兼容旧 `SessionMessage` JSON）
- **无新增第三方 Maven 依赖**（新协议按条件触发后再经 H3 与 OWASP Dependency-Check 门禁引入）。

**Storage**:
- SQLite（默认）+ PostgreSQL（部署档），`ddl-auto=none`，表结构唯一权威为 Flyway 双轨迁移：
  - `sableos-storage/src/main/resources/db/migration/sqlite/V10__llm_calls_cache_usage.sql`
  - `sableos-storage/src/main/resources/db/migration/postgresql/V10__llm_calls_cache_usage.sql`
- 仅向 `llm_calls` 追加 3 个可空列（`cache_read_tokens`、`cache_write_tokens`、`finish_reason`），兼容 SQLite `ALTER TABLE` 限制与 V8（`run_id`、`attempt_index`）/ V9 迁移序列。
- `sessions.messages_json` 仅在 JSON 条目增加可选字段 `toolCallId`，**无需新增表结构变更**。

**Testing**: JUnit 5 + AssertJ + Mockito + 本地受控 HTTP 协议桩（JDK `com.sun.net.httpserver.HttpServer` 模拟 OpenAI 兼容与 DashScope 协议端点，验证真实 wire JSON 请求/响应与 SSE 增量）+ `@DataJpaTest` / `@SpringBootTest`（SQLite 临时库）。真实云端冒烟沿用 `@Tag("integration")`（`ProviderSmokeIT`）。

**Target Platform**: Linux / Windows / macOS 单机（单二进制 fat JAR + Java 21 虚拟线程）。

**Project Type**: 既有 9 模块 Maven 单体应用（不新增 Maven 模块）。

**Performance Goals**:
- 结构化消息映射、配对完整性校验、能力查询与 `Usage`/`FinishReason` 提取均为纯内存 O(N) 操作（微秒级），不增加额外网络往返。
- 健康探测保持单次 `HEAD`（连接 2s / 读取 3s），触发模型推理次数恒为 **0**。

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 不得依赖 `provider` / `storage` / `web` / `boot` 等任何其他 `com.sableos.*` 模块；`ChatMessage`、`Usage`、`FinishReason`、`ModelCapability`、`ModelCapabilityRegistry`、`ModelCapabilityViolationException`、`ProviderService`、`LlmCallAuditor` 全部位于 `com.sableos.core.provider`，**零 Spring AI 类型泄漏**。
- **Spring AI 只用一半（宪法 III）**：`internalToolExecutionEnabled(false)` 在默认 options 与每次请求的 `ChatOptions` 双重强制；`ToolSchemaAdapter` 回调 `call()` 恒抛 `IllegalStateException`。
- **Provider 显式映射（宪法 IV）**：继续由 `ProviderChatModelFactory` 遍历 `sableos.providers` 显式构造 `Map<String, ChatModel>`，不把 `ChatModel` 注册为 Spring Bean，不做 classpath 扫描。
- **虚拟线程与锁（AGENTS §5.2）**：Provider / 能力注册表均为只读不可变映射（无锁），任何 HTTP/JDBC 阻塞路径禁止进入 `synchronized`。
- **日志与响应卫生（AGENTS §5.3）**：所有可能含外部输入的日志参数继续使用 `String.replaceAll("[\r\n]", "_")` 净化；`ApiResponse` 保持 5 字段恒定形状。
- **单 `TaskDecorator` 与 JPA 归属**：不新增 `TaskDecorator` Bean；不新增 `@EnableJpaRepositories` / `@EntityScan`。

**Scale/Scope**: 覆盖 4 项验收用例（`TC-020-01` ~ `TC-020-04`，其中 `TC-020-04` 新增协议部分为条件适用），涉及 `sableos-core`、`sableos-provider`、`sableos-storage`、`sableos-web`、`sableos-boot` 五个既有模块，不新增 Maven 模块。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0（研究前）门禁核查

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 锁定 JDK 21 + Boot 3.5.16，不新增模块，遵守 PMD `targetJdk=17` 语法约束 |
| II. 自实现 ReAct | ✅ PASS | `ReActLoop` 仍由 `sableos-core` 完整掌控，仅补传 `call.id()` 至 `Session.appendToolResult` |
| III. Spring AI 只用一半 | ✅ PASS | 仅用 Spring AI 消息协议转换（`SystemMessage`/`UserMessage`/`AssistantMessage`/`ToolResponseMessage`）与 `ChatModel`；强制 `internalToolExecutionEnabled(false)` 且 `ToolSchemaAdapter.call()` 恒抛异常 |
| IV. Provider 显式映射 | ✅ PASS | `sableos.providers` 显式清单驱动 `ProviderChatModelFactory` 与 `ModelCapabilityRegistry`，零类型扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 不触碰 `sableos-tool` 模块结构，不改动 `AgentLoader` 归属 |
| VI. 审计 day one 落库 | ✅ PASS | `V10__llm_calls_cache_usage.sql` 将缓存读取/写入 token 与 `finish_reason` 直接落入 `llm_calls` 表，成败两态不变量不变 |
| VII. Sandbox 接口先行 | ✅ PASS | 工具执行仍走 `ToolExecutor` + `Sandbox`，Provider 层不执行任何本地或外部工具动作 |
| VIII. 范围收敛 | ✅ PASS | 费率/成本账单、自动降级/故障转移留待 032 及后续规格；新协议（Anthropic / OpenAI Responses）按条件启用，不提前拉入多余依赖 |
| IX. 每个 US 可演示 | ✅ PASS | US1（三类 Provider 原生工具往返 + 旧会话续接）与 US2（能力查询/拦截 + 缓存三态用量核对）均有独立自动验收夹具 |

### Phase 1（设计后）复核

| 原则 | 复核结果 | 设计落点验证 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 全部新增类型（`ChatMessage`、`ModelCapability`、`FinishReason` 等）采用 Java 17 兼容的 `record` / `enum`，零新模块，零新三方依赖 |
| II. 自实现 ReAct | ✅ PASS | `ReActLoop` 未引入任何 Spring AI Agent/Advisor；工具循环与最大轮数仍由 core 独占控制 |
| III. Spring AI 只用一半 | ✅ PASS | `SpringAiMessageMapper` 仅做消息 DTO 转换；`OpenAiChatOptions` 与 `DashScopeChatOptions` 在工厂默认项和每次调用（含 `chat` 与 `chatStream`）双点锁死 `internalToolExecutionEnabled(false)`；`ToolSchemaAdapter.TranslatingToolCallback.call()` 保留显性拒绝；`TC-020-01` 断言本地工具执行计数严格等于合法请求次数 |
| IV. Provider 显式映射 | ✅ PASS | `ProviderProtocolAdapter` 采用 `sableos-provider` 内显式静态 `Map<String, ProviderProtocolAdapter>` 按 `type` 查找；`ProviderChatModelFactory` 与 `ConfiguredModelCapabilityRegistry` 均只消费 `ProvidersProperties` 显式清单，不注册 `ChatModel` Bean |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 未修改 `sableos-tool` 划分，未改动 `AgentLoader` / `AGENT.md` 归属 |
| VI. 审计 day one 落库 | ✅ PASS | `V10` 双轨迁移脚本（SQLite + PostgreSQL）均只增可空列；`JpaLlmCallAuditor` 写入 `cache_read_tokens`、`cache_write_tokens`、`finish_reason`；失败路径原异常优先、成功路径 fail-open 契约不变 |
| VII. Sandbox 接口先行 | ✅ PASS | Provider 仅返回 `ToolCallRequest`，沙箱拦截路径零变更 |
| VIII. 范围收敛 | ✅ PASS | 未包含多租户、费率引擎、自动备选切换；Anthropic Messages / OpenAI Responses 收敛为文档化条件准入契约与 `ProviderProtocolAdapter` 预留口，不提前引入依赖 |
| IX. 每个 US 可演示 | ✅ PASS | `quickstart.md` 为 `TC-020-01` ~ `TC-020-04` 与 H2 回归给出可执行验证步骤与断言 |

**Verdict**: **PASS**（全部九条原则在 Phase 0 与 Phase 1 均无违背，零豁免项）。

## Project Structure

### Documentation (this feature)

```text
specs/020-provider-message-capabilities/
├── spec.md                                        # 需求规格（只读输入）
├── plan.md                                        # 本文件：实施计划与架构门禁
├── research.md                                    # Phase 0 决策（D-01 ~ D-08 + H3 锁定版本核实）
├── data-model.md                                  # Flyway V10 双轨 DDL、SessionMessage JSON 演进、能力模型
├── quickstart.md                                  # TC-020-01 ~ TC-020-04 及 H2 回归可执行验证指南
└── contracts/
    ├── provider-messages-and-capabilities.md      # core 契约：ChatMessage、Usage、FinishReason、ModelCapability、ProviderService、LlmCallAuditor
    └── provider-config-and-onboarding.md          # 配置 Schema、健康探测零调用不变量、新协议条件准入清单
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── provider/
│   ├── ChatMessage.java                           # 新增：中立多角色消息 DTO（SYSTEM/USER/ASSISTANT/TOOL_RESULT）
│   ├── FinishReason.java                          # 新增：跨协议归一化终止原因枚举（供 020 审计与 032 恢复）
│   ├── ModelCapability.java                       # 新增：模型能力描述符（窗口、最大输出、流式、原生工具、缓存用量、来源）
│   ├── ModelCapabilityRegistry.java               # 新增：core 能力查询接口（依赖倒置，供 018/019/020/031 消费）
│   ├── ModelCapabilityViolationException.java     # 新增：首次调用前能力不满足的可诊断异常
│   ├── ProviderRequest.java                       # 修改：新增 messages 字段 + 保留既有 2 参构造器向后兼容
│   ├── ProviderResponse.java                      # 修改：新增 finishReason 字段 + 保留既有 3 参构造器向后兼容
│   ├── Usage.java                                 # 修改：新增可空 cacheReadTokens/cacheWriteTokens + 保留既有 3 参构造器
│   ├── ProviderService.java                       # 修改：对齐 chatStream(...) 流式重载（与 018 协同，默认委派 chat）
│   └── LlmCallAuditor.java                        # 修改：扩展支持 finishReason（及兼容 018 runId/attemptIndex），保留既有 7 参签名
├── session/
│   ├── SessionMessage.java                        # 修改：新增可选 toolCallId 字段 + 保留既有 5 参工厂方法兼容旧 JSON
│   └── Session.java                               # 修改：新增 appendToolResult(toolCallId, toolName, result) 重载
├── prompt/
│   └── PromptBuilder.java                         # 修改：生成结构化 List<ChatMessage> + 旧会话配对完整性检查与无伪造兼容降级
└── react/
    └── ReActLoop.java                             # 修改：回填工具结果时传入 call.id()（保持单次调度语义不变）

sableos-provider/src/main/java/com/sableos/provider/
├── ProvidersProperties.java                       # 修改：Provider 增加可选 Map<String, ModelConfig> models 能力覆写配置与校验
├── ProviderProtocolAdapter.java                   # 新增：包内协议扩展点（显式按 type 映射，零 classpath 扫描）
├── BuiltinModelCapabilities.java                  # 新增：内置已知模型能力基线与保守兜底常量表
├── ConfiguredModelCapabilityRegistry.java         # 新增：ModelCapabilityRegistry 实现（配置覆写 > 内置基线 > 保守兜底）
├── SpringAiMessageMapper.java                     # 新增：ChatMessage <-> Spring AI Message 翻译器（含 ToolResponseMessage 配对）
├── UsageExtractor.java                            # 新增：OpenAI/DashScope 原生 Usage 缓存读写三态提取器（防重复累计）
├── FinishReasonNormalizer.java                    # 新增：跨协议 FinishReason 归一化器
├── ProviderChatModelFactory.java                  # 修改：按显式协议表构造 ChatModel，继续强关自动工具执行
├── SpringAiProviderServiceImpl.java               # 修改：接入能力前置校验、结构化消息映射、流式增量聚合、缓存用量与 FinishReason 审计
├── MockChatModel.java                             # 修改：同时识别结构化 ToolResponseMessage/UserMessage 与旧拍平文本，支持多工具 ID 确定性脚本
└── HttpProviderHealthProbe.java                   # 核验/微调：通过协议表解析默认端点，强守健康探测零模型调用不变量

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V10__llm_calls_cache_usage.sql      # 新增：llm_calls 增加 cache_read_tokens / cache_write_tokens / finish_reason
│   └── postgresql/V10__llm_calls_cache_usage.sql  # 新增：PostgreSQL 对称迁移脚本
└── java/com/sableos/storage/
    ├── LlmCall.java                               # 修改：映射 cacheReadTokens / cacheWriteTokens / finishReason 三个可空字段
    └── JpaLlmCallAuditor.java                     # 修改：落库缓存计数（严格保留 null/0/正数）与 finishReason

sableos-web/src/main/java/com/sableos/web/
└── GlobalExceptionHandler.java                    # 修改：映射 ModelCapabilityViolationException -> HTTP 400（5 字段信封，CRLF 净化日志）

sableos-boot/src/main/java/com/sableos/boot/
└── provider/ProviderConfiguration.java            # 修改：装配 ModelCapabilityRegistry Bean 并注入 SpringAiProviderServiceImpl

# 测试资产（新增 / 扩展）
sableos-core/src/test/java/com/sableos/core/
├── prompt/PromptBuilderStructuredMessageTest.java # 新增：原生配对构建 + 旧会话缺 toolCallId 兼容降级（不伪造 ID）
└── provider/UsageAndMessageContractTest.java      # 新增：Usage 三态、ChatMessage 不变量、向后兼容构造器

sableos-provider/src/test/java/com/sableos/provider/
├── StructuredToolRoundTripTest.java               # 新增：TC-020-01 三类 Provider 双工具 ID 往返 + 执行计数 = 1 + 显式路由
├── ModelCapabilityRegistryTest.java               # 新增：TC-020-02 能力来源解析 + 不支持模型首次调用前拦截（上游调用=0）
├── CacheUsageAndFinishReasonTest.java             # 新增：TC-020-03 缓存数值 / 0 / null 三态提取 + 无重复累计 + FinishReason 归一
├── OpenAiStreamingRegressionTest.java             # 新增：H2 回归（018 OpenAI 兼容真实流式增量 + streamUsage 缓存采集）
└── ProviderOnboardingContractTest.java            # 新增：TC-020-04 健康探测零模型调用 + 既有三类统一协议门禁核对

sableos-storage/src/test/java/com/sableos/storage/
├── LlmCallCacheUsageMigrationTest.java            # 新增：V10 迁移后 null / 0 / 正数三态持久化与回读 + finish_reason
└── LegacySessionDeserializationTest.java          # 新增：旧版无 toolCallId 的 sessions.messages_json 零迁移反序列化回读
```

**Structure Decision**: 严格复用既有 9 模块架构，不新增 Maven 模块。跨模块契约全部落 `sableos-core/provider/`（`ArchitectureTest` 保护）；协议转换、Spring AI 类型、能力默认表与校验逻辑收口在 `sableos-provider`；Flyway V10 双轨脚本与实体映射落 `sableos-storage`；`sableos-boot` 负责显式装配；`sableos-web` 仅补充可诊断异常到 400 的映射，不膨胀 API 面。

## Complexity Tracking

> 本方案完全遵守宪章 I–IX 与 `AGENTS.md` 第 5 节硬约束，无原则偏离需要豁免。

| 考量点 | 采纳做法 | 弃用简化方案的理由 |
| --- | --- | --- |
| 保留 `ProviderRequest` / `ProviderResponse` / `Usage` / `SessionMessage` 既有便利构造器 | 新增字段后保留旧参数列表构造器与静态工厂 | 直接修改 record 主构造器且不留兼容重载会导致 `ProviderSmokeIT`、`AgentLifecycleService`、16/17/18/26/27 节数十处测试大面积编译破坏 |
| `sableos-provider` 内引入 `ProviderProtocolAdapter` 显式映射表 | 仅作包内策略接口（`openai` / `dashscope` / `mock`），由显式 `Map` 路由 | 继续在 `SpringAiProviderServiceImpl`、`ProviderChatModelFactory`、`HttpProviderHealthProbe` 三处散落 `if/else` 会导致未来条件接入新协议时遗漏某处契约（健康探针或禁用自动工具执行） |
