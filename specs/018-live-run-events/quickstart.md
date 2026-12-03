# Quickstart & Verification Guide: 流式输出与运行进度（018-live-run-events）

> 本指南提供与 `spec.md` 7 项必验验收用例（`TC-018-01` ~ `TC-018-07`）及 H2 跨功能回归一一对应的可复现执行与验证步骤。所有自动化用例均使用隔离工作区、临时 SQLite 数据库与受控协议桩，不依赖真实外网 LLM Key。

## 1. 环境前置与全量构建命令

```powershell
# 确认 JDK 21 与 Maven
java -version
mvn -v

# 若修改了管理台前端源码，手工构建并刷新静态资源（产物在 sableos-web/src/main/resources/static/admin/）
Push-Location sableos-web\src\main\frontend
npm ci
npm run build
Pop-Location

# 格式化 + 全模块编译、单测、Spotless/Checkstyle/PMD(P3C)/SpotBugs 质量门禁
mvn spotless:apply
mvn -B clean verify
```

> **H5 集成测试专项实跑命令**（`pom.xml` 默认排除 `@Tag("integration")`，必验集成测试必须显式指定跑通并核对实跑数）：
>
> ```powershell
> mvn -B test -pl sableos-boot,sableos-web,sableos-provider,sableos-storage `
>   -DexcludedGroups= -Dgroups=integration `
>   -Dtest="*RunEventsIT,*OpenAiStreamingIT,*RunSecurityIT,*RunAuditReconciliationIT,*RunDeadlineIT,*LegacySessionRegressionIT"
> ```

## 2. 本地演示启动（带最小静态 Bearer 认证与本地协议桩）

```powershell
$env:SABLEOS_ROOT = "$env:TEMP\sableos-018-demo"
Remove-Item -Recurse -Force $env:SABLEOS_ROOT -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$env:SABLEOS_ROOT\agents" | Out-Null

# 启动服务（示例配置两个已验证主体 user-a / user-b）
java "-Dsableos.root=$env:SABLEOS_ROOT" `
  -jar sableos-boot\target\sableos-boot-*-exec.jar serve `
  --sableos.security.mode=enforced `
  --sableos.security.tokens[0].id=user-a `
  --sableos.security.tokens[0].token=token-a-demo `
  --sableos.security.tokens[0].type=USER `
  --sableos.security.tokens[1].id=user-b `
  --sableos.security.tokens[1].token=token-b-demo `
  --sableos.security.tokens[1].type=USER
```

## 3. 逐条验收场景映射（`TC-018-01` ~ `TC-018-07`）

### TC-018-01 · 真实协议增量与管理台（FR-001、FR-002、FR-003、SC-001）

- **前置**：
  - 使用生产路径的 `OpenAiChatModel`（经 `ProviderChatModelFactory` 装配、`internalToolExecutionEnabled(false)`）指向本地 JDK `HttpServer` OpenAI 兼容 SSE 协议桩。
  - 协议桩收到第 1 轮请求后：立即 flush 文本块 A（`"第一段正文"`）并阻塞在门闩 `gateB` 上；门闩放行后依次发送文本块 B（`"第二段正文"`）+ 工具调用 `t1`（`call_t1`）+ `[DONE]`；收到包含 `t1` 工具结果的第 2 轮请求后流式返回最终答复。
  - 对照组：配置无增量能力 Provider（如 `mock` 或测试用非流式 `ChatModel`）。
- **步骤**：
  1. 在管理台（或 HTTP SSE 客户端）携带 `user-a` 凭证向 `POST /api/v1/sessions/{id}/runs/stream` 发送消息。
  2. 在 `gateB` 尚未放行前，断言客户端/管理台 DOM 已渲染文本块 A（且 `seq` 单调递增、`RUN_ACCEPTED` 为 `seq=1`）。
  3. 放行 `gateB`，等待 `TEXT_DELTA(B)`、`TOOL_STARTED(call_t1)`、`TOOL_FINISHED(call_t1)` 与唯一 `RUN_TERMINAL(COMPLETED)`。
  4. 收到 `RUN_TERMINAL(COMPLETED)` 后立即调用 `GET /api/v1/sessions/{id}`。
  5. 对照组执行同一流程。
- **通过判据**：
  - 放行 `gateB` 前客户端已收到 A；A 与 B 均严格先于 `RUN_TERMINAL`；
  - 所有事件 `runId`/`sessionId`/`traceId` 一致、`seq` 严格递增；`TOOL_STARTED` 与 `TOOL_FINISHED` 共享 `call_t1`；
  - 紧随终态的 `GET /api/v1/sessions/{id}` 立即可读到完整持久化回复；
  - `t1` 仅执行 1 次（确认 `internalToolExecutionEnabled(false)` 未触发双重执行）；
  - 对照组整段正文一次性交付（`streaming: false`，未拆假增量），且 `TOOL_STARTED`/`TOOL_FINISHED`/`RUN_TERMINAL` 仍完整可见。

### TC-018-02 · 原同步入口回归（FR-001、SC-001）

- **前置**：固定会话与受控 Mock Provider，分别准备 32768 字符输入、32769 字符输入以及超过同步上限的可控阻塞样本。
- **步骤**：
  1. 调用既有同步端点 `POST /api/v1/sessions/{id}/messages` 发送 32768 字符消息。
  2. 发送 32769 字符消息。
  3. 发送触发超时样本（验证生产默认配置 `AgentCallExecutor.DEFAULT_TIMEOUT = 60s`，测试注入短超时断言 504 映射）。
- **通过判据**：
  - 32768 字符成功返回 HTTP `200` + 完整 5 字段 `ApiResponse` 信封（`code=0, message, data.reply, timestamp, traceId`）；
  - 32769 字符返回 HTTP `400` + 5 字段信封；
  - 超时返回 HTTP `504` + 5 字段信封，默认同步上限保持 60 秒配置不变。

### TC-018-03 · 终态与取消竞态（FR-003、FR-005、SC-002）

- **前置**：受控 Mock 分别覆盖四组路径：① 正常完成；② 吐出部分增量后抛异常；③ 越过截止时限；④ 吐出增量后进入一个阻塞在门闩 `toolGate` 上的工具调用。同一会话准备第二条后续消息。
- **步骤**：
  1. 分别运行 4 组样本；对样本 ④ 在工具阻塞期间并发发出 2 次 `POST /api/v1/runs/{runId}/cancel`，再释放 `toolGate`。
  2. 释放门闩后立即在同一会话发起第二条正常消息。
- **通过判据**：
  - 4 组运行各自只产生 **1 条** `RUN_TERMINAL` 事件（分别为 `COMPLETED`、`FAILED`、`TIMED_OUT`、`CANCELLED`）；
  - 失败/超时/取消样本中已推送的增量标记 `partialOutputIncomplete = true`；
  - 并发 2 次取消均返回 HTTP `200` 且收敛为同一个 `CANCELLED` 终态，取消后新启动的模型/工具步骤数为 `0`；
  - 阻塞期间已经启动的那个工具在 `tool_invocations` 中保留真实审计记录；
  - 第二条消息在第一条释放会话锁后按序写入并成功完成，无历史覆盖/脏写。

### TC-018-04 · 断线、查询与重启恢复（FR-006、SC-002）

- **前置**：
  - 组 1：正在运行的流式任务，推送文本块 A 后由门闩控制完成时机。
  - 组 2：正在运行的流式任务（`runs.status = 'RUNNING'`），在完成前模拟进程重启（关闭并重新启动 Spring 容器指向同一 SQLite 文件，触发 `RunStartupReconciler`）。
- **步骤**：
  1. 组 1 客户端收到 A 后主动断开 HTTP/SSE 连接，不发 cancel；放行门闩后多次调用 `GET /api/v1/runs/{runId}` 直至 `terminal=true`。
  2. 组 2 重启容器后调用 `GET /api/v1/runs/{runId}`。
- **通过判据**：
  - 组 1 断线不取消运行，同一 `runId` 最终收敛为 `COMPLETED`；多次查询不增加任何模型调用或工具副作用计数；
  - 组 2 重启后查询返回 `status = "FAILED"`、`terminalReason = "RESTART_INTERRUPTED"`，无悬空 `RUNNING` 态。

### TC-018-05 · 权限隔离与敏感摘要脱敏（FR-004、SC-003）

- **前置**：已验证用户 A（`token-a`）、已验证用户 B（`token-b`）、未认证调用方（无凭证）；用户 A 创建的受保护会话 `S_A`；受控工具输出中包含假密钥（例如 `sk-test-secret-1234567890abcdef` 与已配置的 `providers[0].api-key` 值）。
- **步骤**：
  1. 用户 A 向 `S_A` 发起流式运行，记录 `runId` 并消费完整事件流。
  2. 未认证调用方尝试：发起 `POST /sessions/{S_A}/runs/stream`、订阅 `GET /runs/{runId}/events`、查询 `GET /runs/{runId}`、取消 `POST /runs/{runId}/cancel`、以及旧入口 `GET /sessions/{S_A}`、`GET /sessions`、`POST /sessions/{S_A}/messages`、`DELETE /sessions/{S_A}`。
  3. 用户 B 以相同方式尝试上述全部新旧入口，并额外在 `POST /sessions` 请求体中伪造 `"userId": "user-a"` 或附带伪造头 `X-User-Id: user-a` 再试。
  4. 检查用户 A 收到的全部 SSE 帧、错误响应及管理台展示文本。
- **通过判据**：
  - 未认证调用方在所有新入口及 `S_A` 的旧读/写/删入口均返回 `401`（5 字段信封），`GET /sessions` 列表不包含 `S_A`；
  - 用户 B 在所有针对 `S_A` 与 `runId` 的新旧入口均返回 `403`，`GET /sessions` 列表不包含 `S_A`，伪造 `userId`/`X-User-Id` 无法获得 A 的会话所有权或访问权；
  - 用户 A 看到经筛选的 `TOOL_FINISHED` 安全摘要（`redacted = true`），所有 SSE 事件与错误体中假密钥与配置密钥出现次数为 **`0`**。

### TC-018-06 · 同链路多次运行对账（FR-007、SC-004）

- **前置**：同一会话 `S`，同一合法入站 W3C `traceparent`（固定 `trace-id = 4bf92f3577b34da6a3ce929d0e0e4736`）。
- **步骤**：
  1. 携带上述同一 `traceparent`，向会话 `S` 连续完成两次独立运行 `run1` 和 `run2`；每次运行各包含至少 2 次模型调用和 1 次带不同 `toolCallId`（`call_r1_1`、`call_r2_1`）的工具调用。
  2. 重启服务（或重建指向同一 SQLite 文件的上下文）。
  3. 分别调用 `GET /api/v1/runs/{run1}/audit` 与 `GET /api/v1/runs/{run2}/audit`（并直查数据库 `llm_calls` / `tool_invocations`）。
  4. 验证 V8 前插入的一条 `run_id IS NULL` 历史审计行能标明 `runAssociationAvailable = false`。
- **通过判据**：
  - `run1 != run2`，两者拥有相同的 `sessionId` 和 `traceId`；
  - 重启后按 `run1` 查询仅返回 `run1` 的模型调用与 `call_r1_1`，按 `run2` 查询仅返回 `run2` 的模型调用与 `call_r2_1`；
  - 工具事件中的 `toolCallId` 与审计行 `tool_call_id` 1:1 精确对账，串账次数为 **`0`**；
  - 历史无关联行明确标识 `runAssociationAvailable = false`。

### TC-018-07 · 排队和断线计入总时限（FR-005、FR-006、SC-002）

- **前置**：向 `RunCoordinator` 注入可控 `MutableClock`（初始时刻 `T0`），配置普通流式默认时限 60 秒；同一会话先发起运行 R1 占据 `sessionLock`。
- **步骤**：
  1. 在 `T0` 受理同一会话的流式运行 R2（固化 `deadlineAt = T0 + 60s`），此时 R2 排队等待 `sessionLock`。
  2. 将 `MutableClock` 推进至 `T0 + 25s`，释放 R1 令 R2 获取锁开始执行（模型/工具等待门闩）。
  3. 确认 R2 已启动后主动断开客户端 SSE 订阅连接。
  4. 将 `MutableClock` 推进至 `T0 + 60s`（受理后满 60 秒，距离真正启动仅 35 秒），触发截止判定。
  5. 通过 `GET /api/v1/runs/{R2}` 查询结果并释放门闩，检查新工具启动数。
- **通过判据**：
  - 排队耗去的 25 秒已计入总时限，断线未重置计时；
  - R2 在 `T0 + 60s` 准时进入唯一终态 `TIMED_OUT`（`terminalReason = "DEADLINE_EXCEEDED"`）；
  - 超时之后新启动的工具调用数为 **`0`**，仅产生 1 个终态。

## 4. H2 跨功能回归清单

实现完成后必须随 `mvn -B clean verify` 与集成回归一起验证并留证于 `acceptance-report.md`：

1. **017 显式新建会话回归**：`POST /api/v1/sessions` 的 `newConversation=true`、粘性会话与归档契约全绿。
2. **原同步入口回归**：`SessionApiControllerTest`、`AgentCallExecutorTest`、`GlobalExceptionHandlerTest`、`ApiResponseTest` 全绿。
3. **CLI 与管理台固定会话回归**：`CliChannel`、`AgentApiControllerTest`（`GET/POST /api/v1/agents/{name}/session*`）全绿。
4. **架构与质量门禁**：`ArchitectureTest`（`core` 零反向依赖、无环）、`ToolSandboxWiringTest`、`ObservabilityConfigTest`（全容器唯一 `TaskDecorator`）、Spotless / Checkstyle / PMD(P3C) / SpotBugs 与 CI 独立 OWASP Dependency-Check 全绿。
