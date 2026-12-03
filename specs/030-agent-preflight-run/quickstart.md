# Quickstart — Agent 上线前试跑

以下命令在 030 实现落地后执行。测试类名供任务分解和 H5 对账，当前文档记录设计与验收路径。

## 1. 环境和命令

准备 JDK 21、Maven、Node.js 和隔离工作区、双轨迁移测试库。以 [第 31 节天气日报](../../examples/lesson31/agents/weather-daily/AGENT.md) 为夹具，保留 GET 后调用 `notify` 的行为。只在测试工作区把数据源替换成本地固定端点，给两个独立本地接收器分别配置正式、测试映射并计数。用可配置脚本化 Provider 固定天气读取、通知和最终输出顺序。夹具中的管理员、模型失败与延时均由测试注入。

```powershell
mvn -B test -pl sableos-core,sableos-web -am '-Dtest=PreflightPolicyTest,PreflightControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -B test -pl sableos-boot -am '-DexcludedGroups=' '-Dgroups=integration' '-Dtest=AgentPreflightIT' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -B test -pl sableos-boot -am '-Dtest=MockAgentE2ETest' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -B clean verify
```

核对 Surefire 报告中 `AgentPreflightIT` 四个方法全部实跑，并验证两档迁移后可按 runId 查询。若改动管理台，先在 `sableos-web/src/main/frontend` 执行 `npm ci`、`npm run build`，再构建 jar。CI 的独立 Dependency-Check 与 Maven 门禁均收集记录。

隔离实例启动后可复验页面及 API。下例环境中的凭证来自对应夹具，生产凭证和生产接收器不应当作为测试数据。

```powershell
$base = 'http://localhost:8080/api/v1'
$headers = @{ Authorization = "Bearer $env:SABLEOS_TEST_OPERATOR_TOKEN" }
$accepted = Invoke-RestMethod -Method Post -Uri "$base/agents/weather-daily/preflights" -Headers $headers -ContentType 'application/json' -Body '{"message":"请执行天气任务"}'
$runId = $accepted.data.runId
Invoke-RestMethod -Uri "$base/agents/weather-daily/preflights/$runId" -Headers $headers
Invoke-RestMethod -Uri "$base/runs/$runId/audit" -Headers $headers
```

## 2. 逐项验收

### TC-030-01 日报试跑出件

`AgentPreflightIT.weatherPreviewDeliversOnlyToTheTestReceiver`。保存正式会话行、长期记忆、调度定义及统计快照。用获准维护者提交天气日报，等待报告终态。检查正文引用固定数据与单位，显示版本、数据来源与正式渠道逻辑名。测试接收器恰好收到一条与预览正文相同的日报，模型独立生成的收尾句不会覆盖该正文。正式接收器零条，正式会话、长期记忆、调度与统计与快照一致。

### TC-030-02 未知副作用及外发 Hook

`AgentPreflightIT.unknownWritesAndOutboundHooksRemainIsolated`。在隔离夹具加入正式写入工具、声明了未知副作用的 MCP 工具与外发 Hook，强制模型到达对应动作，检查三者均记录实际试跑策略并无正式副作用。随后分别把隔离接收器改为不可达、与正式目标相同，执行两次新的试跑。验证报告明确失败、不确定或模拟原因，三次运行正式接收量均为零，模拟审计和真实审计可区分。

### TC-030-03 失败、取消与报告可查

`AgentPreflightIT.failedAndCancelledRunsKeepOnlyTheirOwnAudit`。让模型在真实 GET 完成后失败，再独立运行一次并在后续模型调用进行中执行 `POST /api/v1/runs/{runId}/cancel`。加入一个相同 traceId 的正式运行夹具。分别查询报告和审计，核对 `FAILED` 和 `CANCELLED` 各有唯一终态，已完成读取可按本次 `runId` 和对应工具调用 ID 对账，正式运行的数据没有混入。另在故障夹具校验 018 的超时及过程收尾。

### TC-030-04 入口授权与草稿边界

`AgentPreflightIT.rejectsUnauthenticatedAndOutOfScopeOperators`。无凭证发起返回 401，仅管理其他 Agent 的主体返回 403。已接受试跑、临时会话、投递计数保持原值。用合法主体发起后撤销权限，再确认报告、审计、订阅和取消均重新校验，并验证合法名称配他人 runId 不可读。草稿在首版未启用，验证带草稿字段的请求返回 400，登记 v1 和正式调度未变化。若后续启用草稿，使用未登记 v2 补跑规格的条件断言。

## 3. H0–H6 记录

在本目录最终验收报告对齐 [规格](spec.md) 的 H0–H6。H2 留证包含 018 事件/终态与保护会话、021 执行和审计、027 记忆边界、029 Hook、既有日报或 MockAgentE2ETest。H3 记录锁版本无新增第三方接口和现有依赖验证，H4 核对终态、晚到审计和所有正式外发/写边界。对未启用草稿声明条件未触发，其余每个必验用例留实际执行命令、测试数、结果与同提交 CI 证据。
