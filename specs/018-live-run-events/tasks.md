---

description: "Task list for 018 live run events"
---

# Tasks: 流式输出与运行进度

**Input**: Design documents from `/specs/018-live-run-events/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md

**Tests**: 规格 H5 与 TC-018-01～TC-018-07 要求每个可由机器判定的必验断言都有自动化测试。本清单包含这些测试。

**Organization**: 按用户故事拆分。US1 交付真实增量、工具进度与管理台展示；US2 交付终态、取消、断线查询、时限与审计对账。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、不依赖未完成任务）
- **[Story]**: US1 / US2

## Phase 1: Setup

**Purpose**: 钉住 018 的交付边界，不新增模块、不新增第三方依赖

- [x] T001 确认 017 会话标识、归档与粘性会话已在 `sableos-core` / `sableos-storage` 落地，且 Flyway 最新版本为 V7，本项只追加 `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V8__runs_and_audit_run_id.sql`
- [x] T002 确认 `OpenAiChatModel.stream` 与 `OpenAiApi.Builder.webClientBuilder` 来自已锁定的 `spring-ai-openai` 1.1.8，不在父 POM 增加依赖

---

## Phase 2: Foundational (Blocking)

**Purpose**: 运行、安全、迁移与上下文传播，两条用户故事都依赖

- [x] T003 在 `sableos-core/src/main/java/com/sableos/core/security/` 增加 `Principal`、`PrincipalType`、`SessionVisibility`、`PrincipalContext`、`AuthenticationResolver`、`SessionAction`、`RunAction`、`AccessAuthorizer`、`DefaultAccessAuthorizer`、`UnauthenticatedException`、`ForbiddenException`、`SensitiveDataSanitizer`（凭据替换为 `[REDACTED]`，日志入口以 `replaceAll("[\r\n]", "_")` 收尾）
- [x] T004 在 `sableos-core/src/main/java/com/sableos/core/run/` 增加 `RunStatus`、`RunMode`、`RunEventType`、`RunEvent`、`RunRecord`、`CancellationToken`、`RunContext`、`RuntimeContextSnapshot`、`RunEventSink`、`RunEventSubscriber`、`RunEventBus`、`RunStore`、`RunAuditReader`、`RunCoordinator`、`RunCancelledException`、`RunTimedOutException`、`RunIds`、`MutableClock`。`run_id` 为 `run_` + 32 位小写 hex，禁止 `UUID.randomUUID()`。终态条件更新只在 `status IN ('ACCEPTED','RUNNING','WAITING_INPUT')` 时成功
- [x] T005 扩展 `sableos-core` 的 `Session`（保留 4 参构造与 8 参 `rehydrate`，新增 11 参 `rehydrate`）、`SessionManager.openOwned` / `listRecentVisible`、`ProviderService.chatStream`、`StreamDeltaConsumer`、`LlmCallAuditEntry`、`LlmCallAuditor.record(LlmCallAuditEntry)`、`ToolExecutionMode`、`ToolInvocationAuditEntry`、`ToolInvocationAuditor.record(ToolInvocationAuditEntry)`
- [x] T006 为 `ProfileContext` 与 `ToolExecutionContext` 增加可恢复的替换方法，并让 `sableos-boot/.../TraceTaskDecorator.java` 改用 `RuntimeContextSnapshot.capture().wrapRunnable`，仍只注册这一个 `TaskDecorator`
- [x] T007 按 `data-model.md` 写入 SQLite 与 PostgreSQL 的 V8：`runs` 全表，`llm_calls.run_id` / `attempt_index`，`tool_invocations.run_id` / `tool_call_id` / `execution_mode`，`sessions.owner_principal_id` / `visibility`（默认 `unprotected`）/ `history_version`（默认 0）及指定索引
- [x] T008 在 `sableos-storage` 实现 `RunEntity`、`RunRepository`、`JpaRunStore`、`JpaRunAuditReader`，并给 `LlmCall`、`ToolInvocation`、`SessionEntity` 及对应仓储、`JpaLlmCallAuditor`、`JpaToolInvocationAuditor`、`JpaSessionManager` 映射新列。历史 `run_id IS NULL` 标 `runAssociationAvailable=false`。`visibility=protected` 时 `owner_principal_id` 非空

**Checkpoint**: 领域类型、V8 与授权底座可单测，尚未接 Web

---

## Phase 3: User Story 1 - 实时看回复和工具进度（Priority: P1）

**Goal**: OpenAI 兼容适配器交付真实正文增量；无增量 Provider 整段交付；工具进度只含安全摘要；管理台两个入口逐步展示

**Independent Test**: 本地 OpenAI 协议桩先发 A、拦住 B，断言 A 已可见；再放行 B 与 `call_t1`；对照组整段正文且 `streaming=false`

### Tests for User Story 1

- [x] T009 [P] [US1] 在 `sableos-provider/src/test/java/com/sableos/provider/OpenAiStreamingIT.java` 用 JDK `HttpServer` 验证分块正文、工具调用只执行一次、`internalToolExecutionEnabled(false)`，以及非 openai 类型整段回调
- [x] T010 [P] [US1] 在 `sableos-core/src/test/java/com/sableos/core/security/SensitiveDataSanitizerTest.java` 断言假密钥 `sk-test-secret-1234567890abcdef`、已配置密钥与 Bearer 文本被替换，参数预览 ≤ 120、结果摘要 ≤ 240

### Implementation for User Story 1

- [x] T011 [US1] 在 `sableos-provider/.../ProviderChatModelFactory.java` 为 OpenAI 装配 `webClientBuilder(JdkClientHttpConnector)`（HTTP/1.1、禁止重定向、连接 10s、读 120s），默认选项保持 `internalToolExecutionEnabled(false)`
- [x] T012 [US1] 在 `sableos-provider/.../SpringAiProviderServiceImpl.java` 实现 `chatStream`：`openai` 走 `model.stream`，有界队列桥接，`streamUsage(true)`，取消时 `dispose`；`mock` / `dashscope` 整段 `onTextDelta(text, false)`；空 `toolCallId` 回退为 `call-<runId>-<turn>-<idx>`；审计写入 `runId` 与 `attemptIndex`
- [x] T013 [US1] 修改 `sableos-core/.../ReActLoop.java` 与 `ToolExecutor.java`：流式路径发 `TEXT_DELTA`（`streaming` 按回调），工具前发 `TOOL_STARTED`，审计落 `tool_call_id` 与 `execution_mode=REAL` 后再发 `TOOL_FINISHED` 安全摘要
- [x] T014 [US1] 在 `sableos-web` 增加 `RunApiController` 的 `POST /api/v1/sessions/{id}/runs/stream` 与 `POST /api/v1/agents/{name}/session/runs/stream`（`text/event-stream`，`X-Run-Id`、`Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`），握手前错误仍是 5 字段信封
- [x] T015 [US1] 在 `sableos-web/src/main/frontend/` 增加 `src/api/sse.ts`、`RunProgressPanel.vue`，并改 `client.ts`、`endpoints.ts`、`types/api.ts`、`SessionsPage.vue`、`AgentDetailPage.vue`：有 Bearer 时走流式，未知非终态事件跳过，`COMPLETED` 后回刷会话；然后 `npm ci && npm run build` 更新 `src/main/resources/static/admin/`

**Checkpoint**: US1 可在协议桩上看到 A 早于 B，工具 `call_t1` 成对出现，管理台能渲染

---

## Phase 4: User Story 2 - 查看运行终态并取消（Priority: P2）

**Goal**: 四终态、幂等取消、断线不杀运行、60 秒含排队、重启收敛、按 runId 对账、受保护会话 401/403

**Independent Test**: 成功 / 失败 / 超时 / 取消各一个终态；断线查询不增加调用；越权被拒绝；同 traceId 两次运行零串账

### Tests for User Story 2

- [x] T016 [P] [US2] `sableos-core/src/test/java/com/sableos/core/run/RunCoordinatorTest.java`：单终态 CAS、重复取消、`MutableClock` 下排队 25 秒后在受理满 60 秒进入 `TIMED_OUT`，超时后新工具步骤为零
- [x] T017 [P] [US2] `sableos-core/src/test/java/com/sableos/core/run/RuntimeContextSnapshotTest.java` 与 `sableos-core/src/test/java/com/sableos/core/security/AccessAuthorizerTest.java`：快照恢复原 ThreadLocal；受保护会话匿名 401、非属主 403、伪造 userId 不授予所有权
- [x] T018 [US2] 在 `sableos-boot/src/test/java/com/sableos/boot/` 增加 `@Tag("integration")` 的 `RunEventsIT`、`RunSecurityIT`、`RunAuditReconciliationIT`、`RunDeadlineIT`、`LegacySessionRegressionIT`，覆盖 TC-018-01～07 与 017 / 同步信封回归

### Implementation for User Story 2

- [x] T019 [US2] 让 `AgentService` 在存在 `RunContext` 时用 `tryLock` 时间片排队（50ms），排队与执行都受 `deadlineAt` 与 `CancellationToken` 约束；会话 `save` 成功后才发 `COMPLETED`；取消、超时、失败不把半成品写入历史，并保持同会话锁到运行线程退出
- [x] T020 [US2] `AgentCallExecutor` 为同步入口创建 `entryPoint=web_sync|web_admin_sync` 的运行并绑定 `RunContext`，保留默认 60 秒与 504 五字段信封；`SessionApiController` 与 `AgentApiController` 对受保护会话做 `AccessAuthorizer` 校验。已认证创建会话时 `owner_principal_id=principal.id()`、`visibility=protected`，忽略请求体 `userId` 作为所有权
- [x] T021 [US2] 实现 `GET /api/v1/runs/{runId}`、`GET /api/v1/runs/{runId}/events`、`GET /api/v1/runs/{runId}/audit`、`POST /api/v1/runs/{runId}/cancel`。断线只摘订阅者。已终态的事件订阅只补一条当前 `RUN_TERMINAL`。慢消费者队列默认 256，溢出只关闭该订阅者
- [x] T022 [US2] 增加 `sableos-web/.../security/` 的 `SecurityProperties`、`WebAuthenticationResolver`、`AuthenticationFilter`、`SecurityWebConfiguration`（顺序在 `TraceFilter` 之后），以及 `GlobalExceptionHandler` 的 401/403。Bearer 常量时间比较；HMAC 时间窗 ±300 秒；不信任 `X-User-Id`、请求体 `userId` 和来源 IP
- [x] T023 [US2] 在 `sableos-boot` 装配 `RunCoordinator`、`RunStore`、`SensitiveDataSanitizer`、`AccessAuthorizer`，并增加 `RunStartupReconciler`：只把 `ACCEPTED`/`RUNNING` 收敛为 `FAILED` / `RESTART_INTERRUPTED`（不碰 `WAITING_INPUT`）。`application.yaml` 增加 `sableos.run.*` 与 `sableos.security.*`，生产默认 `mode: enforced`。测试 classpath 通过 surefire 系统属性保持 `unauthenticated-local`，以免 017 与既有无认证回归被误伤

**Checkpoint**: US2 与 US1 可独立演示，必验用例有自动化对应

---

## Phase 5: Polish

**Purpose**: 质量门禁与验收留证

- [x] T024 跑 `mvn spotless:apply` 与 `mvn -B clean verify`，记录测试数
- [x] T025 按 `quickstart.md` 实跑 integration 命令并记录各类实跑数；管理台构建产物纳入同一提交
- [x] T026 写 `specs/018-live-run-events/acceptance-report.md`（H0–H6），更新 `spec.md` 状态；全部必验通过后再勾选 `specs/ROADMAP-018-034.md` 第 01 项并更新顶部完成数

---

## Dependencies & Execution Order

### Phase Dependencies

- Setup → Foundational → US1 → US2 → Polish
- US2 复用 US1 的事件与流式适配器，不能先于 US1 交付可演示结果

### User Story Dependencies

- **US1 (P1)**: Foundational 完成后即可演示增量与工具摘要
- **US2 (P2)**: 依赖 US1 的事件发布，终态、取消、授权和审计可单独验收

### Parallel Opportunities

- T003 与 T007 可并行
- T009 与 T010 可并行
- T016 与 T017 可并行

---

## Parallel Example: User Story 1

```text
T009 OpenAiStreamingIT
T010 SensitiveDataSanitizerTest
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. 完成 Phase 1 与 Phase 2
2. 完成 US1 的协议增量、工具摘要和管理台展示
3. 停下核对 A 早于 B

### Incremental Delivery

1. US1 交付可观察的流式进度
2. US2 补上终态、取消、时限、授权和对账
3. Polish 跑 quickstart 与 `mvn -B clean verify` 后再改规格状态

---

## Notes

- 017 不重做。019–034 的目录不改，只在验收通过后更新路线图第 01 项
- 条件项：首版不实现逐事件补发、不实现 `WAITING_INPUT` 恢复、DashScope 不走真流式
- 软停点：计划已获任务说明批准；检查清单保持未勾选（评审人所有）。无未决的范围决策，按该说明继续实现
