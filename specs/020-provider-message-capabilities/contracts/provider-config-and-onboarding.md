# Contract: Provider 配置 Schema、健康探测不变量与新协议条件准入清单

> 本文定义 `sableos.providers[*].models.*` 配置契约、`HttpProviderHealthProbe` 零模型调用不变量，以及 FR-006 / `TC-020-04` 对可选新协议（Anthropic Messages / OpenAI Responses）的条件准入规范。

## 1. `sableos.providers` 配置 Schema（向后兼容扩展）

配置前缀：`@ConfigurationProperties(prefix = "sableos")`（`com.sableos.provider.ProvidersProperties`）。

```yaml
sableos:
  providers:
    - name: deepseek                 # 必填，唯一，Profile.provider.name 按此名显式引用
      type: openai                   # 可选，缺省 openai；必验支持：openai | dashscope | mock
      api-key: ${DEEPSEEK_API_KEY:}  # openai/dashscope 必填，禁含未展开 "${"；mock 忽略
      base-url: https://api.deepseek.com  # openai 必填；dashscope 可省（默认 https://dashscope.aliyuncs.com）；mock 忽略
      models:                        # 020 新增，可选 Map<String, ModelConfig>；省略时全部走内置基线/保守兜底
        deepseek-chat:
          context-window-tokens: 65536       # 可选 Integer，> 0
          max-output-tokens: 8192            # 可选 Integer，> 0 且 < context-window-tokens
          supports-streaming-text: true      # 可选 Boolean
          supports-native-tool-calling: true # 可选 Boolean（设为 false 可在首次工具调用前显式拦截）
          supports-cache-usage: true         # 可选 Boolean
        legacy-text-only:
          context-window-tokens: 16384
          max-output-tokens: 2048
          supports-streaming-text: false
          supports-native-tool-calling: false
          supports-cache-usage: false
```

### 1.1 启动期校验规则（`ProvidersProperties.validate()`，启动失败快）

既有校验全部保留，新增 `models` 段校验：

| 规则 | 违规条件 | 异常与点名格式 |
| --- | --- | --- |
| 模型名非空 | `models` 中存在 `null` 或空白 key | `IllegalArgumentException("provider '<name>' 的 models 中存在空模型名")` |
| 窗口正整数 | `contextWindowTokens != null && contextWindowTokens <= 0` | `IllegalArgumentException("provider '<name>' 模型 '<model>' 的 context-window-tokens 必须大于 0")` |
| 输出上限合法 | `maxOutputTokens != null && maxOutputTokens <= 0` | `IllegalArgumentException("provider '<name>' 模型 '<model>' 的 max-output-tokens 必须大于 0")` |
| 窗口与输出关系 | 合并基线后最终 `maxOutputTokens >= contextWindowTokens` | `IllegalArgumentException("provider '<name>' 模型 '<model>' 的 max-output-tokens 必须小于 context-window-tokens")` |
| 协议类型白名单 | `type` 不在当前已启用显式协议表（默认 `openai` / `dashscope` / `mock`） | `IllegalArgumentException("provider '<name>' 的 type 非法：...")` |

### 1.2 内置已知模型基线（`BuiltinModelCapabilities`）

当未配置 `models.<modelName>` 或仅覆写部分字段时，按 `(providerType, modelName)` 解析下表（精确匹配优先，其次前缀匹配；所有值均可被 `sableos.providers[*].models.*` 完全覆写）：

| 协议类型 | 模型名 / 前缀 | `contextWindowTokens` | `maxOutputTokens` | `supportsStreamingText` | `supportsNativeToolCalling` | `supportsCacheUsage` |
| --- | --- | ---: | ---: | :---: | :---: | :---: |
| `mock` | `mock-model` / 任意 | `32768` | `4096` | `false` | `true` | `false` |
| `openai` | `deepseek-chat` | `65536` | `8192` | `true` | `true` | `true` |
| `openai` | `deepseek-reasoner` | `65536` | `8192` | `true` | `true` | `true` |
| `openai` | `gpt-4o` / `gpt-4o-mini` | `128000` | `16384` | `true` | `true` | `true` |
| `openai` | `gpt-4.1` / `gpt-4.1-mini` | `1047576` | `32768` | `true` | `true` | `true` |
| `dashscope` | `qwen-plus` / `qwen-max` / `qwen-turbo` | `131072` | `8192` | `true` | `true` | `true` |
| `dashscope` | `qwen-long` | `1000000` | `8192` | `true` | `true` | `true` |
| *保守兜底* | *任何未知模型*（`CONSERVATIVE_FALLBACK`） | `8192` | `2048` | `openai` 为 `true`，其余 `false` | `true` | `false` |

> **来源标识不变量**：只要 `sableos.providers[*].models` 显式声明了该模型（哪怕只覆写 1 个字段），返回的 `ModelCapability.source()` 即为 `CONFIGURED`；命中内置表为 `BUILTIN_DEFAULT`；落入兜底为 `CONSERVATIVE_FALLBACK`。

## 2. 健康探测零模型调用不变量（`HttpProviderHealthProbe`）

所有已启用协议（既有三类及任何未来条件准入的新协议）**必须严格遵守**以下健康探测不变量：

1. **零模型推理调用**：`ProviderHealthProbe.probe()` 绝不调用 `ChatModel.call` / `ChatModel.stream`，绝不向 `/chat/completions`、`/v1/messages`、`/v1/responses`、`/services/aigc/text-generation/generation` 发送 POST 推理请求；触发模型计数恒为 **`0`**。
2. **纯端点连通探测**：
   - `mock`：本地直接返回 `ProviderStatus(name, "mock", true, 0L, null)`，零网络请求。
   - 网络型协议：对归一化后的 `baseUrl`（或该协议的默认只读基础端点）发送一次 `HTTP HEAD`（连接超时 2s、读取超时 3s、不跟随重定向），**不读取、不发送、不记录 `apiKey`**。
   - 任意 HTTP 响应状态码（含 `200`/`401`/`403`/`404`/`405`）均判定 `reachable = true`；仅连接拒绝、DNS 失败、超时、非法 URI 判定 `reachable = false`，错误文本经 CRLF 净化（`replaceAll("[\r\n]", "_")`）并截断至 200 字符。
3. **单条隔离**：某个 Provider 探测失败或超时不得影响其他 Provider 的状态返回。

## 3. 显式协议注册表与新协议条件准入清单（FR-006 / `TC-020-04`）

### 3.1 包内显式协议扩展点（`ProviderProtocolAdapter`）

位于 `com.sableos.provider` 包内（不泄漏至 `sableos-core`），由显式静态 `Map<String, ProviderProtocolAdapter>` 按 `type` 路由，**严禁 classpath 扫描、SPI `ServiceLoader` 或 Spring 自动装配发现**（宪法 IV）：

```java
interface ProviderProtocolAdapter {
  String protocolType();
  void validateConfig(ProvidersProperties.Provider provider);
  String resolveHealthBaseUrl(ProvidersProperties.Provider provider); // mock 返回 null
  ChatModel createChatModel(ProvidersProperties.Provider provider);   // 必须内嵌禁用自动工具执行
  ChatOptions buildOptions(Profile.ProviderRef ref, List<ToolCallback> tools, boolean streaming);
  Usage extractUsage(org.springframework.ai.chat.metadata.Usage rawUsage);
  Optional<ModelCapability> builtinCapability(String modelName);
}
```

当前默认注册集合（Phase A 必验范围）：`{"openai", "dashscope", "mock"}`。

### 3.2 条件启用触发规则（Anthropic Messages / OpenAI Responses）

- **默认状态（未触发）**：本规格不预先向 `sableos-provider/pom.xml` 添加 `spring-ai-anthropic` 或 OpenAI Responses 适配器。`TC-020-04` 在验收时仍须执行以下三项必验检查：
  1. 核对范围记录（确认是否已书面批准新增协议）；
  2. 既有三类（`mock` / `openai` / `dashscope`）全部通过健康检查、双工具往返、成败审计与用量采样；
  3. 健康检查触发模型调用次数实测为 `0`，生效协议与 `sableos.providers` 配置逐条核对一致。
  验收报告中明确记录「条件适用结论：本次无新增协议书面需求，Anthropic Messages / OpenAI Responses 未启用」。
- **触发条件**：当项目方在范围评审记录中书面指定接入 `anthropic`（Anthropic Messages）或 `openai-responses`（OpenAI Responses）并更新 `spec.md` 范围记录时，才进入条件交付。

### 3.3 新增协议强制准入清单（启用前 6 项全过，缺一不可）

任何新协议（`anthropic` 或 `openai-responses`）在合并或启用前，必须逐项满足并附带自动化测试证据：

| # | 准入项 | 强制要求 |
| --- | --- | --- |
| 1 | **依赖与安全门禁（H3 + CVE）** | 若新增第三方依赖，须在父 POM 锁定版本、用 `jdeps`/`javap` 核实实际引用并剔除多余传递依赖，通过 `mvn -B clean verify` 及独立 OWASP Dependency-Check（`failBuildOnCVSS=8`） |
| 2 | **显式配置与显式路由（宪法 IV）** | 在 `ProvidersProperties` 白名单与 `ProviderProtocolAdapter` 显式映射表中登记固定 `type` 名；启动校验强制非空 `api-key`（禁 `${`）与合法 `base-url`；不注册 `ChatModel` Spring Bean、零类型扫描 |
| 3 | **健康探测零模型调用** | `HttpProviderHealthProbe` 对新协议仅做 `HEAD` 端点探测，验证健康检查触发模型调用次数 `== 0`，不发送/不记录 `api-key` |
| 4 | **原生工具往返与单次调度（宪法 III）** | 关闭框架自动工具执行；通过两个不同 `toolCallId` 的双工具往返测试，确认角色、顺序、配对完整且 SableOS 本地工具执行次数精确等于合法请求次数 |
| 5 | **成败双态审计（宪法 VI）** | 成功调用落 `llm_calls(success=true, finish_reason=...)`，上游报错落 `llm_calls(success=false, finish_reason=ERROR)` 并抛 `ProviderFailureException`（不遮蔽原异常） |
| 6 | **用量归一化与能力注册** | `UsageExtractor` 正确提取 `prompt`/`completion`/`total` 与 `cacheRead`/`cacheWrite` 三态（数值 / `0` / `null`）；若上游 `input_tokens` 不含缓存（如 Anthropic），在协议层归一化为总输入，确保下游无重复累计；同步补齐 `BuiltinModelCapabilities` 基线与前置能力校验 |
