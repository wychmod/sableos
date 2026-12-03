# Quickstart: 模型接入、消息表达与用量增强（020）

> 目标：在离线、无真实 API Key 的隔离环境下，完整验证 `TC-020-01` ~ `TC-020-04` 全部必验断言以及 H2 跨功能回归（018 OpenAI 兼容流式正文增量、019 上下文预算窗口与工具配对、`ProviderSmokeIT` 冒烟口径）。全程使用隔离临时 SQLite 库与本地受控 HTTP 协议测试桩。

## 1. 前置检查

```bash
java -version   # 必须 21.x
mvn -v          # Maven 3.9+
```

确认已安装本地提交前质量门禁（如首次检出）：

```bash
git config core.hooksPath .githooks
```

## 2. 验收场景映射总览

| 用例编号 | 覆盖需求 | 验证方式 | 自动化测试目标 |
| --- | --- | --- | --- |
| `TC-020-01` · 三类 Provider 工具往返 | FR-001, FR-002, FR-006, SC-001 | 本地受控 HTTP 协议桩（OpenAI 兼容 + DashScope）+ 确定性 Mock，各发 2 个不同 `toolCallId` | `StructuredToolRoundTripTest` |
| `TC-020-02` · 旧会话与能力限制 | FR-003, FR-004, SC-001, SC-002 | 预置缺少 `toolCallId` 的旧 SQLite 会话 + 两个不同能力配置的模型 | `PromptBuilderStructuredMessageTest`, `LegacySessionDeserializationTest`, `ModelCapabilityRegistryTest` |
| `TC-020-03` · 缓存用量与基础计数 | FR-005, SC-002 | 3 组上游回执（正数缓存读写 / 明确零 `0` / 字段缺失 `null`）落库 SQLite V10 对账 | `CacheUsageAndFinishReasonTest`, `LlmCallCacheUsageMigrationTest` |
| `TC-020-04` · 新增协议交付门槛 | FR-002, FR-006, SC-002 | 条件适用：既有三类必验 + 健康探针零模型调用 + 范围核对；新协议仅在书面批准纳入后启用同套用例 | `ProviderOnboardingContractTest`, `HttpProviderHealthProbeTest` |
| H2 · 跨功能回归 | 018 / 019 / `ProviderSmokeIT` | OpenAI 兼容真实 SSE 正文增量、019 预算窗口与配对、`ProviderSmokeIT`（按需） | `OpenAiStreamingRegressionTest`, `ProviderServiceTest`, `ProviderSmokeIT` |

## 3. 逐项验收验证步骤

### 3.1 `TC-020-01` — 三类 Provider 原生工具往返

**前置与夹具**：
- 启动本地 JDK `HttpServer` 协议桩，分别模拟：
  1. **OpenAI 兼容端点**（`/v1/chat/completions`）：首轮返回 2 个不同调用 ID（`call_oa_1`、`call_oa_2`）的工具请求；二轮校验收到的 `messages[]` 包含 `system` → `user` → `assistant(tool_calls=[call_oa_1, call_oa_2])` → 两条 `role="tool"`（分别携带 `tool_call_id="call_oa_1"` 与 `"call_oa_2"`），再返回最终答复。
  2. **DashScope 端点**（`/api/v1/services/aigc/text-generation/generation`）：首轮返回 2 个不同调用 ID（`call_ds_1`、`call_ds_2`）；二轮校验收到的 DashScope `input.messages` 角色顺序与两个 `tool_call_id` 精确配对。
  3. **Mock Provider**（`type: mock`）：配置确定性双工具脚本（`mock-call-1`、`mock-call-2`），同时回归 27 节原有单工具 `save_memory` 流程。
- 本地注册两个带调用计数器的真实 `SableTool`（走 `ToolExecutor`）。

**执行与通过判据**：
- 分别用指向 `openai`、`dashscope`、`mock` 的既有 `Profile` 运行一次完整 `ReActLoop`。
- **断言**：
  - 三个 Provider 均显式路由到对应实例，无错配、无降级；
  - OpenAI 兼容与 DashScope 捕获到的二轮上游 JSON 中角色顺序正确、两组 `tool_call_id` 与工具结果一一匹配；
  - 每个工具的本地执行计数 **严格等于 `1`**（绝不出现因 Spring AI 自动执行导致的二次调用）；
  - `ToolSchemaAdapter.TranslatingToolCallback.call(...)` 单独断言仍抛 `IllegalStateException`；
  - `llm_calls` 各自落库 2 条 `success=true` 记录（首轮 `finish_reason=TOOL_CALLS`，次轮 `finish_reason=STOP`）。

### 3.2 `TC-020-02` — 旧会话兼容续接与模型能力限制

**前置与夹具**：
- **旧会话样本**：向临时 SQLite `sessions` 表插入一条 V3~V9 格式的旧会话 JSON——包含 `USER`、`ASSISTANT(toolCalls=[{id:"old_1", name:"get_weather"}])` 和一条**缺少 `toolCallId` 字段**的 `TOOL` 记录。
- **双模型配置**：
  - `model-rich`：显式配置 `context-window-tokens: 65536`、`max-output-tokens: 4096`、`supports-streaming-text: true`、`supports-native-tool-calling: true`（`source = CONFIGURED`）；
  - `model-text-only`：显式配置 `context-window-tokens: 16384`、`max-output-tokens: 2048`、`supports-streaming-text: false`、`supports-native-tool-calling: false`（`source = CONFIGURED`）；
  - 另查一个内置已知模型（如 `deepseek-chat` → `BUILTIN_DEFAULT`）和一个未知模型（如 `custom-unknown-x` → `CONSERVATIVE_FALLBACK`, `8192/2048`）。

**执行与通过判据**：
1. **旧会话续接**：经 `JpaSessionManager.get(...)` 加载旧会话并用 `PromptBuilder.build(...)` 组装下一轮请求：
   - 反序列化零报错，旧 `TOOL` 条目 `toolCallId == null`；
   - 原有用户提问与工具返回文本均保留在组装后的上下文中；
   - 发给上游的结构化消息中 **不存在任何伪造的 `TOOL_RESULT(toolCallId=...)`**（旧不完整组安全降级为兼容文本），而本轮新产生的完整工具调用仍走原生 `ASSISTANT(toolCalls)` + `TOOL_RESULT`；
   - 原数据库中的旧历史条目未被篡改。
2. **能力查询与前置拦截**：
   - `ModelCapabilityRegistry.resolve(...)` 准确返回上述 4 个模型的窗口、增量、工具能力与 `CapabilitySource`；
   - 使用 `model-text-only` 发起带 `availableTools` 的请求 → 在到达上游前立即抛 `ModelCapabilityViolationException`（点名 `provider`、`model`、`nativeToolCalling`），上游协议桩收到的 HTTP 请求数 **严格为 `0`**；
   - 经 Web 层调用时，`GlobalExceptionHandler` 返回 HTTP `400` 且遵守 5 字段 `ApiResponse` 信封。

### 3.3 `TC-020-03` — 缓存用量三态与防重复累计

**前置与夹具**：
- 通过本地协议桩构造三组上游回执：
  1. **样本 A（正数缓存）**：
     - OpenAI 兼容：`prompt_tokens=1000, completion_tokens=200, total_tokens=1200, prompt_tokens_details={cached_tokens: 600}`；
     - DashScope：`input_tokens=1000, output_tokens=200, total_tokens=1200, prompt_tokens_details={cached_tokens: 600, cache_creation_input_tokens: 150}`。
  2. **样本 B（明确返回零）**：
     - OpenAI 兼容：`prompt_tokens=500, completion_tokens=100, total_tokens=600, prompt_tokens_details={cached_tokens: 0}`；
     - DashScope：`input_tokens=500, output_tokens=100, total_tokens=600, prompt_tokens_details={cached_tokens: 0, cache_creation_input_tokens: 0}`。
  3. **样本 C（字段缺失）**：
     - 上游回执仅返回 `prompt_tokens=300, completion_tokens=50, total_tokens=350`，不含 `prompt_tokens_details` / `cached_tokens`。

**执行与通过判据**：
- 分别执行一次调用后，检查返回的 `ProviderResponse.usage()` 与 SQLite `llm_calls` 表落库行（Flyway V10 迁移后）：
  - **样本 A**：`prompt_tokens=1000`, `completion_tokens=200`, `total_tokens=1200`（**绝不是 1800 或 1950，无重复累计**）；OpenAI 组 `cache_read_tokens=600, cache_write_tokens=NULL`；DashScope 组 `cache_read_tokens=600, cache_write_tokens=150`。
  - **样本 B**：`prompt_tokens=500`, `completion_tokens=100`, `total_tokens=600`；`cache_read_tokens=0`（明确零，非 `NULL`）；DashScope 组 `cache_write_tokens=0`。
  - **样本 C**：`prompt_tokens=300`, `completion_tokens=50`, `total_tokens=350`；`cache_read_tokens IS NULL`、`cache_write_tokens IS NULL`（严格区分缺失与零）。

### 3.4 `TC-020-04` — 新增协议交付门槛（条件适用）

**条件触发判定**：
- **情形 1（默认，无新增协议书面需求）**：
  1. 核对范围记录：当前仅启用 `openai`、`dashscope`、`mock` 三类既有协议，未引入新第三方依赖；
  2. 执行 `HttpProviderHealthProbe.probe()` 探测本地受控端点（记录所有 `/chat/completions` 与 `/generation` POST 计数），断言健康检查触发模型调用次数 **`== 0`**，且请求中不含 `Authorization` / `api-key`；
  3. 验证 `ProvidersProperties.validate()` 拒绝未注册的未知协议类型（如 `type: anthropic` 在未启用时启动即失败点名）；
  4. 核对既有三类均通过工具往返、成败审计（含上游 500 落 `success=false, finish_reason=ERROR` 并抛 `ProviderFailureException`）与用量采样；
  5. 在 `acceptance-report.md` 写明：「条件未触发：本轮未纳入 Anthropic Messages / OpenAI Responses，仅交付既有三类」。
- **情形 2（书面批准新增 `anthropic` 或 `openai-responses` 时）**：
  - 除上述检查外，对新协议配置测试端点与显式映射，运行完全一致的健康探测（模型调用=0）、双工具 ID 往返（执行计数=1）、成功与失败审计、三态缓存用量采样（含 Anthropic 归一化防双算断言）以及独立 OWASP Dependency-Check。

### 3.5 H2 跨功能回归验证

1. **018 OpenAI 兼容流式正文增量回归（`OpenAiStreamingRegressionTest`）**：
   - 本地 SSE 桩先推送 chunk A（`"分段A"`），经门闩暂缓 chunk B（`"分段B"`）与末帧 `usage`（含 `cached_tokens`）；
   - 调用 `ProviderService.chatStream(...)`，断言在放行门闩之前 `onTextDelta` 已收到 `"分段A"`；放行后收到 `"分段B"`，流结束后返回完整 `ProviderResponse`（含三态 `Usage` 与 `FinishReason.STOP`）且 `llm_calls` 落库 1 条；
   - 另用 `supportsStreamingText=false` 的模型对照，断言正文整段交付一次、不拆假增量。
2. **019 上下文预算与消息配对回归**：
   - 使用 `ModelCapabilityRegistry.resolve(...)` 为 019 预算策略提供 `contextWindowTokens` 与 `maxOutputTokens`；确认 020 结构化消息与旧会话降级不破坏 019 的工具对原子裁剪规则。
3. **既有 `ProviderSmokeIT` 冒烟（仅真实环境手动运行）**：
   - 确认 16 节两参 `new ProviderRequest("请用一句话回答：你好", List.of())` 与 `llm_calls` 落库断言零回归。

## 4. 常用 Maven 校验命令

```bash
# 1. 定向运行本规格相关模块的单元测试与迁移测试
mvn -B -pl sableos-core,sableos-provider,sableos-storage,sableos-web test

# 2. 定向运行 020 专项测试类（实现落地后）
mvn -B -pl sableos-core,sableos-provider,sableos-storage test \
  -Dtest=PromptBuilderStructuredMessageTest,UsageAndMessageContractTest,StructuredToolRoundTripTest,ModelCapabilityRegistryTest,CacheUsageAndFinishReasonTest,OpenAiStreamingRegressionTest,ProviderOnboardingContractTest,LlmCallCacheUsageMigrationTest,LegacySessionDeserializationTest

# 3. 运行架构红线与 boot 装配回归
mvn -B -pl sableos-boot test -Dtest=ArchitectureTest,ProviderAssemblyTest,ReactAssemblyTest,MockAgentE2ETest,MockProviderFlowTest

# 4. 全量质量门禁（Spotless + P3C + Checkstyle + SpotBugs + 全部单测）
mvn -B clean verify

# 5. （可选，有真实 DEEPSEEK_API_KEY 时）执行真实连线集成冒烟
DEEPSEEK_API_KEY=sk-xxx mvn -B -pl sableos-boot -am test \
  -DexcludedGroups= -Dgroups=integration -Dtest=ProviderSmokeIT
```
