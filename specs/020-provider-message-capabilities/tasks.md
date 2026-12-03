# Tasks: 模型接入、消息表达与用量增强（020）

**Input**: Design documents from `/specs/020-provider-message-capabilities/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md

**Tests**: 规格 H5 与 TC-020-01～TC-020-04 要求每个可由机器判定的必验断言都有自动化测试。本清单包含这些测试。

**Organization**: 按两个用户故事拆分。US1（P1）交付原生消息往返与旧会话兼容；US2（P2）交付能力注册、缓存用量与 FinishReason。TC-020-04 的新协议部分为条件适用（默认未触发）。

## Format: `[ID] [P?] [Story] Description`

## Phase 1: Setup

- [X] T001 核对 018 / 019 基线：`PromptBuilder.buildWithBudget`、`ReActLoop` 单次调度、`LlmCallAuditEntry` 已带 `runId` / `attemptIndex`；Flyway 最新为 V9
- [X] T002 确认 `com.sableos.core..` 不依赖其他 `com.sableos.*` 模块；新契约全部落在 `com.sableos.core.provider`

## Phase 2: Foundational

- [X] T003 [P] 新增 `ChatMessage`（四角色 + 构造期不变量）、`FinishReason`、`ModelCapability`（含 `CapabilitySource` 与 `override`）、`ModelCapabilityRegistry`、`ModelCapabilityViolationException`
- [X] T004 [P] 演进 `Usage`（可空缓存读写 + 旧三参构造器）、`ProviderRequest`（`messages` + 旧两参构造器 + `structured(...)`）、`ProviderResponse`（`finishReason` + 旧三参构造器）、`LlmCallAuditEntry`（`finishReason` + 旧九参构造器）、`LlmCallAuditor.record(...finishReason...)` 默认方法
- [X] T005 [P] `SessionMessage` 追加可选 `toolCallId`（保留旧五参构造器），`Session.appendToolResult(toolCallId, toolName, result)` 重载
- [X] T006 [P] `ProvidersProperties` 增加可选 `models: Map<String, ModelConfig>`（保留旧四参构造器 + `@ConstructorBinding`），启动期校验模型名 / 窗口 / 输出上限
- [X] T007 [P] 按 `data-model.md` 写入 SQLite 与 PostgreSQL 的 `V10__llm_calls_cache_usage.sql`（3 个可空列）

## Phase 3: User Story 1 - 原生工具往返（P1）

- [X] T008 `PromptBuilder` 产出结构化 `List<ChatMessage>`：系统段承载 system/memory/summary/任务边界，历史单元按配对完整性翻译
- [X] T009 `PromptBuilder` 旧会话兼容降级：缺 `toolCallId` / 数量不符 / ID 重复或空白一律降级为兼容文本，**绝不伪造 ID**
- [X] T010 `ReActLoop` 回填工具结果时传入 `call.id()`（单次调度语义不变）
- [X] T011 `SpringAiMessageMapper`：四角色翻译 + 连续 `TOOL_RESULT` 合并为 `ToolResponseMessage`
- [X] T012 `SpringAiProviderServiceImpl` 结构化路径：`chat` 与 `chatStream` 统一使用 mapper；流式 wire JSON 支持结构化角色与 `tool_call_id`
- [X] T013 `MockChatModel` 双模式识别：结构化 `ToolResponseMessage` / `UserMessage` 与旧拍平文本（`Tool[save_memory]:`）都能收尾
- [X] T014 [P] `StructuredMessageMapperTest`：角色顺序、连续 TOOL_RESULT 合并、旧两参回退
- [X] T015 [P] `PromptBuilderStructuredMessageTest`：完整配对产出原生消息、旧会话降级不伪造、结果数不足降级
- [X] T016 [P] `StructuredToolRoundTripTest`：本地 HttpServer 捕获二轮 wire JSON（role=tool + tool_call_id 配对、tools 翻译、零执行）
- [X] T017 [P] `LegacySessionDeserializationTest`：旧 JSON 无 `toolCallId` 零迁移回读

## Phase 4: User Story 2 - 能力与用量（P2）

- [X] T018 `BuiltinModelCapabilities` + `ConfiguredModelCapabilityRegistry`：显式配置 > 内置基线 > 保守兜底，部分覆写继承
- [X] T019 `SpringAiProviderServiceImpl` 前置能力门禁：带工具或原生工具消息而不支持 → `ModelCapabilityViolationException`，上游调用 0；流式不支持增量退回同步整段
- [X] T020 `UsageExtractor`：OpenAI `cached_tokens`、DashScope `cachedTokens` / `cacheCreationInputTokens`、Map 回退；基础计数原口径不重复累计
- [X] T021 `FinishReasonNormalizer`：大小写不敏感方言映射，未知值按有无工具调用兜底
- [X] T022 审计扩展：`JpaLlmCallAuditor` 落 `cache_read_tokens` / `cache_write_tokens` / `finish_reason`（三态严格保留），`LlmCall` 映射三列
- [X] T023 `sableos-boot` 装配 `ModelCapabilityRegistry` 并注入 `ProviderService`
- [X] T024 `GlobalExceptionHandler` 增加 `ModelCapabilityViolationException` → 400（5 字段信封）
- [X] T025 [P] `UsageAndMessageContractTest`：Usage 三态、ChatMessage 不变量、旧构造器兼容
- [X] T026 [P] `ModelCapabilityRegistryTest`：三层解析、部分覆写、前置拦截零调用、流式退回
- [X] T027 [P] `FinishReasonNormalizerTest`：方言映射与兜底
- [X] T028 [P] `LlmCallCacheUsageMigrationTest`：V10 迁移、三态落库、失败 `finish_reason=ERROR`
- [X] T029 [P] `GlobalExceptionHandlerTest`：能力异常 → 400

## Phase 5: Polish

- [X] T030 [P] 全量 `mvn spotless:apply` + `mvn -B clean verify` 全绿
- [X] T031 回填 `acceptance-report.md`（H0–H6、用例证据、命令、提交）并更新 `spec.md` 状态与 `ROADMAP-018-034.md` 勾选
- [X] T032 更新 `AGENTS.md` 第 10 章 B 索引与 C 硬约定（V10、结构化消息与降级、能力门禁、缓存三态）
