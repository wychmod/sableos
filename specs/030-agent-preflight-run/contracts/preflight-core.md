# Core Contract — 试跑执行与投递边界

## 1. 服务、授权与受理

以下契约在 `com.sableos.core.preflight`，沿用 018 `Principal`、`RunRecord`、`RunContext` 和 021 `ToolExecutionMode`。

```java
public interface PreflightService {
  RunRecord start(Principal principal, String profileName, String message);
  PreflightReport get(Principal principal, String profileName, String runId);
}

public record PreflightConfigSnapshot(
    Profile profile, String staticContext, String configVersion, Instant observedAt) {}

public interface PreflightStore {
  void insert(PreflightRun run);
  Optional<PreflightRun> findByRunId(String runId);
  void updatePreview(String runId, PreflightPreview preview, Instant observedAt);
  boolean claimTestDelivery(String runId, String toolCallId, String targetAlias, Instant now);
  boolean recordTestDeliveryWithoutSend(String runId, String toolCallId, TestDeliveryResult result);
  void settleTestDelivery(String runId, String toolCallId, TestDeliveryResult result);
}
```

- 030 与 [031](../../031-agent-config-diagnostics/contracts/diagnostics-core.md) 在 018 `AccessAuthorizer` 增补同一个 `requireAgentAdmin(Principal, String profileName)`。全局 `ADMIN` 在管理范围为空时有效，有范围的 `ADMIN` 或 `AGENT_ADMIN` 只可管理范围内的 Agent。先核验身份与 Agent 范围，再取该 Agent 的运行。配置声明的只读操作者范围不能自行变更。
- 018 协调器增加内部试跑受理入口，由服务端设置 `RunMode.PREFLIGHT`、`entryPoint=web_preflight`，并以现有 018 运行预算和 60 秒中的较小值计算 deadline。它先检查准入与对象授权，再用 `SessionManager.openOwned("preflight", principal.id(), profileName, NEW, principal.id(), PROTECTED)` 建立空会话。会话、018 接受行及 V18 行在同一事务写入。事务成功后再提交虚拟线程，提交失败使用 018 的失败终态。客户端提供的会话、模式或运行标识均不被接受。
- 运行从同一 AgentService/ReActLoop 执行路径取已捕获 Profile、正式 ContextLoader 生成的静态上下文及临时会话。捕获的静态上下文只存运行内存，按实际执行输入给报告标注版本。AgentService 正常的落会话步骤仅保存这条受保护会话。试跑会话从普通列表、普通消息、普通固定会话和直接读写会话路由中排除。
- 运行权限收窄至拥有该试跑的受权维护者及全局管理员。018 复用的运行状态、审计、事件及取消都在中央执行这一规则。运行处理使用 `RuntimeContextSnapshot` 跨线程安装模式、主体、trace 和工具上下文。若运行遭中断，仅 018 决定唯一终态。

## 2. 工具执行和 Hook

| 判定 | 模式及动作 |
| --- | --- |
| 授权、已撤权、原沙箱或 PRE_TOOL Hook 拒绝 | `DENIED`，记录安全原因，调用计数为零 |
| 已验证读工具且命中试跑准入、当前目标和既有沙箱 | `REAL`，按已核验来源记录结果。首版含受控 `http_get`，只允许固定的 GET 终点，拒绝重定向 |
| 已授权 `notify` | 复用生产渠道解析，并交给独立测试投递。只有确实开始的测试发送记 `REAL`。报告保留生产计划与实际测试结果两个字段 |
| 明确支持安全模拟的操作或总开关关闭的测试通知 | `SIMULATED`，串联告知模型模拟结果，任何生产网络及文件写入为零 |
| 其他写入、未知 Shell/MCP、本次未获准读取、人工交互、委派、显式长期记忆写入 | `SKIPPED`，报告跳过原因，受保护的生产目标和长期记忆保持原值 |

在 021 的统一执行闸口做试跑判定，授权、可用性与 Hook 拦截不能被试跑结果放宽。所有终结的调用只通过一条带 `runId`、`toolCallId` 与 `executionMode` 的 018 审计入口落库。021 的位置参数重载桥接至同一入口。JPA 实现覆盖该入口并保留字段。共享 traceId 只用于检索日志。

027 的自动候选写入检查 `RunMode.PREFLIGHT` 并跳过。029 的 `PRE_TOOL` 拦截有效，`POST_TOOL` 与 `RUN_END` 外发 Hook 在所有试跑中只能模拟或跳过，即使管理员配置了测试接收器。审计组装通过 029 存储按 runId 读取，结束节点无需工具调用 ID。

## 3. 测试接收器与取消

1. NotifyTools 提取生产渠道解析的只读步骤给正式和试跑共享。命名规则保持按名解析，缺省、空白和 `default` 取注册表首个。计划里只出现允许披露的逻辑名与类型。将首个有效 `notify.content` 经过共享脱敏和大小限制后作为报告正文，也用这份正文投递测试接收器。模型的简短收尾不会覆盖日报正文。没有通知意图时，报告显示最终回复或最后一段可用生成内容。
2. 仅当部署对该 Agent 和逻辑渠道有隔离映射，且测试接收端及传输配置当前有效时，才在工具中考虑实际测试发送。发送地址由映射解析，试跑输入和模型工具参数均无法指定它。当前生产目标和测试目标通过规范化 URL/主机、受管测试接收端的归属及独立网络路由确认隔离。存在地址重合、等价别名或无法确认归属时模拟或明确失败，测试 HTTP 适配器拒绝重定向。
3. 发送前在试跑准入临界区检查未取消且未到 deadline、保留一次尝试槽位，然后用实际剩余预算执行。如果拒绝发生在已有槽位之后，将槽位结算为 `FAILED` 并记录无外发。取消发起后不允许新动作越过闸门。已经开始的请求必须协作中断，若无法确认远端是否接收则记 `UNKNOWN`。只有明确成功才显示 `DELIVERED`。不重发同一个 runId。
4. 无发送的选择通过 `recordTestDeliveryWithoutSend` 从 `NOT_REQUESTED` 条件写入 `SIMULATED` 或 `FAILED`。重复工具调用保留首次结论，审计其实际跳过。只有实际开始的投递才沿用正在执行的槽位补写结果。
5. 模型或依赖错误、超时及取消均使用 018 终态。报告展示已观察的数据及当前审计断面，正在收尾的真实步骤允许随后补齐。管理台应按实际投递状态展示 `IN_PROGRESS` 或 `UNKNOWN`。

可选临时附件在 034 生效后用 [临时产物契约](../../034-temporary-artifact-retention/contracts/artifact-core.md) 注册为 `PREFLIGHT_ARTIFACT`，位置使用由部署控制的 `${workspace.root}/artifacts/preflight`。附件与 V18 的报告基线分别留存。读取受保护附件须获得 034 租约并展示实际状态。
