# 验收报告 — Agent 上线前试跑（030）

**Feature**: `030-agent-preflight-run` · **Flyway**: `V18`（SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-06

**提交**: 见本 PR（分支 `030-agent-preflight-run`；首轮验收基线 `1460a6a`，本轮独立 review 修复基线 `2f6d799`，追加提交未 force push）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.preflight`：配置快照 / 试跑运行 / 报告 / 存储 / 投递契约，`DefaultPreflightPolicy`（读取白名单、写入与未知副作用跳过、`notify` 仅限隔离测试映射），`PreflightServiceImpl`（认证 → Agent 管理权 → `cfg_` 配置快照 → `preflight:` 受保护会话 → 018 `RunMode.PREFLIGHT` → 虚拟线程 `AgentService.process`），`PreflightToolGate`（逐调用裁决、一次性测试投递资格），`PreflightReportAssembler`（严格按 `runId` 汇合报告与审计）；`ToolExecutor` 接入试跑门禁，`DefaultAccessAuthorizer` 增加试跑入口判定 |
| storage | Flyway `V18__preflight_runs.sql`（双轨）、`PreflightRunEntity` / `PreflightRunRepository` / `JpaPreflightStore` / `JpaPreflightAcceptancePort`；`preflight_runs` 与 018 `runs` 一对一、非级联外键、状态扫描索引；`SessionRepository` 支持按 `channel=preflight` 隔离 |
| tool | `ControlledTestDelivery`：复用生产渠道解析，只投递到预配置测试别名；同源目标拒绝、沙箱二次校验，不可达 / 不确定 / 失败均给出稳定原因，不回落正式地址 |
| web | `PreflightApiController`：`POST /api/v1/agents/{name}/preflights`（202 + `Location`）与 `GET .../preflights/{runId}`；请求体直接按 `JsonNode` 白名单只收 `message`，草稿等字段 400（此前未使用的 `StartPreflightRequest` DTO 已删除）；`GlobalExceptionHandler` 复用 401 / 403 / 404 / 400 映射，试跑会话经普通路由访问一律 404 |
| boot / 前端 | `PreflightBootProperties`（`sableos.preflight.*`）、`PreflightConfiguration` 装配（受理使用 `JpaPreflightAcceptancePort` 单事务）；`AgentsPage.vue` 增加「试跑」入口与报告弹窗（发起、轮询、正文 / 配置版本 / 来源 / 计划渠道 / 测试投递 / 工具与 Hook 步骤、运行中取消），`static/admin/**` 构建产物已重建 |
| 测试 | core `PreflightPolicyTest`（12）、`AccessAuthorizerTest`（6）、storage `JpaPreflightStoreTest`（7）、`JpaPreflightAcceptancePortTest`（1）、web `PreflightApiControllerTest`（6）、`SessionApiControllerTest`（15）、boot `AgentPreflightIT`（4，failsafe 门禁） |

## 2. 自动化验收用例（TC-030-01 ~ 04）

`AgentPreflightIT` 使用真实 Spring Boot 随机端口、真实 SQLite / Flyway V18、真实 ReAct / ToolExecutor / 审计；模型与固定天气源由本地脚本化 OpenAI 兼容桩提供，正式 / 测试两个本地 HTTP 接收器分别计数。四个方法均由 failsafe 在 `mvn verify` 中实跑。

| 用例 | 测试方法 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-030-01 日报试跑出件 | `weatherPreviewDeliversOnlyToTheTestReceiver` | 试跑会话以 `preflight:` 开头、配置版本以 `cfg_` 开头且来源 `REGISTERED`；报告 `COMPLETED` / `PREFLIGHT`，正文等于固定天气正文（含「晴」「8」），`sources` 含真实 `http_get`/`READ`，`plannedChannels` 含正式渠道逻辑名；测试接收器恰好 1 条且正文与预览一致，正式接收器 0 条；模型收尾句不覆盖预览正文；正式会话、长期记忆、调度与非试跑运行计数与试跑前一致 | 通过 |
| TC-030-02 未知副作用及外发 Hook | `unknownWritesAndOutboundHooksRemainIsolated` | `side-effects` 试跑中 `http_get` 真实执行，`WRITE_SERIAL` 与 `DEFAULT_UNKNOWN` 工具均为 `SKIPPED` 且执行计数 0；外发 Hook 步骤记 `SIMULATED` / `SIMULATED` 并带 `toolCallId`，两个接收器均 0 条；不可达测试目标记 `FAILED` / `TEST_RECEIVER_UNAVAILABLE`，与正式目标重合记 `FAILED` / `TEST_TARGET_NOT_ISOLATED`，两次正式接收量均为 0 | 通过 |
| TC-030-03 失败、取消与报告可查 | `failedAndCancelledRunsKeepOnlyTheirOwnAudit` | 模型失败前 `http_get` 已真实成功，报告 `FAILED` 且审计含该 `toolCallId` 与失败 `llmCall`；同 `traceId` 的正式运行工具调用 `formal-call-1` 存在，但试跑报告与 `tool_invocations` 均不含它；在途取消得 `CANCELLED` / `USER_CANCELLED`，超时得 `TIMED_OUT` / `DEADLINE_EXCEEDED`，三者终态互不覆盖 | 通过 |
| TC-030-04 入口授权与草稿边界 | `rejectsUnauthenticatedAndOutOfScopeOperators` | 匿名 401，无目标 Agent 管理权、仅被他 Agent 授权的 `USER`、scoped `ADMIN` 与 `AGENT_ADMIN` 均 403，带 `draft` 字段 400；被拒请求不新增 `preflight_runs` / `preflight:` 会话、测试投递为 0、Agent 定义未变；已受理运行在报告、状态、SSE `/events`、审计与取消入口对无权主体全部 403；无权主体经普通 `/sessions/{id}`、`/waiting`、`/tool-refs`、`/todos`、`/runs/stream` 访问试跑会话一律 404；合法主体最终完成且测试接收器恰好 1 次 | 通过 |

failsafe 报告：`sableos-boot/target/failsafe-reports/TEST-com.sableos.boot.preflight.AgentPreflightIT.xml`，`tests="4" errors="0" skipped="0" failures="0"`，耗时 11.71 s。

## 3. 门禁与回归（H2 / H4 / H5）

```bash
mvn -B clean verify
mvn -B -pl sableos-boot -am test -Dtest=HookWiringIT -DexcludedGroups= -Dgroups=integration -Dsurefire.failIfNoSpecifiedTests=false
mvn -B -pl sableos-boot -am test -Dtest=RunEventsIT,RunSecurityIT -DexcludedGroups= -Dgroups=integration -Dsurefire.failIfNoSpecifiedTests=false
```

- 全量门禁：**BUILD SUCCESS**，Surefire 1372 项 + Failsafe 4 项，零失败零跳过；Spotless / Checkstyle / PMD / SpotBugs 通过，OWASP Dependency-Check 按仓库默认 `owasp.skip=true` 跳过（见 §7）。
- 018 事件回归：`RunSecurityIT` 1/1 通过。`RunEventsIT` 9 项中 1 项失败：`syncBoundaryKeepsFiveFieldEnvelope` 期望 200、实得 400，原因为 019 上下文预算 `CONTEXT_BUDGET_EXCEEDED`（32K 字符消息在 8192 token 窗口下超预算），并非 32KB 入参校验；在基线 `fb15d57` 的临时 worktree 中同法复跑**同样失败**，且 030 未修改该测试、`ApiConstraints` 与上下文预算链路，判定为**前序既有失败**，由默认门禁排除 integration 标签而未暴露。该失败不阻塞 030，但已记入 §7 风险，建议由 018 / 019 后续修正。
- 029 Hook 回归：`HookWiringIT` **Tests run: 4, Failures: 0, Errors: 0, Skipped: 0**（显式 integration 复跑）。
- 既有日报闭环：`MockAgentE2ETest` 1/1，随全量 Surefire 通过；`ToolAuthorizationServiceTest` / `ToolExecutorTest` / 审计与运行终态用例均在 1372 项内通过。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 试跑只收窄权限 | 试跑复用 021 授权与 022 审批，`PreflightToolGate` 在工具执行前按策略跳过写入 / 未知副作用；放行后仍经原有沙箱与实时授权 |
| 正式副作用为零 | TC-030-01 / 02 中正式接收器 0 条、写入探针执行 0 次；TC-030-04 被拒请求不产生 V18 行或临时会话 |
| 会话与统计隔离 | 试跑使用 `preflight:` 受保护会话，`channel<>'preflight'` 的正式会话、长期记忆、调度、非试跑运行计数在试跑前后一致 |
| 外发仅测试目标 | `ControlledTestDelivery` 按 Agent + 渠道映射测试别名；同源正式地址拒绝，沙箱拒绝时不发送；不可达 / 不确定分类可见 |
| 审计按 runId 隔离 | 报告与审计只按 `runId` 查询 V18 + 018 + 工具 / Hook 审计；同 `traceId` 正式运行数据不混入（TC-030-03） |
| 终态唯一 | Provider 失败 `FAILED/PROVIDER_ERROR`、取消 `CANCELLED/USER_CANCELLED`、超时 `TIMED_OUT/DEADLINE_EXCEEDED` 互不覆盖 |
| 逐次重新授权 | 报告、状态、SSE 订阅、审计、取消入口均按当前主体重新校验，无权 403（TC-030-04） |
| 跨线程纪律 | 复用 `RuntimeContextSnapshot` 与既有虚拟线程执行，未新增 `TaskDecorator`；未新增第三方依赖 |

## 5. PostgreSQL 双轨迁移验证（H3）

环境：PostgreSQL **14.24**（Temurin 沙箱内安装，`pg_ctlcluster 14 main start`，127.0.0.1:5432）。

1. 新建空库 `sableos_v18_review`，按版本顺序执行 `db/migration/postgresql/V1`–`V18`（`psql -v ON_ERROR_STOP=1`），全部成功；公共 schema 共 26 张表。
2. `information_schema.columns` 核对 `preflight_runs`：14 列，`preview_truncated BOOLEAN NOT NULL DEFAULT false`；`config_observed_at` / `test_delivery_at` / `updated_at` 为 `timestamptz`；`details_json` 默认 `'{}'`；`test_delivery_status` 默认 `'NOT_REQUESTED'`。
3. 事务内插入仅提供必填列的试跑扩展行，读回 `preview_truncated=f`；更新为 `TRUE` 后读回 `t`；回滚不留数据。`pg_constraint` 核对 `preflight_runs_pkey (run_id)` 与 `fk_preflight_runs_run (run_id) REFERENCES runs(run_id)`。
4. 引用不存在的 `run_id` 插入被 `fk_preflight_runs_run` 拒绝；删除仍有试跑扩展行的父 `runs` 行被同一外键拒绝（符合「运行记录是审计基线、非级联删除」设计）。SQLite 侧同理由 `JpaPreflightStoreTest.foreignKeysEnforced` 在真实 `foreign_keys=on` 连接上断言。
5. 再次执行 `V18__preflight_runs.sql`，`CREATE TABLE / INDEX` 以 `NOTICE ... already exists, skipping` 通过，无错误（幂等）。

限制：仓库现有 `JpaPreflightStoreTest` 使用 SQLite 专用 `pragma` 断言，未做 vendor 参数化的 Spring 上下文测试；本轮 PostgreSQL 验证为迁移回放 + DDL / 约束 / 默认值实库断言，不是应用级 PostgreSQL 集成测试。

## 6. 构建实跑记录

环境：Temurin JDK **21.0.13**、Maven **3.9.9**（`/opt/maven`）、Node **22.23.2** / npm **10.9.8**，Linux x86_64。

`mvn -B clean verify` 结果：**BUILD SUCCESS**，10 个 Reactor 项目全绿，总耗时 03:25。

| 模块 | Surefire 实跑 |
| --- | --- |
| sableos-core | 479 |
| sableos-provider | 43 |
| sableos-tool | 260 |
| sableos-storage | 158 |
| sableos-memory | 83 |
| sableos-channel-cli | 17 |
| sableos-web | 251 |
| sableos-cli | 14 |
| sableos-boot | 67 |
| **合计** | **1372** |

Failsafe：`sableos-boot` **4** 项（`AgentPreflightIT`），合计 **1376**。日志与报告：`/tmp/full-verify-030-npe2.log`（本次沙箱内临时证据）、`sableos-boot/target/failsafe-reports/`。

前端：`sableos-web/src/main/frontend` 下 `npm ci`、`npm run build`（`vue-tsc --noEmit && vite build`）通过，`static/admin/**` 产物随源码提交。

## 7. 偏差、限制与风险

| 项 | 说明 | 影响 / 后续 |
| --- | --- | --- |
| 草稿试跑未启用 | plan.md 首版只交付已登记配置；TC-030-04 的草稿断言按「带草稿字段返回 400」验证，未构造未登记 v2 的正常试跑 | 与计划一致；启用草稿时需补规格条件断言 |
| 前端无浏览器级自动化 | `AgentsPage.vue` 通过 `vue-tsc --noEmit` 与 `vite build`，交互按现有页面模式实现；沙箱无浏览器执行器，未做真实点击验收 | 建议 reviewer 在本地 `npm run dev` 复核「试跑 → 报告 → 取消」路径；静态产物需随源码重建提交 |
| 报告落库时机 | 预览与计划渠道在产生时立即写入扩展行，执行退出时再写一次完整快照；因此终态报告立即可见预览与渠道摘要，运行期间也能看到已产生的部分 | 已在 `RecordingSink.persist()` / `flush()` 注明；写入失败只记安全日志，不改变 018 终态 |
| 计划渠道 `type` 为空 | `PlannedChannelView.type` 在试跑链路未解析渠道类型，当前恒为 `null`；UI 只展示渠道名 | 不影响隔离与投递判定；如需展示类型，应在渠道解析层补充只读元数据 |
| PostgreSQL 无应用级集成测试 | 现有存储测试使用 SQLite 专用断言，未参数化到 PostgreSQL | V18 已实库回放并验证列 / 默认值 / 外键；完整 Spring 上下文跑 PostgreSQL 留待后续迁移测试改造 |
| OWASP / CI 未在沙箱执行 | 仓库默认 `owasp.skip=true`；NVD 扫描与完整 CI 由 PR 触发 | 以 PR 的 CI 记录为准，合入前需确认 CI 全绿 |
| 018 集成测试既有失败 | `RunEventsIT.syncBoundaryKeepsFiveFieldEnvelope` 在基线 `fb15d57` 同样失败（400 `CONTEXT_BUDGET_EXCEEDED`），与 030 无关，默认门禁因 integration 标签未执行 | 不在本 PR 修复，避免扩大范围；建议在 018 / 019 跟进，或把该用例改为符合预算的样本 |

## 8. 状态

- `spec.md`：已完成（Implemented），TC-030-01~04 与 H0–H6 已勾选并附证据。
- `tasks.md`：T001–T036 全部完成，§9 记录偏差；T028–T034 为独立 review 修复项，T035 为非阻塞清理，T036 为复审 NPE 修复。
- `ROADMAP-018-034.md`：第 14 项（030）已勾选，头部进度修正为 **14 / 17**。
- `AGENTS.md` §10：B 索引补 030 落地行，未完成说明修正为「032–034」。

## 9. 独立 review 修复（2026-12-06，第二轮）

评审结论「需修改」的 7 项均已在原分支追加修复，未 force push。对应测试均纳入 `mvn -B clean verify`。

| 优先级 | 问题 | 修复落点 | 验证 |
| --- | --- | --- | --- |
| P0-1 | 受理非原子；失败可能留下孤儿 `ActiveRun` 或永久杀死 watchdog | `JpaPreflightAcceptancePort` 用 `TransactionTemplate` 将试跑会话、018 接受行、V18 扩展行放在同一事务；`RunCoordinator` 拆为 `prepare` / `activate`，只在事务提交后登记活跃运行；提交后激活失败用 `fail` 收敛；`DefaultPreflightAcceptancePort` 在 V18 写入失败时 `fail` + 软归档会话；watchdog 循环与单运行巡检分别 try/catch，`finish` 在行缺失时返回「未迁移」而非抛异常 | `JpaPreflightAcceptancePortTest.extensionFailureRollsBackAndLaterRunsStillTimeOut`：V18 insert 抛错后无会话 / 018 行 / V18 行、`find` 空、`timeout` 返回 null，随后正常受理的运行仍能被 `sweepExpiredRuns` 收敛为 `TIMED_OUT`；`RunCoordinatorTest.missingRunRowDoesNotBreakLaterDeadlineSweeps`：行缺失时巡检不抛错，后续运行仍按时超时 |
| P1-2 | 测试投递使用原始模型正文，未复用脱敏 / 32 KiB 截断 | `PreflightToolGate` 的 `boundedPreview` 只计算一次，`RecordingSink` 保存 `PreflightPreview` 原样落库；`notify` 投递与报告预览共用同一份文本 | `PreflightPolicyTest.notifyDeliveryMatchesReportPreview`：40k CJK + `sk-...` 输入，接收器正文等于报告预览、不含密钥、≤32 KiB 且 `truncated=true`；`reportPreviewIsSanitizedAndTruncated` 覆盖回退输出路径 |
| P1-3 | PREFLIGHT 运行权限过宽 | `DefaultAccessAuthorizer.requireRunAccess` 的 PREFLIGHT 分支只允许「全局管理员（`isAdmin` 且 `allowedAgents` 为空）」或 `ownerPrincipalId` 本人；scoped ADMIN / AGENT_ADMIN 非属主 403 | `AccessAuthorizerTest.preflightRunAccessIsOwnerOrGlobalAdminOnly` 覆盖全部 `RunAction`；`AgentPreflightIT.rejectsUnauthenticatedAndOutOfScopeOperators` 对报告、SSE、审计、取消入口断言 scoped ADMIN 与 AGENT_ADMIN 均为 403 |
| P1-4 | 试跑会话可经普通 Session / Run / ToolRef / Todo 路由访问 | `DefaultAccessAuthorizer.requireSessionAccess` / `canViewSession` 对 `channel=preflight` 或 `preflight:` 会话统一拒绝；`SessionNotFoundException` 由 `GlobalExceptionHandler` 映射 404「会话不存在」；报告内部仍直接使用 `sessionManager.get` | `AccessAuthorizerTest.preflightSessionIsRejectedOnNormalRoutes`；`SessionApiControllerTest.preflightSessionIsHiddenFromNormalSessionRoutes`（GET / DELETE 404，且不触发归档）；`AgentPreflightIT` 断言 `/sessions/{id}`、`/waiting`、`/tool-refs`、`/todos`、`/runs/stream` 均 404 |
| P1-5 | 失败日志未脱敏 | `PreflightServiceImpl` 失败分支改用 `sanitizer.sanitizeForLog(failure.getMessage())` | 由既有 `SensitiveDataSanitizerTest` 与代码审查覆盖；无新增日志明文 |
| P2-6 | `previewTruncated` 落库后恒为 false | 双轨 V18 增加 `preview_truncated`（SQLite `INTEGER NOT NULL DEFAULT 0`，PostgreSQL `BOOLEAN NOT NULL DEFAULT false`）；`PreflightRunEntity` / repository / `JpaPreflightStore` 全链路映射 | `JpaPreflightStoreTest.reportRoundTrip` 断言 false → true 往返；PostgreSQL 空库 V1–V18 回放后 `information_schema` 与事务内默认 false / 更新 true 实测（§5） |
| P2-7 | SQLite 未开启 `foreign_keys`，约束未真实生效 | `application.yaml` 与 `JpaPreflightStoreTest` 的 JDBC URL 增加 `foreign_keys=on`，连接池连接继承该设置 | `JpaPreflightStoreTest.foreignKeysEnforced` 断言 `pragma foreign_keys=1`、孤儿扩展行插入被拒、仍有扩展行的父运行删除被拒（`DataAccessException`） |

复审补充（2026-12-06，第三轮）：取消 / 超时 `token.cancel` 中断工作线程时，`finish` 的非 owner 等待分支可能在 owner 写入 `run.outcome` 前解引用导致 NPE。`await` 现返回是否真正等到 latch，非 owner 仅在 `completed && outcome != null` 时返回内存终态，否则回退 `store.findById` 的已持久化视图；终态仍由 owner 唯一 CAS 迁移。新增 `RunCoordinatorTest.interruptedWaiterDoesNotThrowAndKeepsSingleTerminal`：用阻塞中的 owner 写入复现「工作线程被中断后进入非 owner 分支」，旧实现必现 NPE，新实现无异常且只写一次终态。全量验证日志中 `NullPointerException` 计数为 0。

补充（非阻塞项）：`AgentsPage.vue` 增加 `preflightDisposed` 与轮询清理，卸载后不再回写；删除未使用的 `StartPreflightRequest`；`PreflightReportAssembler` 严格按 `runId` 过滤工具与 Hook 审计；`RecordingSink.persist()` / `flush()` 记录报告落库时机；`PlannedChannelView.type` 恒为 null 已按限制记录（§7）。PostgreSQL 仍为迁移回放 + 实库断言，不是应用级上下文测试（§7）。
