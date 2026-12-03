# Implementation Plan: 流式输出与运行进度

**Branch**: `018-live-run-events` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/018-live-run-events/spec.md`

## Summary

把 SableOS 的单次 Agent 执行从「运行结束才返回整段文本」升级为**可观测、可取消、可对账的一等运行模型（Run + RunEvent）**：在 `sableos-core` 建立可复用的 `com.sableos.core.run` 运行编排与事件抽象（单终态 CAS、可注入 `Clock`、排队+执行合算 60 秒截止、跨线程 `RuntimeContextSnapshot`）以及 `com.sableos.core.security` 可信身份/对象授权/敏感脱敏底座；在 `sableos-provider` 为现有 OpenAI 兼容适配器（`OpenAiChatModel`）补齐真实流式增量（继续强制 `internalToolExecutionEnabled(false)`，无增量 Provider 整段交付不伪造分段）；在 `sableos-storage` 通过 Flyway `V8` 落地 `runs` 表并为 `llm_calls` / `tool_invocations` / `sessions` 补齐 `run_id`、`tool_call_id`、`owner_principal_id` 与 `visibility`；在 `sableos-web` 提供独立的 SSE 流式运行、状态查询与幂等取消端点，并在管理台 Vue 页面逐步呈现文字增量、经筛选的工具进度和终态控制，同时保持既有同步入口、5 字段响应信封、32KB 校验与 60 秒 504 回归全绿。

技术路径：全部落地在既有 9 个 Maven 模块内（不新增模块）；`core` 仅定义接口、值对象与编排逻辑（严守 `ArchitectureTest` 依赖方向）；`provider` 内部桥接 `OpenAiChatModel.stream(...)` 的 `Flux<ChatResponse>` 到虚拟线程回调（不向 `core`/`web` 泄漏 Reactor）；`storage` 以双轨 Flyway `V8` + JPA 实现 `RunStore` 与审计扩展；`web` 复用单容器唯一的 `TraceTaskDecorator`（升级传播 `RuntimeContextSnapshot`）并提供 `SseEmitter` 交付与 `AuthenticationFilter`；`boot` 做装配与启动期孤儿运行收敛。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。受阿里 P3C 挂载的 PMD 6.55（`targetJdk=17`）解析限制，代码禁用 Java 18–21 语法糖（如 record patterns、pattern matching `switch`）；Java 17 的 `record` 与 `sealed` 允许使用。

**Primary Dependencies**:
- Spring Boot `3.5.16`（EOL 过渡线，本规格不升 Boot 4）
- Spring AI `1.1.8`（`spring-ai-openai`，已传递 `spring-webflux` 6.2.19 提供 `WebClient` + `JdkClientHttpConnector`；零新增第三方依赖）
- Spring AI Alibaba `1.1.2.4-security-fix`（DashScope 保持显式构造与 `internalToolExecutionEnabled(false)`）
- Spring Data JPA + Flyway（SQLite JDBC `3.53.4.0` 默认档 / PostgreSQL `42.7.12` 部署档）
- springdoc `2.8.17` / swagger-ui `5.32.13`
- 管理台：Vue 3.5 + Vite 6 + TypeScript 5.7（手工 `npm ci && npm run build` 产出于 `sableos-web/src/main/resources/static/admin/`，不在 Maven 构建链内）

**Storage**: Flyway 双轨迁移 **`V8__runs_and_audit_run_id.sql`**（`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/`），`ddl-auto=none`：
- 新增 `runs` 表（运行状态、所有权、截止时间、终态原因、未完成标志、事件序号水位）
- `ALTER TABLE llm_calls` 新增 `run_id`、`attempt_index` 及索引
- `ALTER TABLE tool_invocations` 新增 `run_id`、`tool_call_id`、`execution_mode` 及索引
- `ALTER TABLE sessions` 新增 `owner_principal_id`、`visibility`、`history_version` 及组合索引 `idx_sessions_owner_profile_status_active`

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvc` / 真实端口 `WebEnvironment.RANDOM_PORT` + JDK `HttpServer` 本地 OpenAI 协议测试桩（可控分块放行、延迟、断流）+ 可注入可变 `Clock` + Playwright/无头浏览器或前端 Vitest/E2E 验证管理台流式展示。集成用例沿用 `@Tag("integration")` 并在 H5 阶段按 `-DexcludedGroups= -Dgroups=integration` 显式实跑。

**Target Platform**: Linux / Windows / macOS 单实例单二进制 fat JAR（虚拟线程并发）。

**Project Type**: Maven 9 模块单体应用 + 内嵌 Vue 3 管理台 SPA。

**Performance Goals**:
- 首个文本增量到达管理台的端到端开销（不含上游模型首字延迟）< 50ms；上游尚未发送后续分段时首段已在前端可见（SC-001）
- 单订阅者有界队列（默认 256 条）非阻塞 `offer`，慢消费者或断线对其他会话零阻塞（Edge Case 4）
- 并发取消与查询响应 P95 < 100ms（状态查询纯读库/内存，零模型/工具重跑）

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 不得依赖任何其他 `com.sableos.*` 模块；模块切片无环；禁 `java.util.logging`；`@Tool` 必经 `Sandbox.enforce(...)`
- **JPA 扫描唯一归属**：`SableOsRuntime`（`sableos-cli`）仍是 `@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")` 的唯一持有者
- **单 `TaskDecorator` 约束**：全容器只保留 `ObservabilityConfig` 注册的 `TraceTaskDecorator`（扩展为传播 `RuntimeContextSnapshot`），严禁注册第二个 `TaskDecorator` bean
- **JDK 21 虚拟线程锁纪律**：绝不在 `synchronized` 块内执行任何阻塞操作（JDBC、HTTP/LLM、SSE 写、文件、锁等待），全部使用 `ReentrantLock` / 分条 `ReentrantLock`
- **上下文传播纪律**：严禁使用 `InheritableThreadLocal` 或依赖 Logback MDC 自动继承；跨线程一律 `RuntimeContextSnapshot` 显式捕获、安装并在 `finally` 恢复原值
- **Spring AI 只用一半**：流式与同步路径均强制 `internalToolExecutionEnabled(false)`，`ToolSchemaAdapter.call()` 无条件抛 `IllegalStateException`，工具调度权唯一归 `ReActLoop` + `ToolExecutor`
- **日志与信封卫生**：所有用户可控字符串入日志前保持 `String.replaceAll("[\r\n]", "_")` 形态（兼容 findsecbugs）并经 `SensitiveDataSanitizer` 脱敏；同步与 JSON 错误响应恒为 5 字段 `ApiResponse`（不加 `@JsonInclude(NON_NULL)`）
- **零新增模块、零新增第三方依赖**

**Scale/Scope**: 1 套核心运行抽象（`com.sableos.core.run`）+ 1 套可信身份与脱敏底座（`com.sableos.core.security`）+ 1 个 Flyway 双轨迁移（`V8`）+ 5 个新/扩展 Web 端点 + 1 套管理台 SSE 进度组件；覆盖 7 个必验验收用例（`TC-018-01` ~ `TC-018-07`）与前序 H2 回归。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0 前置核查（Pre-Design）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 锁定 JDK 21 + Spring Boot 3.5.16，沿用现有 9 模块不新增模块，高并发继续使用虚拟线程；不引入 Java 18–21 新语法以通过 PMD 6.55 |
| II. 自实现 ReAct | ✅ | 流式增量、工具进度事件、取消点检查全部内建于 `sableos-core` 的 `ReActLoop`，不引入 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ | `OpenAiChatModel.stream(...)` 与 `call(...)` 均显式设置 `internalToolExecutionEnabled(false)`；`ToolSchemaAdapter.call()` 继续拒绝执行；工具调用仍唯一经 `ReActLoop` + `ToolExecutor` |
| IV. Provider 显式映射 | ✅ | 流式能力判定基于 `ProviderChatModelFactory` 显式映射表与声明类型（`openai` 支持真实流式，`dashscope`/`mock` 首版走非流式回落），无任何 classpath scanning |
| V. Tool 单模块 + Agent 目录归 core | ✅ | 不拆分 `sableos-tool`，不将 `AGENT.md` 当成 Tool；新增运行与安全抽象均落 `sableos-core` |
| VI. 审计 day one 落库 | ✅ | `llm_calls` 与 `tool_invocations` 经 Flyway `V8` 持久化 `run_id` / `attempt_index` / `tool_call_id` / `execution_mode`，失败/取消/超时已发生调用仍落库可对账 |
| VII. Sandbox 接口先行 | ✅ | 不触碰 `Sandbox` / `WhitelistSandbox` 白名单逻辑，不使用 `SecurityManager`；工具执行依然经过既有 `Sandbox.enforce(...)` |
| VIII. 范围收敛 | ⚠️ 需说明 | `spec.md` FR-004 明确要求本规格落地最小可信身份校验、对象级会话/运行授权（`401/403`）与敏感摘要过滤，同时明确不包含多租户/SSO/完整审计查询台（仅预留扩展点）。详述见 Complexity Tracking |
| IX. 每个 US 可演示 | ✅ | US-1（真实 OpenAI 协议增量 + 管理台展示 + 脱敏摘要）与 US-2（四终态 + 并发取消 + 断线查询 + 重启收敛）各具独立自动化验收与演示路径 |

### Phase 1 详细设计复核（Post-Design）

| 核查项 | 复核结论 | 依据 |
| --- | --- | --- |
| Memory 是否与 Session 合并？ | ✅ 未合并 | `sessions` 仅新增 `owner_principal_id`/`visibility`/`history_version`；`MemoryService` / `MEMORY.md` 完全独立不变 |
| Tool 是否被拆成多模块？ | ✅ 未拆分 | 仍保持唯一 `sableos-tool` 模块，仅扩展 `ToolInvocationAuditor` 与 `ToolExecutor` |
| Agent 目录是否被当成 Tool？ | ✅ 未混淆 | `ContextLoader` / `AgentLoader` 不受影响 |
| 是否启用了 Spring AI 自动 tool 执行？ | ✅ 已禁用 | `OpenAiChatOptions` 默认与单次构建双处强制 `internalToolExecutionEnabled(false)`，`ToolSchemaAdapter.call()` 作为最后防线 |
| Reactor 是否泄漏出 `sableos-provider`？ | ✅ 未泄漏 | `Flux<ChatResponse>` 在 `SpringAiProviderServiceImpl.chatStream` 内部用有界队列 + `Disposable` 桥接为同步阻塞消费，`sableos-core` / `sableos-web` 零 Reactor 依赖 |
| 响应信封与 `GlobalExceptionHandler` 契约漂移？ | ⚠️ 需记录 | `GlobalExceptionHandler` 新增 `401`/`403`（仍用 5 字段 `ApiResponse`）；流式端点在 HTTP `200 text/event-stream` 成功握手后走 SSE 帧流，握手前错误仍走 5 字段 `ApiResponse`。详见 Complexity Tracking |

**Verdict**: PASS（两项受控扩展均已落入 Complexity Tracking，并严格符合 `spec.md` FR-001/FR-004 与跨特性基线约定）。

## Project Structure

### Documentation (this feature)

```text
specs/018-live-run-events/
├── spec.md                              # 已存在（本阶段只读）
├── plan.md                              # 本文件
├── research.md                          # Phase 0 技术决策（D-01 ~ D-10）
├── data-model.md                        # Flyway V8 双轨 DDL、实体与状态机
├── quickstart.md                        # TC-018-01 ~ TC-018-07 与 H2 回归验证手册
└── contracts/
    ├── run-events-and-core.md           # com.sableos.core.{run,security,provider,tool} 精确契约
    └── rest-sse-api.md                  # REST/SSE 端点、401/403、旧入口回归与前端消费契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── security/
│   ├── Principal.java                   # 新增：可信调用者主体（id / type / roles / allowedAgents）
│   ├── PrincipalType.java               # 新增：USER / ADMIN / SERVICE / LOCAL_OPERATOR / ANONYMOUS
│   ├── PrincipalContext.java            # 新增：普通 ThreadLocal<Principal> + Scope（禁 InheritableThreadLocal）
│   ├── AuthenticationResolver.java      # 新增：可信身份解析接口（Bearer / HMAC 网关头 / mTLS）
│   ├── AccessAuthorizer.java            # 新增：会话/运行对象授权校验（含旧入口保护受保护会话）
│   ├── SessionVisibility.java           # 新增：PROTECTED / UNPROTECTED
│   ├── UnauthenticatedException.java    # 新增：→ HTTP 401
│   ├── ForbiddenException.java          # 新增：→ HTTP 403
│   └── SensitiveDataSanitizer.java      # 新增：凭据正则+已配密钥脱敏、工具安全摘要、CRLF 净化
├── run/
│   ├── RunStatus.java                   # 新增：ACCEPTED / RUNNING / WAITING_INPUT / COMPLETED / FAILED / TIMED_OUT / CANCELLED
│   ├── RunEventType.java                # 新增：RUN_ACCEPTED / TEXT_DELTA / TOOL_STARTED / TOOL_FINISHED / RUN_WAITING / RUN_RESUMED / RECOVERY_STAGE / RUN_TERMINAL
│   ├── RunMode.java                     # 新增：NORMAL / PREFLIGHT
│   ├── RunEvent.java                    # 新增：运行事件不可变 record
│   ├── RunEventSink.java                # 新增：事件发布口（供 ReActLoop / Provider / ToolExecutor 写入）
│   ├── RunEventSubscriber.java          # 新增：有界队列订阅者接口
│   ├── RunEventBus.java                 # 新增：per-run 非阻塞有界分发与断线隔离
│   ├── CancellationToken.java           # 新增：原子取消标志 + 一次性中断回调（含流式 HTTP dispose）
│   ├── RunContext.java                  # 新增：ThreadLocal<RunContext>（runId / parentRunId / entryPoint / deadlineAt / token / sink / mode）
│   ├── RuntimeContextSnapshot.java      # 新增：跨线程五合一快照（Trace + Profile + ToolExecution + Principal + Run）
│   ├── RunRecord.java                   # 新增：运行领域持久化视图 record
│   ├── RunStore.java                    # 新增：core 持久化契约（含条件 CAS 终态更新与重启孤儿收敛）
│   ├── RunAuditReader.java              # 新增：按 runId 读取 llm_calls / tool_invocations 审计对账契约
│   ├── RunCoordinator.java              # 新增：运行受理、60s 总时限调度（可注入 Clock）、单终态 CAS、幂等取消
│   ├── RunCancelledException.java       # 新增：取消中断信号（内部收敛为 CANCELLED 终态）
│   └── RunTimedOutException.java        # 新增：超时中断信号（内部收敛为 TIMED_OUT 终态）
├── provider/
│   ├── ProviderService.java             # 修改：追加 default chatStream(...)（保持 chat(...) 向后兼容）
│   ├── StreamDeltaConsumer.java         # 新增：@FunctionalInterface onTextDelta(String)
│   ├── LlmCallAuditEntry.java           # 新增：带 runId / attemptIndex 的审计值对象
│   └── LlmCallAuditor.java              # 修改：追加 default record(LlmCallAuditEntry)（保留 7 参原签名）
├── tool/
│   ├── ToolExecutionMode.java           # 新增：REAL / SIMULATED / SKIPPED / DENIED
│   ├── ToolInvocationAuditEntry.java    # 新增：带 runId / toolCallId / executionMode 的审计值对象
│   ├── ToolInvocationAuditor.java       # 修改：追加 default record(ToolInvocationAuditEntry)（保留 7 参原签名）
│   └── ToolExecutor.java                # 修改：执行前后发布 TOOL_STARTED / TOOL_FINISHED 安全摘要并落 runId / toolCallId
├── session/
│   ├── Session.java                     # 修改：增加 ownerPrincipalId / visibility / historyVersion（保留原构造与 rehydrate 重载）
│   └── SessionManager.java              # 修改：追加带 ownerPrincipalId + visibility 的打开/过滤查询默认方法
├── react/
│   └── ReActLoop.java                   # 修改：检查 CancellationToken/deadline，流式路径调用 chatStream，发布文本与工具事件
└── agent/
    └── AgentService.java                # 修改：支持 RunContext 下可超时中断的 tryLock 排队（计入总截止时间）、完成后先落库再发 COMPLETED、未完成不脏写会话

sableos-provider/src/main/java/com/sableos/provider/
├── ProviderChatModelFactory.java        # 修改：OpenAiApi 同时装配 webClientBuilder(JdkClientHttpConnector)，保持 internalToolExecutionEnabled(false)
└── SpringAiProviderServiceImpl.java     # 修改：实现 chatStream(...)，OpenAI 真流式 + Disposable 取消钩子 + streamUsage(true)；非流式 Provider 整段交付不拆假增量；审计落 runId / attemptIndex

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V8__runs_and_audit_run_id.sql      # 新增：runs 表 + llm_calls/tool_invocations/sessions 扩列与索引
│   └── postgresql/V8__runs_and_audit_run_id.sql  # 新增：PostgreSQL 等价 DDL
└── java/com/sableos/storage/
    ├── RunEntity.java                   # 新增：runs 表 JPA 映射（Persistable<String>）
    ├── RunRepository.java               # 新增：条件 CAS 终态更新 + 启动期孤儿收敛 SQL
    ├── JpaRunStore.java                 # 新增：RunStore 实现
    ├── JpaRunAuditReader.java           # 新增：RunAuditReader 实现（按 runId 精确查询，旧行标示关联不可用）
    ├── LlmCall.java                     # 修改：映射 run_id / attempt_index
    ├── LlmCallRepository.java           # 修改：+findByRunIdOrderByIdAsc
    ├── JpaLlmCallAuditor.java           # 修改：实现 LlmCallAuditEntry 重载 + RunContext 兜底
    ├── ToolInvocation.java              # 修改：映射 run_id / tool_call_id / execution_mode
    ├── ToolInvocationRepository.java    # 修改：+findByRunIdOrderByIdAsc / findByRunIdAndToolCallId
    ├── JpaToolInvocationAuditor.java    # 修改：实现 ToolInvocationAuditEntry 重载 + RunContext 兜底
    ├── SessionEntity.java               # 修改：映射 owner_principal_id / visibility / history_version
    ├── SessionRepository.java           # 修改：支持按 owner/visibility 过滤列表与带权限字段 insertIfAbsent
    └── JpaSessionManager.java           # 修改：持久化并回水 ownerPrincipalId / visibility / historyVersion

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java          # 修改：新增 UnauthenticatedException(401) 与 ForbiddenException(403)
├── security/
│   ├── SecurityProperties.java          # 新增：sableos.security.*（mode / tokens / gateway / mtls）
│   ├── WebAuthenticationResolver.java   # 新增：Bearer / HMAC 签名网关头 / mTLS 主体解析
│   ├── AuthenticationFilter.java        # 新增：OncePerRequestFilter（紧随 TraceFilter，装填与清理 PrincipalContext）
│   └── SecurityWebConfiguration.java    # 新增：注册 AuthenticationFilter（order = TraceFilter + 1）
└── api/
    ├── RunApiController.java            # 新增：POST /sessions/{id}/runs/stream、POST /agents/{name}/session/runs/stream、GET /runs/{runId}、GET /runs/{runId}/events、GET /runs/{runId}/audit、POST /runs/{runId}/cancel
    ├── SessionApiController.java        # 修改：接入 AccessAuthorizer，保护 protected 会话并过滤列表；同步发送复用原 5 字段信封与 60s 504
    ├── AgentApiController.java          # 修改：固定会话接入受保护会话权限核验
    ├── AgentCallExecutor.java           # 修改：保持同步 60s 504 契约，并为同步调用绑定 RunContext（entryPoint=web_sync）以落 run_id 审计
    ├── ApiConfiguration.java            # 修改：配置运行执行器、RunEventBus、SseEmitter 调度参数
    └── dto/{StartRunRequest,RunStatusView,RunCancelView,RunAuditView,LlmCallAuditView,ToolInvocationAuditView}.java

sableos-boot/src/main/java/com/sableos/boot/
├── observability/TraceTaskDecorator.java # 修改：升级为通过 RuntimeContextSnapshot.capture().wrapRunnable(...) 传播全部上下文（仍是唯一 TaskDecorator）
├── run/RunConfiguration.java            # 新增：装配 RunStore / RunAuditReader / RunCoordinator / RunStartupReconciler / SensitiveDataSanitizer / AccessAuthorizer
└── resources/application.yaml           # 修改：新增 sableos.run.* 与 sableos.security.* 默认配置项

sableos-web/src/main/frontend/src/
├── api/sse.ts                           # 新增：POST fetch 流式 SSE 解析器（跳过未知非终态事件、支持断线查询）
├── api/client.ts                        # 修改：支持配置/携带 Bearer 凭证（面向认证部署）
├── api/endpoints.ts                     # 修改：+streamSessionRun / streamAgentSessionRun / getRunStatus / cancelRun
├── types/api.ts                         # 修改：+RunEvent / RunStatusView / RunCancelView 类型定义
├── components/RunProgressPanel.vue      # 新增：流式文本增量、工具安全进度卡片、终态标识与幂等取消按钮
├── pages/SessionsPage.vue               # 修改：支持实时流式发送、展示增量与取消、终态后回刷持久化历史
└── pages/AgentDetailPage.vue            # 修改：会话页签接入流式运行与取消
sableos-web/src/main/resources/static/admin/**  # 前端手工构建产物入库
```

**Structure Decision**: 严格保持 9 个既有 Maven 模块不扩容：`core` 承载纯 Java 领域的运行态与安全契约（无 Spring Web / JPA / Reactor 依赖），`provider` 内部吞掉 Spring AI `Flux` 细节，`storage` 承接 Flyway `V8` 与 JPA 实现，`web` 负责认证过滤、SSE 交付与管理台，`boot` 作为组合根完成装配与启动收敛；`SableOsRuntime` 继续唯一持有 JPA 扫描注解。

## Complexity Tracking

| Violation | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| `GlobalExceptionHandler` 新增 `401` / `403`（原口径仅含 `400/404/409/500/503/504`） | `spec.md` FR-004 与 SC-003 强制要求：未认证调用新入口或访问受保护会话必须返回认证失败（`401`），跨主体越权访问/取消必须返回拒绝（`403`）。两类错误仍使用标准 5 字段 `ApiResponse` 信封，不破坏信封契约 | 复用 `400` 或 `404` 无法区分「未认证」与「已认证但越权」，不符合安全验收判据且会阻碍 022/025/029/030 等后续规格复用同一权限底座 |
| 流式端点返回 `text/event-stream` 而非 JSON 5 字段 `ApiResponse` 信封 | 单个 JSON 信封必须在运行结束才能关闭响应体，无法在模型生成第一段时即刻交付前端（FR-001 / SC-001）。SSE 握手前的鉴权/参数/404 错误仍由 `GlobalExceptionHandler` 返回标准 5 字段 `ApiResponse`；握手成功后每条 SSE `data:` 负载均包含 `runId`、`sessionId`、`traceId`、`seq`、`type`、`timestamp`、`payload` | 分块 JSON（NDJSON）或轮询方案在浏览器原生生态兼容性、事件类型分派与反向代理缓冲控制上弱于已规划的 SSE（`spec.md` Assumptions 明确选定 SSE） |
| 扩展阶段鉴权底座以最小可用形态前置到 018（原则 VIII） | 原则 VIII 禁止在核心阶段引入多租户/SSO/RBAC 管理台；本规格仅落地**单实例可信身份解析接口 + 会话/运行对象归属校验 + 敏感脱敏**，不建用户表、不做登录/SSO/租户隔离，满足 FR-004 同时为 022/024–031/034 提供统一 `com.sableos.core.security` 复用底座 | 若完全无认证而仅靠前端传 `userId`，会直接违反 FR-004 与 SC-003（「客户端自报 `userId` 和内网访问本身均不能证明授权」） |
| `sableos-provider` 使用 `spring-ai-openai` 传递的 `WebClient`（`spring-webflux`）处理上游 OpenAI SSE | Spring AI `1.1.8` 的 `OpenAiApi.chatCompletionStream(...)` 硬依赖 `WebClient` 返回 `Flux<ChatCompletionChunk>`；不重写 OpenAI 协议客户端就必须通过 `OpenAiChatModel.stream(...)` 消费。我们在 `sableos-provider` 内部立即用有界队列将 `Flux` 桥接回 JDK 21 虚拟线程阻塞读，Reactor 绝不泄漏到 `core` / `web` | 绕开 Spring AI 自己手写 HTTP SSE 解析 OpenAI 协议违背原则 III（「用 Spring AI 的 Provider 抽象与协议转换」）且重复维护 tool call chunk 拼接逻辑 |
