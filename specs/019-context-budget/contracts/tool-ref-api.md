# Contract: 工具结果引用 API、内置工具、片段格式与配置（`019-context-budget`）

> 所有 Web 端点统一返回仓库既定 **5 字段响应信封** `ApiResponse<T>`（`code` / `message` / `data` / `timestamp` / `traceId`，不加 `@JsonInclude(NON_NULL)`）；认证与授权复用 018 的 `AuthenticationResolver` 与 `AccessAuthorizer`。

## 1. 受权回查 REST 端点（`ToolRefApiController`）

控制器路径：`sableos-web/src/main/java/com/sableos/web/api/ToolRefApiController.java`

### 1.1 `GET /api/v1/sessions/{sessionId}/tool-refs/{refId}`

按原会话授权回查超预算工具结果的完整原始记录（支持分段分页读取）。

**鉴权与隔离（强制执行顺序）**：

1. 解析当前请求认证主体 `Principal`（来自 018 `PrincipalContext` / `AuthenticationResolver`）：未认证一律返回 `401 Unauthorized`（`UnauthenticatedException`），不查业务表。
2. 加载 `sessionId` 对应会话，并调用 018 `AccessAuthorizer.requireSessionRead(principal, session)`：
   - 无权访问该会话（如会话 B 的主体尝试用会话 A 的 `sessionId` 或跨会话读取）一律返回 `403 Forbidden`（`ForbiddenException`）；
   - 会话不存在返回 `404 Not Found`（受保护模式下防止枚举时按 018 统一权限口径处理）。
3. 仅在授权通过后，以 `(sessionId, refId)` 联合条件调用 `ToolResultRefStore.readContent(sessionId, refId, offsetChars, maxChars)`：
   - 若该 `refId` 不属于 `sessionId`（即便存在于另一会话），返回 `404 Not Found`（绝不泄露跨会话存在性）。
   - 若当前请求的会话 ID 为 B，而调用方提交了会话 A 的 `refId`（`GET /api/v1/sessions/{sessionB}/tool-refs/{refFromA}`），因联合键 `(sessionB, refFromA)` 无记录且绝不跨会话反查，直接返回 `404`（无内容泄露）；若调用方直接请求 `GET /api/v1/sessions/{sessionA}/tool-refs/{refFromA}`，在第 2 步即被 `AccessAuthorizer` 拒绝返回 `403`（无内容泄露）。

**查询参数**：

| 参数 | 类型 | 默认值 | 校验范围 | 说明 |
| --- | --- | --- | --- | --- |
| `offsetChars` | `int` | `0` | `>= 0` | 起始字符偏移量（非法返回 `400`） |
| `maxChars` | `int` | `20000` | `1 .. 100000` | 单次最大返回字符数（超范围返回 `400`） |

**成功响应（HTTP `200 OK`）**：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "refId": "tref_9a7c2e4f1b80d312",
    "sessionId": "web:alice:daily-news",
    "runId": "run_01J...",
    "toolName": "web_fetch",
    "messageIndex": 3,
    "status": "AVAILABLE",
    "originalChars": 18420,
    "contentSha256": "e3b0c44298fc1c149afbf4c8996fb924...",
    "offsetChars": 0,
    "returnedChars": 18420,
    "totalChars": 18420,
    "hasMore": false,
    "content": "# 原始网页正文完整内容（上下文裁剪前的实际工具返回）...",
    "unavailableReason": null,
    "createdAt": "2026-12-03T08:00:00Z",
    "expiresAt": "2026-12-04T08:00:00Z"
  },
  "timestamp": "2026-12-03T08:01:05Z",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

**状态语义（`data.status`）**：

| `status` 值 | `content` | `unavailableReason` | 语义说明 |
| --- | --- | --- | --- |
| `AVAILABLE` | 非空原文片段 | `null` | 派生缓存有效，直接返回原文 |
| `FALLBACK_RAW_RECORD` | 非空原文片段 | `null` | 派生缓存已过期或被 034 清理，已自动回退读取原会话历史或 `tool_invocations` 审计记录 |
| `EXPIRED` | `null` | 可读中文说明（如 `"工具结果引用缓存已过期且原始记录已按保留策略清理"`） | 明确可识别的过期状态，不返回伪造空串 |
| `UNAVAILABLE` | `null` | 可读中文说明（如 `"原始工具返回记录不可访问或已不存在"`） | 明确可识别的不可用状态 |

### 1.2 `GET /api/v1/sessions/{sessionId}/tool-refs`

列出当前授权会话下已生成的工具结果引用元数据（不含全文正文，按 `createdAt` 倒序，最多返回 100 条）。

- 鉴权顺序与 1.1 完全一致（`401` / `403` / `404`）。
- 响应 `data` 为 `List<ToolResultRefSummaryView>`（含 `refId`、`toolName`、`messageIndex`、`originalChars`、`status`、`snippetText`、`createdAt`、`expiresAt`）。

### 1.3 错误状态码矩阵（含 `BudgetExceededException`）

| 场景 | 同步 Web HTTP 状态码 | 018 运行协调器终态 | 响应说明 |
| --- | --- | --- | --- |
| 未认证访问受保护回查端点 | `401` | — | 5 字段信封，`code=401` |
| 跨会话 / 非所有者访问回查端点 | `403` | — | 5 字段信封，`code=403`，不泄露引用存在性 |
| 会话内查无该 `refId` | `404` | — | 5 字段信封，`code=404` |
| `offsetChars` / `maxChars` 越界 | `400` | — | 5 字段信封，`code=400` |
| 必需输入 + 预留输出超过模型窗口（`BudgetExceededException`） | `400` | `RunStatus.FAILED`（`errorCode = "CONTEXT_BUDGET_EXCEEDED"`） | 5 字段信封，`message` 明确指出必需输入、预留输出、窗口上限与可调整来源；模型调用数为 0 |

## 2. 模型内置读取工具契约（`ToolResultRefTools`）

位置：`sableos-tool/src/main/java/com/sableos/tool/builtin/ToolResultRefTools.java`

- **工具名**：`read_tool_result`
- **注解与签名**：

```java
@Tool(
    name = "read_tool_result",
    description = "按引用标识分页读取当前会话中被预算压缩的大工具结果原文；仅限当前会话，禁止跨会话读取")
public String readToolResult(
    @ToolParam(description = "上下文中给出的工具结果引用 ID，如 tref_xxx") String refId,
    @ToolParam(required = false, description = "起始字符偏移量，默认 0") Integer offsetChars,
    @ToolParam(required = false, description = "本次最多读取字符数，默认 4000，上限 16000") Integer maxChars)
```

- **安全与权限边界**：
  1. **会话硬锁定**：工具只从 `TraceContext.sessionId()` 读取当前运行会话 ID，**不接受调用方传入 `sessionId` 参数**；缺少当前会话上下文时直接抛 `ToolFailureException("当前上下文缺少会话标识，无法读取工具结果引用", false)`。
  2. **跨会话拒绝**：以 `(currentSessionId, refId)` 查询 `ToolResultRefStore`；若未命中（包括引用属于其他会话），抛 `ToolFailureException("当前会话无权访问或不存在工具结果引用：" + sanitize(refId), false)`，不扩大读取范围。
  3. **不可用状态显式反馈**：当 `effectiveStatus` 为 `EXPIRED` 或 `UNAVAILABLE` 时，返回清晰可读的不可用标识文本（如 `"[tool_result_ref=tref_xxx 状态=EXPIRED] 原因：..."`），使模型能够准确识别引用不可用而非凭空编造。
  4. **单次读取有界**：`maxChars` 缺省 `4000`、硬上限 `16000`（防止单次 `read_tool_result` 再次撑爆上下文）；返回值附带页眉标注 `[refId=... offset=... returned=.../total=... hasMore=...]`。
  5. **沙箱豁免登记**：本方法不访问本地文件系统、Shell 或网络，须在 `ToolSandboxWiringTest.EXEMPTIONS` 中显式登记方法全名及理由（与 `TodoTools` / `InteractionTools` 同口径），且经由 `ToolExecutor` 执行并写入 `tool_invocations` 审计。
  6. **021 属性对齐**：只读且无外部副作用（`readOnly = true`, `parallelizable = true`, `SideEffectClass.READ_ONLY`）。

## 3. 受控片段与内联引用格式

当某条工具结果的估算 token 超过单结果额度 `perToolResultMaxTokens` 时，`ToolResultRefSnippetFormatter` 将模型输入中的该条 `TOOL` 消息替换为确定性格式（原始 `SessionMessage` 与 `tool_invocations` 保持原样不改）：

```text
[大工具结果已按上下文预算压缩]
ref_id: tref_9a7c2e4f1b80d312
tool: web_fetch
original_chars: 18420
status: AVAILABLE
--- 片段（首部 400 字）---
<originalContent 前 snippetHeadChars 字符>
...（中间省略 17820 字符）...
--- 片段（尾部 200 字）---
<originalContent 末尾 snippetTailChars 字符>
---
如需查看其余段落，可调用 read_tool_result(refId="tref_9a7c2e4f1b80d312", offsetChars=400, maxChars=4000)；授权用户可通过 /api/v1/sessions/{sessionId}/tool-refs/tref_9a7c2e4f1b80d312 核查完整原始记录。
```

**极小窗口降级规则**：

- 若可编排预算极紧、连完整 `snippetHeadChars + snippetTailChars` 都放不下时，按剩余额度动态缩短首尾字符数（最少保留 `ref_id` + `tool` + `original_chars` + 一行紧凑引用头），保证 `estimatedInput + reservedOutput <= modelWindowTokens` 始终成立。
- 若受控片段中含头/尾截断后的不完整 UTF-16 代理对，自动收缩 1 个 `char` 避免产出乱码。

## 4. 配置属性契约（`sableos.context.*`）

绑定类：`sableos-boot/src/main/java/com/sableos/boot/prompt/ContextBudgetProperties.java`（`@ConfigurationProperties(prefix = "sableos.context")`）

```yaml
sableos:
  context:
    # 未知或未声明容量模型的保守默认窗口（tokens）
    default-window-tokens: 8192
    # 默认预留输出 tokens（受 max-output-reserve-ratio 上限约束）
    reserve-output-tokens: 1024
    # 预留输出占模型窗口的最大比例（防止小测试窗口被默认 reserve 吃满）
    max-output-reserve-ratio: 0.25
    # 已知模型估算安全余量倍率（>= 1.0）
    safety-margin-ratio: 1.10
    # 未知模型额外保守倍率（>= 1.0）
    unknown-model-safety-multiplier: 1.20

    tool-result:
      # 单条工具结果直接内联的估算 token 上限
      max-inline-tokens: 1024
      # 单条工具结果占可编排预算 F 的最大比例
      max-flexible-share: 0.40
      # 超预算片段的首部 / 尾部保留字符数
      snippet-head-chars: 400
      snippet-tail-chars: 200
      # 派生缓存保留时长（对接 034 TemporaryArtifactRegistry）
      cache-ttl: 24h

    summary:
      # Phase 1 可置 false 仅启用预算与引用；Phase 2 默认 true
      enabled: true
      # 未覆盖较早历史达到可编排预算该比例时触发摘要
      trigger-ratio: 0.70
      # 触发摘要的最小未覆盖历史单元数
      min-units-to-summarize: 4
      # 摘要后原样保留的最近历史单元数
      keep-recent-units: 2
      # 单次摘要目标最大 tokens
      max-summary-tokens: 512
      # 可选：显式指定摘要专用 provider / model；留空时复用当前 Agent 的 Profile.provider
      provider: ""
      model: ""

    # 可选：按模型名显式覆盖上下文窗口（优先级高于默认与能力注册表）
    models: {}
    # 示例：
    #   deepseek-chat:
    #     context-window-tokens: 65536
    #     reserve-output-tokens: 4096
    #     safety-margin-ratio: 1.10
```

**启动期配置校验规则**：

- `default-window-tokens >= 256`、`reserve-output-tokens >= 1`、`0 < max-output-reserve-ratio <= 0.8`、`safety-margin-ratio >= 1.0`、`unknown-model-safety-multiplier >= 1.0`；
- `summary.provider` 与 `summary.model` 要么同时留空（复用 Agent 当前配置），要么同时非空（且 provider 必须已在 `sableos.providers` 显式登记，遵守宪章原则 IV）；
- 非法值在启动阶段即 fail-fast 报错，绝不静默回落未知默认值。
