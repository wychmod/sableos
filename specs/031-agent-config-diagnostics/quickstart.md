# 验收指南 — Agent 配置和依赖诊断

本页列出实现后的复验步骤。新测试类、路由与验收报告在实施阶段落地，当前文档记录期望结果。

## 1. 准备

- 使用 JDK 21、Maven 和已有管理台的 Node/npm 环境。在临时工作区启动测试实例，数据库与任务数据使用隔离夹具。
- 配置两个 Agent 目录 `agents/daily-a` 和 `agents/daily-b`，分别选择不同模型、工具和 Skill 绑定。为 A 准备一个断链以及正常绑定，为 B 准备成功绑定。Windows 实跑需要允许测试进程创建相对软链接。
- 配置 018 的测试主体。A、B 分别只有对应目标管理权，另有全局管理员及匿名样本。配置一个 028 已连接的 stdio 服务（两条工具）、一个远端失联样本、一个未检查样本和一个与目标 Agent 无关的服务。注入固定 `Clock` 及可计数模型、探测端点和 MCP 传输。
- 用固定门闩暂停或继续 `WorkspaceWatcher` 发布操作，在刷新前后确定性检查 Profile，避免使用睡眠猜测生效时间。

## 2. 确认既有契约与实施后的门禁

在仓库根运行以下命令。带 031 名称的测试为计划新增项，最终类名与方法映射应记录在验收报告。

```powershell
mvn -B -pl sableos-boot -am test "-Dtest=HttpProviderHealthProbeTest,McpClientServiceTest,ContextLoaderTest,ProfileRegistryRuntimeTest,AgentApiControllerTest,AgentDiagnosticsServiceTest,AgentDiagnosticsApiControllerTest" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -pl sableos-boot -am test "-DexcludedGroups=" "-Dgroups=integration" "-Dtest=AgentDiagnosticsIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B clean verify
```

管理台改动需在发布包构建前生成静态资源。

```powershell
Push-Location sableos-web/src/main/frontend
npm ci
npm run build
Pop-Location
mvn -B package
```

## 3. 按用例复验

### TC-031-01 · 对照两个 Agent 的生效版本

1. 以全局管理员读取 A、B 的报告并核对各自 Profile、模型、任务指令的逻辑来源、工具范围和工作区相对目录。A 的断链显示 `MISSING/BROKEN_LINK`，其正常绑定仍以 `EFFECTIVE` 返回。
2. 修改 A 的磁盘定义为另一个可解析模型。暂停文件监听的登记步骤后再次读取，期望报告仍显示已登记模型并标记 `PENDING_RELOAD`。继续登记后再次读取，期望显示新模型及 `MATCHES_REGISTERED`。
3. 将 A 的磁盘定义换为不可解析样本，期望当前报告保留已登记字段并显示 `INVALID`。两份报告有各自 `observedAt`。

自动化落点为 `AgentDiagnosticsIT.reportsRegisteredProfileAndPendingDiskChanges`。

### TC-031-02 · 服务状态来源和数量

1. 读取与 A 相关的服务。stdio 应有 `AVAILABLE` 和工具数 `2`，远端为 `UNREACHABLE`，新配置服务为 `UNCHECKED`。用 028 同一注册表校对服务名、传输类型、配置版本和工具计数。
2. 设测试时钟晚于已连接夹具的 `lastCheckedAt` 五分钟，复查仍保留原状态、计数和观测时刻，同时 `stale=true`。再加入明确缺配置的服务及缺快照的已配置服务，分别核对 `UNCONFIGURED` 与 `UNKNOWN`。
3. 比较前后 MCP 启动、重连、刷新计数，应相等。报告只出现与 A 有关的服务。

自动化落点为 `AgentDiagnosticsIT.reportsAuthoritativeMcpStatusAndFreshness`。

### TC-031-03 · 净化与范围

1. 准备带秘密标记、CR/LF、URL 查询参数、内部路径和异常堆栈的 MCP 失败夹具，以及配置了假凭据的 Provider。以 A 管理员、本地带 A 凭证的终端、B 管理员和匿名调用分别请求 A。期望依次得到 200、200、403、401。
2. 用 B 管理员查询一个同时不在其授权范围且未注册的名称，期望与查询 A 的 403 信封相同（时间与链路标识除外）。断言拒绝请求在依赖读取前结束。合法响应保留固定错误摘要和凭据配置态，仅暴露逻辑路径。
3. 直接打开管理台 A 诊断页并检查页面和浏览器请求。以无权身份直达该页时无诊断数据，换 Agent 或切换无权主体后的页面也不沿用上一份报告。扫描响应、终端输出和捕获日志，秘密标记及夹具的内部路径出现次数为零。

部署受控测试实例后，PowerShell 可用环境中的测试凭据查看获准响应。

```powershell
$diagnosticsUri = 'http://localhost:8080/api/v1/agents/daily-a/diagnostics'
$authHeader = @{ Authorization = "Bearer $env:SABLEOS_DIAGNOSTICS_TEST_TOKEN" }
(Invoke-RestMethod -Uri $diagnosticsUri -Headers $authHeader).data | ConvertTo-Json -Depth 8
```

自动化落点为 `AgentDiagnosticsApiControllerTest.rejectsUnauthorizedBeforeAccessingSources` 和 `AgentDiagnosticsIT.redactsReportAndLogs`，页面可见性通过部署实例复验。

### TC-031-04 · 默认只读与可选探测

1. 记录工作区定义、进程注册和计划任务快照，记录 Provider HEAD、模型推理、工具执行、MCP 连接及两类审计的基线计数。
2. 重复 GET 诊断并在管理台诊断页初次挂载后多次刷新报告。期望快照与计数不变。浏览器网络记录中诊断路由没有 `/info` 请求。原 `sableos status` 按既有轻命令复测。
3. 首版验收将显式探测与草稿诊断记为条件未启用。将来满足 [D-05](research.md#d-05-默认诊断与可选能力) 的启用条件时，另跑目标粒度、超时及无模型调用的断言。

自动化落点为 `AgentDiagnosticsIT.readsWithoutModelProbesOrMutations`。在验收报告记录用例结果、实跑数、提交版本、部署环境和相应 CI 记录。
