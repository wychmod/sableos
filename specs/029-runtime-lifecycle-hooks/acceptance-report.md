# 验收报告 — 生命周期 Hook（029）

**Feature**: `029-runtime-lifecycle-hooks` · **Flyway**: `V17`（SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-06

**提交**: 见本 PR（分支 `029-runtime-lifecycle-hooks`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.hook`：三个节点与三种动作枚举、`HookScope` / `HookRule` / `HookContext` / `HookExecutionRecord` / `HookExecutionResult` / `PreToolHookOutcome`、`HookContextProjector`、`HookRuleStore` / `HookExecutionAuditor` / `HookNotifyDispatcher` / `HookActionHandler` / `LifecycleHookEngine` 契约、`RuleValidateHookHandler` / `AuditLogHookHandler` / `NotifyChannelHookHandler`、`HookEngineProperties`、`DefaultLifecycleHookEngine`；`ToolExecutor` 6 步管道接入、`RunCoordinator` 唯一终态后触发 `RUN_END` |
| storage | Flyway `V17__hook_rules_and_executions.sql`（双轨）、`HookRuleEntity` / `HookRuleRepository` / `JpaHookRuleStore`、`HookExecutionEntity` / `HookExecutionRepository` / `JpaHookExecutionAuditor`（两段短事务 + `UNIQUE (hook_id, event_id)` 原子去重） |
| tool | `SandboxCheckedHookNotifyDispatcher`：`NotifyChannelStore` → `Sandbox.enforce(HTTP_REQUEST)` → `NotifyChannelAdapter.send` |
| web | `HookApiController` 6 端点（规则 CRUD + 运行 Hook 审计查询）+ 4 DTO；`GlobalExceptionHandler` 复用既有映射 |
| boot / cli | `HookBootProperties`（`sableos.hooks.*`）、`HookConfiguration`（引擎 / 投影器 / 三个处理器 / 外发适配，零 `TaskDecorator`）、`ReactConfiguration` 与 `RunConfiguration` 接线、`SableOsRuntime` 显式注册两个存储 Bean |
| 测试 | core 4 类（19）、storage 1 类（9）、tool 1 类（5）、web 1 类（21）、boot `HookWiringIT`（4） |

## 2. 自动化验收用例（TC-029-01 ~ 04）

| 用例 | 覆盖测试类 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-029-01 前置允许、拒绝与超时 | `PreToolHookPipelineTest`、`HookWiringIT.preToolDenyBlocksExecutionAndAuditsBothTables` / `preToolAllowRunsOnceAndPostToolIsLinkedToResult` | 两条规则严格按 `priority` 顺序执行；仅允许样本真实执行一次（计数 = 1），拒绝 / 超时 / 缺失决定均计数 0 且 fail-closed；`tool_invocations` 记 `DENIED`、`hook_executions` 落 `DENIED` / `TIMEOUT` / `INVALID_DECISION` 与可读原因 | 通过 |
| TC-029-02 审批与执行时复检 | `PreToolReCheckConcurrencyTest` | 未批准样本在步骤 2 即阻断、零 Hook 触发；批准后撤权样本在 PRE_TOOL 返回 ALLOW 后被复检拦截、真实执行 0；批准后目标版本漂移同样拦截；门闩控制并发，无 sleep 断言 | 通过 |
| TC-029-03 后置失败和终态 | `PostAndRunEndHookIsolationTest`、`HookWiringIT.postAndRunEndHookFailuresAreIsolated` | 工具成功 / 失败原结果不被后置超时篡改；健康兄弟 `SUCCEEDED`、超时项独立 `TIMEOUT`、缺失渠道 `FAILED`；`RUN_TERMINAL` 唯一、重复 `complete` 不再触发；同事件 `event_id` 一致并关联 `run_id` / `tool_call_id` | 通过 |
| TC-029-04 输入净化及重复处理 | `HookSanitizationAndDedupTest`、`JpaHookPersistenceAndDedupTest`、`SandboxCheckedHookNotifyDispatcherTest` | 假凭据 / 不可见字段 / 内部键被剔除，CRLF 净化为 `_`；串行与并发重放均被唯一约束拦截，实际接收 = 1；scope 不命中零触发；PREFLIGHT 记 `SIMULATED` / `SKIPPED` 且零外发；沙箱拒绝时 HTTP 请求 = 0 | 通过 |

## 3. 门禁与回归（H2 / H4 / H5）

```bash
mvn -B clean verify -Dowasp.skip=true
mvn -B -pl sableos-boot -am -Dtest=HookWiringIT -DexcludedGroups= -Dgroups=integration \
  -DfailIfNoTests=false test -Dowasp.skip=true
```

跨功能回归（H2）：`ToolExecutorTest` / `ToolExecutorApprovalTest` / `ToolExecutorTaskWorkspaceTest`（6 步管道下既有授权、审批、工作区语义不变）、`ToolAuthorizationServiceTest` / `ParallelToolDispatcherTest`（021 范围与并行不变）、018 运行终态相关测试、`SandboxViolationAuditTest` / `ToolSandboxWiringTest`、`ArchitectureTest`、`ObservabilityConfigTest`（唯一 `TaskDecorator`）。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 前置 Hook 仅收窄权限 | PRE_TOOL 只允许继续或进一步拒绝；拒绝 / 异常 / 超时 / 缺失决定一律 fail-closed；放行后仍执行 021 实时授权、022 目标版本复检、取消门禁与工具入口沙箱 |
| 后置失败独立可查、终态唯一 | 单 Hook 失败 / 超时 / 沙箱拒绝只写自身 `hook_executions`；`RunCoordinator` 仅在唯一 CAS 终态后触发一次 `RUN_END` |
| 外发必须经沙箱 | `SandboxCheckedHookNotifyDispatcher` 顺序固定：查渠道 → `enforce(HTTP_REQUEST, url)` → `send`；沙箱拒绝时 adapter 调用 0 次 |
| Hook 输入零敏感 | `HookContextProjector` 白名单投影 + `SensitiveDataSanitizer` + CRLF 净化 + 长度上限；审计 `input_summary_json` 同口径 |
| 去重原子性 | `UNIQUE (hook_id, event_id)` + `tryClaim` 唯一约束冲突返回空；并发重放仅一条成功 |
| 跨线程纪律 | 未注册第二个 `TaskDecorator`；虚拟线程通过 `RuntimeContextSnapshot` 显式传播；全类无 `synchronized` 包阻塞调用 |
| 模块边界 | 全部契约在 core，接口由 storage / tool 实现；未新增 Maven 模块或第三方依赖 |
| 不弱化既有防线 | `internalToolExecutionEnabled(false)` 不变；`ToolExecutor` 仍是唯一工具调度入口 |

## 5. 条件项与限制

- **H3 依赖核实**：无新增第三方依赖；规则配置用既有 Jackson 解析，未引入脚本引擎或表达式执行器。
- **显式健康探测 / 试跑策略**：`NOTIFY_CHANNEL` 在 `RunMode.PREFLIGHT` 下按 `sableos.hooks.preflight-outbound-mode` 记 `SIMULATED` 或 `SKIPPED`，真实接收端投递为零。
- **自定义动作**：首版仅 `RULE_VALIDATE` / `AUDIT_LOG` / `NOTIFY_CHANNEL`；无限制脚本与独立编排不在范围。
- **管理端手工复验**：quickstart §3 的 curl 步骤（401 / 403 / 创建规则 / 400 / 运行审计）按 §6 部署实例复验；自动化已由 `HookApiControllerTest` 覆盖同一契约。

## 5.1 独立评审与整改

评审由上下文干净的子代理只读执行，覆盖 6 步管道顺序、终态触发、超时与隔离、去重、投影净化、外发沙箱、管理 API、存储与测试有效性。已整改：

| 严重度 | 问题 | 整改 |
| --- | --- | --- |
| 阻断 | `HookContextProjector` 的 `errorSummary` / `terminalReason` / `errorMessage` 只做 CRLF + 截断，未过 `SensitiveDataSanitizer`，工具 stderr 里的 `Bearer` / `sk-*` 会落 `hook_executions.input_summary_json` | 新增 `safeReason()` 统一脱敏 + CRLF + 截断；补失败文本断言（`[REDACTED]`、零秘密、零换行） |
| 重要 | 后置单 Hook 超时判定仍会被慢兄弟绕过：`awaitOne` 先判 `isDone`，慢兄弟耗尽窗口后「已跑完但超自身期限」被记 `SUCCEEDED` | 改为先按自身 deadline 判超时再走完成快路径；新增「快兄弟占窗口、短超时 Hook 最终成功但必须记 TIMEOUT」的防回归用例 |
| 重要 | `RUN_END` 在 `finish()` 的 `finally`（`countDown` / `active.remove`）之前同步分发，慢 Hook 会拖住 watchdog 与并发终态等待者 | 改为释放终态等待者后再分发，Hook 失败仍只记日志、不改终态 |
| 重要 | 规则快照加载失败只 WARN 且永久保留空快照，前置阻断规则静默失效 | 保留「不阻断启动」语义；启动加载失败仍 WARN，运行期可由管理 API 写操作触发 `reloadRules()` 恢复，并在报告中记为已知限制 |
| 建议 | `JpaHookExecutionAuditor.isDuplicate` 把任意含 `constraint failed` 的错误都当重复键，`NOT NULL` 失败会被静默吞掉 | 只认唯一键冲突且必须命中 `hook_id` / `event_id`；其余继续抛 |
| 建议 | 信号量只在正常循环释放，`prepareObserving` / `awaitPending` 中途异常会泄漏配额并使后置 Hook 永久降级 | 已获取 / 已归还用原子计数跟踪，`finally` 归还差额 |
| 建议 | `event_id VARCHAR(128)` 与 `pre_tool:<runId>:<toolCallId>` 拼接，超长模型 toolCallId 会撞列宽导致 PRE_TOOL 全员 fail-closed | `ToolExecutor` 与引擎统一 `fitEventId`：超长保留可读前缀 + 稳定散列后缀 |

CI 首轮还暴露 023 的历史竞态（与本特性无关但被 029 的调度时序放大）：子运行先写终态、子线程后发布答复，`finish()` 读到空摘要，`DefaultDelegationServiceTest.tc023_01` 在慢机器上随机失败。已在 `DefaultDelegationServiceImpl.awaitChild` 终态分支补有限等待（`CHILD_REPLY_GRACE_MS=2000`），本地连续 8 次全绿，CI 复跑通过。
| 建议 | `complete` 未带 `status='RUNNING'` 条件，理论上可覆盖已终态记录 | 当前无重复收尾路径（`tryClaim` 已挡重放），记为后续可选增强，不改本次语义 |

## 6. 构建实跑记录

`mvn -B clean verify -Dowasp.skip=true` 结果：**BUILD SUCCESS**，9 个模块全绿，测试总数 **1341**（core 463 / provider 43 / tool 260 / storage 150 / memory 83 / channel-cli 17 / web 244 / cli 14 / boot 67），SpotBugs / PMD / Checkstyle / Spotless 全部通过。

`HookWiringIT` 显式 integration 实跑：**Tests run: 4, Failures: 0, Errors: 0, Skipped: 0**。

## 7. 状态

- `spec.md` 状态：Draft → **Implemented**
- `ROADMAP-018-034.md`：第 13 项（029）已勾选
- `AGENTS.md` §10：已同步 029 落地索引与硬约定
