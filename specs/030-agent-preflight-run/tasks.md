# Tasks — Agent 上线前试跑（030-agent-preflight-run）

**Status**: 全部完成

> 本文件按 [plan.md](./plan.md) 的模块清单与 [quickstart.md](./quickstart.md) 的四个验收用例逐条补录。
> T001–T019 由分支 `030-agent-preflight-run` 的前三个提交落地；T020 起为验收阶段补齐的端到端 IT、failsafe 门禁、管理台入口与留证。

## 1. 开工与依赖（H0）

- [x] T001 核对前序规格与迁移边界：018 运行协调器/审计、021 工具授权与执行属性、027 记忆提取的 PREFLIGHT 排除、029 Hook 试跑策略；确认新增 Flyway **V18**（双轨）且**零新增第三方依赖**。
  - **落点**：`specs/018-live-run-events/`、`specs/021-tool-discovery-concurrency/`、`specs/027-memory-candidates-recall/`、`specs/029-runtime-lifecycle-hooks/`。

## 2. US1 — 预览日报及其投递目标（TC-030-01，P1）

- [x] T002 [US1] core 新增试跑模型与契约：`PreflightConfig` / `PreflightConfigSnapshot` / `PreflightConfigSource` / `PreflightConfigView`、`PreflightRun`、`PreflightDetails` / `PreflightPreview` / `PreflightExecution`、`PreflightStore`、`PreflightAcceptancePort`、`PreflightService`。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/preflight/`。
- [x] T003 [US1] 实现 `DefaultPreflightPolicy`：`http_get` 按显式 URL 白名单准入，`notify` 仅在存在隔离测试映射时批准，写入/未知/对话类工具一律跳过并给出稳定原因码。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/preflight/DefaultPreflightPolicy.java`；用例 `PreflightPolicyTest`（12 项）。
- [x] T004 [US1] 实现 `PreflightServiceImpl`：认证 → Agent 管理权 → 注册配置快照（`cfg_` 版本）→ 新建受保护 `preflight:` 会话 → 018 `RunMode.PREFLIGHT` 运行 → 虚拟线程执行 `AgentService.process`；超时取协调器默认值与 60 秒的较小值。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/preflight/PreflightServiceImpl.java`、`PreflightSessions.java`、`DefaultPreflightAcceptancePort.java`。
- [x] T005 [US1] 实现 `PreflightToolGate`：逐个工具调用落策略裁决；读取真实执行；`notify` 走一次性 `claimTestDelivery` + `ControlledTestDelivery`；重复申请、目标未映射、运行取消/超时均有稳定拒绝原因。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/preflight/PreflightToolGate.java`、`PreflightTestDelivery.java`。
- [x] T006 [US1] 实现受控测试投递：复用生产渠道解析，按 Agent/渠道映射测试别名与受管地址；同源目标拒绝、沙箱二次校验、不可达/不确定/失败分类；绝不回落到正式地址。
  - **落点**：`sableos-tool/src/main/java/com/sableos/tool/preflight/ControlledTestDelivery.java`。
- [x] T007 [US1] 实现 `PreflightReportAssembler`：按 `runId` 汇合 018 运行行、V18 扩展行、工具审计与 Hook 审计；输出预览正文、配置视图、来源、计划渠道、测试投递、工具/Hook 步骤与截断标记。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/preflight/PreflightReportAssembler.java`、`PreflightReport.java`、`ToolStepView.java`、`HookStepView.java`。
- [x] T008 [US1] storage 落 V18 双轨迁移与 JPA 存储：`preflight_runs` 与 `runs` 一对一、非级联外键、状态扫描索引；一次性投递资格与在途收敛用条件更新。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/preflight/`、`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V18__preflight_runs.sql`；用例 `JpaPreflightStoreTest`（7 项）。
- [x] T009 [US1] 会话隔离：`SessionManager` 支持试跑会话创建与按 `channel=preflight` 过滤，试跑不写正式会话列表、长期记忆、调度或正式运行统计。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/JpaSessionManager.java`、`SessionRepository.java`。
- [x] T010 [US1] Web 入口与报告：`POST /api/v1/agents/{name}/preflights`（202 + `Location`）与 `GET .../preflights/{runId}`；请求体白名单只收 `message`，草稿/自定义接收器/会话等字段 400；五字段信封与 401/403/404 映射。
  - **落点**：`sableos-web/src/main/java/com/sableos/web/api/PreflightApiController.java`、`dto/PreflightAcceptedView.java`（未使用的 `StartPreflightRequest` 已删除）；用例 `PreflightApiControllerTest`（6 项）。
- [x] T011 [US1] boot 装配与配置：`PreflightBootProperties`（`sableos.preflight.*`）、`PreflightConfiguration`（服务、门禁、投递、报告组装）、`application.yaml` 默认值；不新增第二个 `TaskDecorator`。
  - **落点**：`sableos-boot/src/main/java/com/sableos/boot/preflight/`、`sableos-boot/src/main/resources/application.yaml`。

## 3. US2 — 核查试跑的外部影响（TC-030-02，P1）

- [x] T012 [US2] 写入/未知副作用隔离：`PreflightToolGate` 在真实执行前拦截 `WRITE_SERIAL` 与 `DEFAULT_UNKNOWN`，记录 `SKIPPED` 与原因，工具执行计数为 0。
  - **落点**：`PreflightToolGate.java`、`PreflightPolicyTest` 的写入/未知用例。
- [x] T013 [US2] 外发 Hook 隔离：`NotifyChannelHookHandler` 在 `RunMode.PREFLIGHT` 下只记 `SIMULATED`/`SKIPPED`，绝不调用渠道适配器；报告按 Hook 名与工具调用 ID 展示模拟步骤。
  - **落点**：`sableos-core/src/main/java/com/sableos/core/hook/NotifyChannelHookHandler.java`。
- [x] T014 [US2] 异常接收器：测试接收器不可达记 `FAILED/TEST_RECEIVER_UNAVAILABLE`；测试地址与正式目标同源记 `FAILED/TEST_TARGET_NOT_ISOLATED`；两次运行正式接收计数均为零。
  - **落点**：`ControlledTestDelivery.java`、`TestDeliveryStatus.java`。

## 4. 失败、取消与审计（TC-030-03，P1）

- [x] T015 [US3] 逐次运行审计：报告与审计只按 `runId` 查询 V18 + 018 + 工具/Hook 审计，不按 `traceId`；同一 `traceId` 的正式运行数据不得混入试跑报告。
  - **落点**：`PreflightReportAssembler.java`、`RunCoordinator.java`、`ToolInvocationRepository` 查询。
- [x] T016 [US3] 唯一终态：Provider 失败落 `FAILED/PROVIDER_ERROR`；`cancel` 落 `CANCELLED/USER_CANCELLED`；`timeout` 落 `TIMED_OUT/DEADLINE_EXCEEDED`；三者互不覆盖。
  - **落点**：`PreflightServiceImpl.java`、`RunCoordinator.java`。

## 5. 入口授权与草稿边界（TC-030-04，P1）

- [x] T017 [US4] 入口授权：匿名 401；无目标 Agent 管理权的用户 403（含全局 ADMIN 之外的 scoped 角色）；草稿字段 400；被拒请求不新增 V18 行、不新增 `preflight:` 会话、不投递。
  - **落点**：`PreflightApiController.java`、`DefaultAccessAuthorizer.java`、`PreflightServiceImpl.java`。
- [x] T018 [US4] 逐次复检：已受理运行在报告、状态、SSE 订阅、审计与取消入口均重新校验；无权主体全部 403；合法主体最终完成且测试接收器恰好一次。
  - **落点**：`PreflightApiController.java`、`RunApiController.java`、`DefaultAccessAuthorizer.java`。

## 6. 验收补齐（2026-12-06）

- [x] T019 [US1–US4] 新增 boot 层端到端 `AgentPreflightIT`，严格实现 quickstart 指定的四个方法：`weatherPreviewDeliversOnlyToTheTestReceiver`、`unknownWritesAndOutboundHooksRemainIsolated`、`failedAndCancelledRunsKeepOnlyTheirOwnAudit`、`rejectsUnauthenticatedAndOutOfScopeOperators`。用本地脚本化 OpenAI 兼容桩、正式/测试两个计数接收器、真 SQLite/Flyway V18、真 ReAct/ToolExecutor/审计，覆盖 TC-030-01~04。
  - **落点**：`sableos-boot/src/test/java/com/sableos/boot/preflight/AgentPreflightIT.java`。
- [x] T020 [US1–US4] 将 `AgentPreflightIT` 接入 failsafe：`sableos-boot/pom.xml` 增加 `maven-failsafe-plugin`（`integration-test` + `verify`），只包含 `**/AgentPreflightIT.java`；显式覆盖父 POM 的 `excludedGroups=integration`，否则 tagged IT 会被静默跳过。`mvn verify` 实跑 4 项。
  - **落点**：`sableos-boot/pom.xml`。
- [x] T021 [US1] 管理台最小入口：AgentsPage 卡片增加「试跑」按钮，弹窗支持输入指令、发起、轮询报告、展示正文/配置版本/来源/计划渠道/测试投递/工具与 Hook 步骤，并可在运行中取消。
  - **落点**：`sableos-web/src/main/frontend/src/pages/AgentsPage.vue`、`src/api/endpoints.ts`、`src/types/api.ts`；`npm ci && npm run build` 通过，`static/admin/**` 产物已重建。
- [x] T022 双轨迁移 PostgreSQL 实库验证：安装 PostgreSQL 14，空库按序回放 `V1`–`V18`；V18 默认值、外键拒绝与父行删除阻止均符合预期；V18 可重复执行。SQLite 侧由 `JpaPreflightStoreTest` 与全量 Surefire 覆盖。
  - **证据**：验收报告 §5。
- [x] T023 全量门禁：`mvn -B clean verify` **BUILD SUCCESS**；Surefire 1372 项 + Failsafe 4 项，零失败零跳过；Spotless / Checkstyle / PMD / SpotBugs 通过。
  - **证据**：验收报告 §6。

## 7. 文档与留证

- [x] T024 更新 [spec.md](./spec.md)：完成状态、TC-030-01~04 实跑证据、H0–H6 勾选。
- [x] T025 新建 [acceptance-report.md](./acceptance-report.md)：交付范围、用例证据、H2/H4 回归、PostgreSQL 实跑、全量构建记录、偏差与风险。
- [x] T026 更新 [ROADMAP-018-034.md](../ROADMAP-018-034.md)：勾选第 14 项（030），修正头部进度漂移（实际 14 / 17）。
- [x] T027 更新 [AGENTS.md](../../AGENTS.md) §10 B 索引：补 030 落地行，并把「030、032–034 目前只有 spec…」修正为「032–034」。

## 8. 独立 review 修复（2026-12-06，第二轮）

- [x] T028 [P0-1] 受理原子化：`JpaPreflightAcceptancePort` 在同一 `TransactionTemplate` 中创建会话、`RunCoordinator.prepare` 接受行与 V18 扩展行；提交成功后才 `activate`；`DefaultPreflightAcceptancePort` 在 V18 写入失败时收敛运行并软归档会话；watchdog 循环与单运行巡检分别捕获异常，`finish` 行缺失返回「未迁移」。
  - **落点**：`sableos-storage/src/main/java/com/sableos/storage/preflight/JpaPreflightAcceptancePort.java`、`DefaultPreflightAcceptancePort.java`、`RunCoordinator.java`；用例 `JpaPreflightAcceptancePortTest`（1）、`RunCoordinatorTest.missingRunRowDoesNotBreakLaterDeadlineSweeps`。
- [x] T029 [P1-2] 报告与测试投递共用同一份脱敏且 ≤32 KiB 的正文：门禁只计算一次 `boundedPreview`，`RecordingSink` 原样落库，`notify` 投递复用同一文本。
  - **落点**：`PreflightToolGate.java`、`PreflightServiceImpl.java`；用例 `PreflightPolicyTest.notifyDeliveryMatchesReportPreview`。
- [x] T030 [P1-3] PREFLIGHT 运行权限收窄为全局管理员或发起人本人；scoped ADMIN / AGENT_ADMIN 非属主 403。
  - **落点**：`DefaultAccessAuthorizer.java`；用例 `AccessAuthorizerTest.preflightRunAccessIsOwnerOrGlobalAdminOnly`（6 项）、`AgentPreflightIT` TC-030-04。
- [x] T031 [P1-4] 试跑会话经普通 Session / Run / ToolRef / Todo 路由一律 404；`SessionNotFoundException` 统一映射「会话不存在」，报告内部仍走 `sessionManager.get`。
  - **落点**：`DefaultAccessAuthorizer.java`、`SessionNotFoundException.java`、`GlobalExceptionHandler.java`；用例 `SessionApiControllerTest`（15 项）、`AccessAuthorizerTest.preflightSessionIsRejectedOnNormalRoutes`、`AgentPreflightIT` TC-030-04。
- [x] T032 [P1-5] 试跑失败日志使用 `sanitizer.sanitizeForLog`，不再直接拼接异常消息。
  - **落点**：`PreflightServiceImpl.java`。
- [x] T033 [P2-6] `preview_truncated` 双轨列、实体与存储映射、往返测试；PostgreSQL 空库回放后实测默认 false / 更新 true。
  - **落点**：`V18__preflight_runs.sql`（双轨）、`PreflightRunEntity.java`、`PreflightRunRepository.java`、`JpaPreflightStore.java`；用例 `JpaPreflightStoreTest.reportRoundTrip`。
- [x] T034 [P2-7] SQLite 开启 `foreign_keys=on`，新增真实外键约束测试；全量门禁重跑。
  - **落点**：`application.yaml`、`JpaPreflightStoreTest.foreignKeysEnforced`。
- [x] T035 非阻塞清理：`AgentsPage.vue` 卸载后停止轮询与回写；删除未使用 `StartPreflightRequest`；`PreflightReportAssembler` 严格按 `runId` 过滤；记录报告落库时机与 `PlannedChannelView.type` 为空限制。
- [x] T036 [复审] 修复取消 / 超时中断工作线程时 `RunCoordinator.finish` 非 owner 分支对空 `run.outcome` 的解引用：`await` 返回是否等到 latch，结果缺失时回退已持久化视图；新增 `interruptedWaiterDoesNotThrowAndKeepsSingleTerminal`，旧实现可复现 NPE，新实现无异常且终态唯一。全量日志 `NullPointerException` 计数为 0。

## 9. 已知偏差与限制

- **草稿试跑未启用**：plan.md 明确首版只交付已登记配置；TC-030-04 的草稿断言按「带草稿字段返回 400」验证，未构造未登记 v2 的正常试跑。
- **前端无浏览器级自动化**：`AgentsPage.vue` 已通过 `vue-tsc --noEmit` 与 `vite build`，交互路径按现有页面模式实现；沙箱没有浏览器执行器，未做真实点击验收，建议 reviewer 在本地 `npm run dev` 复核。
- **PostgreSQL 未跑应用级集成测试**：现有 `JpaPreflightStoreTest` 使用 SQLite 专用断言，没有 vendor 参数化 harness；本次 PostgreSQL 验证为迁移回放 + DDL/列默认值/外键手工断言，未把完整 Spring 上下文跑在 PostgreSQL 上。
- **报告落库时机**：预览与计划渠道在产生时立即写入扩展行，执行退出时再写完整快照；终态报告已包含预览与渠道摘要。写入失败只记安全日志，不改变运行终态。
- **计划渠道 `type` 恒为 null**：试跑链路未解析渠道类型，UI 只展示渠道名，不影响隔离与投递判定。
- **OWASP Dependency-Check / CI**：沙箱内默认 `owasp.skip=true`，未执行 NVD 扫描；以 PR 触发的 CI 为准。
