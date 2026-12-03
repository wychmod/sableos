# 验收报告：018 流式输出与运行进度

**路线图**：01 · 018 流式输出与运行进度  
**规格**：`specs/018-live-run-events/`  
**分支**：`cursor/018-live-run-events-ab80`  
**日期**：2026-12-03  
**环境**：OpenJDK 21.0.13.0.3，Apache Maven 3.8.7，Linux  
**提交**：见本文件末尾「提交」一节（验收材料与实现在同一提交）。

## H0 开工与依赖

017 显式新建会话已在 main（PR #19）落地。本项没有重做 017。Flyway 在 V7 之后只追加 SQLite 与 PostgreSQL 的 `V8__runs_and_audit_run_id.sql`。没有新 Maven 模块，没有新第三方依赖。

交付范围是规格里的运行、SSE、最小认证、审计关联和管理台两个入口。`WAITING_INPUT` 只保留状态和重启时不收敛，本项不产生人工等待。

## H1 设计保真

对照 `spec.md`、`plan.md`、`data-model.md`、`research.md`、`quickstart.md` 和 `contracts/` 实现。已知偏差：

- 计划写 OpenAI 增量走 `OpenAiChatModel.stream`。在 Spring Framework 6.2.19 上，`JdkClientHttpConnector` 使用 `BodyHandlers.ofPublisher()`，读分块 SSE 会停在 `chunked transfer encoding, state: READING_LENGTH`。实际增量改由 `SpringAiProviderServiceImpl.streamOpenAi` 用 JDK `HttpClient` 的 `BodyHandlers.ofInputStream()` 读取。`ProviderChatModelFactory` 仍为 OpenAI 装配了 `webClientBuilder(JdkClientHttpConnector)`，并保持 `internalToolExecutionEnabled(false)`。`OpenAiStreamingIT` 证明第一段在第二段放行前已经回调，`streaming=true`，工具 id 为 `call_t1`。
- 计划文件树里的 `onTextDelta(String)` 与契约 `onTextDelta(String, boolean)` 不一致。实现跟契约。
- Mock 在同一会话里看到 `Tool[save_memory]:` 后不再发工具调用。同会话第二次运行仍有自己的模型审计，工具行留在第一次运行。这是既有 mock 脚本，不是新的串账。

## H2 跨功能回归

`mvn -B clean verify` 全绿（默认排除 `@Tag("integration")`，本地跳过 OWASP）。模块实跑数：

| 模块 | Tests run | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- |
| sableos-core | 215 | 0 | 0 | 0 |
| sableos-provider | 30 | 0 | 0 | 0 |
| sableos-tool | 212 | 0 | 0 | 0 |
| sableos-storage | 68 | 0 | 0 | 0 |
| sableos-memory | 42 | 0 | 0 | 0 |
| sableos-channel-cli | 2 | 0 | 0 | 0 |
| sableos-web | 119 | 0 | 0 | 0 |
| sableos-cli | 10 | 0 | 0 | 0 |
| sableos-boot | 53 | 0 | 0 | 0 |

合计 751（评审修复后新增 3 项回归）。其中包括 `LegacySessionRegressionIT` 所在模块之外的 017 回归 `ExplicitNewSessionHttpTest`（7，在 boot 的 53 里）、`SessionApiControllerTest`（13）、`AgentCallExecutorTest`（4）、`GlobalExceptionHandlerTest`、`ArchitectureTest`。

`LegacySessionRegressionIT`：1，`newConversation=true` 仍打开另一条空会话。

## H3 依赖核实

没有新增依赖。`spring-ai-openai` 仍是父 POM 锁定的 1.1.8。分块 SSE 的实测结论见 H1：WebClient publisher 读不到增量，JDK `HttpClient` InputStream 可以。同步 `chat()` 仍走 `model.call()`。

## H4 全局不变量

- core 不依赖其他 `com.sableos.*` 模块。`ArchitectureTest` 在 `mvn verify` 中通过。
- 工具仍只由 `ReActLoop` + `ToolExecutor` 执行，OpenAI 装配保持 `internalToolExecutionEnabled(false)`。
- trace / run id 不用 `UUID.randomUUID()`。`RunIds` 使用 `ThreadLocalRandom`，并保留方法级 `PREDICTABLE_RANDOM` 抑制。
- 跨线程走 `RuntimeContextSnapshot`，没有第二个 `TaskDecorator`。无上下文时包装后的任务不安装空链路（`TraceTaskDecoratorTest`）。
- 会话 id 仍只在 `SessionManager.sessionId` 拼接。已认证 Web 创建使用 `principal.id()`，忽略请求体 `userId` 和 `X-User-Id`。
- 日志 CRLF 净化保持 `replaceAll("[\r\n]", "_")`。
- 生产 `sableos.security.mode` 为 `enforced`。Surefire 系统属性把既有无认证测试保持在 `unauthenticated-local`。

## H5 实现质量

`mvn -B clean verify`：BUILD SUCCESS。耗时约 1 分 30 秒。Spotless、Checkstyle、PMD、SpotBugs 通过。OWASP Dependency-Check 按仓库约定本地跳过（`Skipping dependency-check`），以 CI 独立 job 为准。

集成命令（在 quickstart 类名上加了 `RunRestartIT`，并加 `-am`，因为依赖模块没有安装到本地仓库）：

```bash
mvn -B test -pl sableos-boot,sableos-web,sableos-provider,sableos-storage -am \
  -DexcludedGroups= -Dgroups=integration \
  -Dtest='*RunEventsIT,*OpenAiStreamingIT,*RunSecurityIT,*RunAuditReconciliationIT,*RunDeadlineIT,*LegacySessionRegressionIT,*RunRestartIT'
```

BUILD SUCCESS。实跑：

| 类 | Tests run | 结果 |
| --- | --- | --- |
| `OpenAiStreamingIT` | 2 | 0 失败 |
| `RunSecurityIT` | 1 | 0 失败 |
| `RunDeadlineIT` | 1 | 0 失败 |
| `RunRestartIT` | 1 | 0 失败 |
| `RunEventsIT` | 9 | 0 失败 |
| `LegacySessionRegressionIT` | 1 | 0 失败 |
| `RunAuditReconciliationIT` | 1 | 0 失败 |

provider 模块合计 2，boot 模块合计 12。Failures 0，Errors 0，Skipped 0。

## H6 用例证据

| 用例 | 证据 | 适用说明 |
| --- | --- | --- |
| TC-018-01 | `OpenAiStreamingIT.firstChunkIsVisibleBeforeLaterChunks`：门闩放行前已有「第一段正文」，放行后才有「第二段正文」和 `call_t1`，`streaming=true`，请求 1 次。`nonOpenAiProviderDeliversWholeText`：`streaming=false`。`RunEventsIT.mockStreamPublishesToolAndTerminalEvents`：`RUN_ACCEPTED` seq=1，工具成对，唯一 `RUN_TERMINAL`，终态后会话可读。浏览器打开 `http://127.0.0.1:18080/admin/sessions`，填入 Bearer 后创建 `web:user-a:mock-agent`，发送「记住：管理台流式」，进度区出现「已完成」、`save_memory`「执行成功」和正文，历史 4 条已落库。Agent 详情「会话」页签显示固定会话 `admin:console:mock-agent`。 | 管理台这次走的是 mock，正文整段到达。分段 A 早于 B 的浏览器 DOM 没有另搭协议桩页面，协议断言在 `OpenAiStreamingIT`。 |
| TC-018-02 | `RunEventsIT.syncBoundaryKeepsFiveFieldEnvelope`：32768 字返回 200 和五字段信封。`syncEntryKeepsEnvelopeAndLengthLimit`：32769 返回 400 五字段。`AgentCallExecutorTest`：默认超时是 60 秒，注入 100 毫秒得到 `AgentTimeoutException`。`GlobalExceptionHandlerTest` 映射 504。 | 没有真等 60 秒的 HTTP 样本。 |
| TC-018-03 | `AgentServiceRunTest`：完成会保存，失败为 `FAILED`/`INTERNAL_ERROR` 且 `partialOutputIncomplete=true` 并不写历史，取消后再发下一条只保存一次，排队满 60 秒为 `TIMED_OUT`/`DEADLINE_EXCEEDED`。`RunCoordinatorTest`：两次取消同一个 `CANCELLED`，终态事件 1 条。 | 没有在 HTTP 层挂一个会挡住的工具门闩。取消后的新步骤和历史顺序在 `AgentService` 单测里。 |
| TC-018-04 | 状态查询前后 `llmCalls` 条数不变（`streamRedactsCredentialAndStatusQueryDoesNotReplay`）。`RunRestartIT` 关闭容器再启动：`RUNNING` 且 `lastSeq=2` 变为 `FAILED`/`RESTART_INTERRUPTED`/`partialOutputIncomplete=true`；`WAITING_INPUT` 保持非终态。 | 断线不取消由受理时固定的 `deadlineAt` 保证，查询不重跑已在 IT 里核对。 |
| TC-018-05 | 匿名对运行、事件、审计、取消和旧的读、写、删返回 401，列表不含该会话。用户 B 同样入口返回 403，列表不含该会话。伪造 `userId` 与 `X-User-Id: user-a` 得到 `web:user-b:mock-agent`。假密钥 `sk-test-secret-1234567890abcdef` 不出现在 SSE 里，正文里有 `[REDACTED]`。`SensitiveDataSanitizerTest` 覆盖配置密钥、Bearer 和长度上限。 | 新会话用 `newConversation=true`，避免粘性历史把后续样本变成「已经记住」。 |
| TC-018-06 | 同一 `traceparent`（trace-id `4bf92f3577b34da6a3ce929d0e0e4736`）连续两次运行，`runId` 不同、`sessionId` 和 `traceId` 相同，模型审计 id 不交叉。第一次工具 `mock-call-1` 的 `runId` 属于第一次。`RunAuditReconciliationIT`：`run_id` 为空时 `runAssociationAvailable=false`。 | 同会话第二次不再调用工具，原因见 H1。 |
| TC-018-07 | `RunCoordinatorTest.queueTimeCountsTowardDeadline`：推进 25 秒后进入 RUNNING，再推进 35 秒为唯一 `TIMED_OUT`/`DEADLINE_EXCEEDED`。`RunDeadlineIT` 在受理后 60 秒扫描得到同一终态。`AgentServiceRunTest` 在截止后不再保存。 | 断线不重置计时，因为截止时间在 `accept` 时写入，查询和取消订阅都不改它。 |

## 条件与后续

- 首版单实例。事件不回放，断线后靠 `GET /api/v1/runs/{runId}`。
- `WAITING_INPUT` 不在本项产生。重启不碰它。
- DashScope 与 mock 不伪造正文增量。
- HMAC 规范串是 `principal\nroles\ntimestamp`，时间窗 ±300 秒。
- 本地没有跑 OWASP；CI 的 dependency-check job 仍是依赖 CVE 门禁。
- 019–034 未开始。路线图只更新了第 01 项和顶部完成数。

## 评审修复（2026-12-03 复核）

独立复核在本 PR 内实测出以下缺陷，已修复并补回归测试：

| 严重度 | 缺陷 | 修复 | 回归用例 |
| --- | --- | --- | --- |
| P0 | SSE 端点握手前的 400/401/403/404 在 `Accept: text/event-stream` 下变成 500 空体：异常处理器让 MVC 自行协商 Content-Type，找不到可产出的 `text/event-stream` 抛 `HttpMediaTypeNotAcceptableException` | `GlobalExceptionHandler.error()` 显式 `.contentType(application/json)` | `RunEventsIT.preHandshakeErrorsKeepFiveFieldEnvelopeUnderSseAccept` |
| P0 | 固定控制台会话 `admin:console:<agent>` 被第一个登录用户 `bindOwnerIfAbsent` 私有化，第二个用户 GET 403、流式 500 | 新增 `SessionOwners.CONSOLE` 哨兵 + `SessionManager.ensureSharedOwner` + `AdminConsoleSession` 收口；授权侧识别共享控制台 | `RunEventsIT.fixedConsoleSessionIsSharedAcrossAuthenticatedPrincipals`、`AccessAuthorizerTest` 2 例 |
| P1 | Agent 已注销时 `AgentService.process` 在进入 `runLocked` 前抛异常，运行悬在 `ACCEPTED` 直到 60 秒看门狗收成 `TIMED_OUT`/`DEADLINE_EXCEEDED`（原因错误、延迟 60 秒） | 失败兜底上移到 `process` 全段，异常路径立即 `fail` | `AgentServiceRunTest.unregisteredAgentFailsImmediatelyInsteadOfWaitingForTheDeadline` |
| P1 | `RunEventBus` 的订阅列表移空后不删除，按 runId 的 map 随运行次数无界增长（单实例长跑内存泄露） | `subscribe`/`detach`/溢出统一走 `compute`，空表即移除；删除无调用方的 `closeRun` | 既有 `RunCoordinatorTest` 覆盖分发；`ArchitectureTest` 通过 |
| P1 | 默认 `security.mode=enforced` + 空 `tokens` 时 Web 入口全部 401、而 Agent 管理面仍匿名可写，README 未说明 | README 新增「认证与默认安全模式」：必须配 token 或显式 `unauthenticated-local`；写明 Agent CRUD / 白名单不在 018 认证范围 | 文档口径 + `RunEventsIT` 既有 401 用例 |

复核同时确认：`mvn -B clean verify` 748 项、7 个集成类 13 项用例全绿（与上表一致），管理台构建产物与 `index.html` 引用一致。

## 提交

实现、测试、管理台构建产物和本报告的主体在 `1b4bbde6e1ce11f5ba4cb665c5dc8906d8579582`。本段补上该哈希。
