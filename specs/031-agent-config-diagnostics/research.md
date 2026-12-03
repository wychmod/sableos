# Phase 0 调研 — Agent 配置和依赖诊断

## D-01 · 注册 Profile 与工作区源文件

**决定**：`ProfileRegistry.get(name)` 是生效 Profile 的来源。当前磁盘定义经 `AgentDefinitionFile.locate` 定位，由 `AgentLoader.parse` 纯内存派生后比较。报告给出 `observedAt` 及来源状态 `MATCHES_REGISTERED`、`PENDING_RELOAD`、`MISSING`、`INVALID` 或 `UNKNOWN`。正文与绑定按 `ContextLoader` 的即时读取规则表示来源和可用性。

**依据**：`AgentLifecycleService.refresh` 成功登记后注册表才接受新 Profile，`ContextLoader.systemPrompt` 每次现读正文与绑定。一次查询重用同一份不可变 Profile，最后核对注册引用，变更后重试一次。注册表与各依赖快照有各自的观测语义。

**备选**：重读整个 `AGENT.md` 作为当前配置会令未生效声明抢占已登记版本。从曾用 Prompt 反推则会混入历史或当前会话数据，并丢失来源信息。

## D-02 · Provider、工具与 Skill 复用运行时规则

**决定**：从运行时 Provider 显式映射取得登记、协议和凭据配置态，模型能力由 020 `ModelCapabilityRegistry` 解析。工具采用 021 `resolveScope(profile, ToolGrant.fromProfile(profile))`，并对未进入范围的声明工具复用 021 裁决状态。诊断不持有运行授权，结果表示普通 Profile 的默认可用范围。Skill 逐项投影受控相对软链接解析得到的名称、逻辑来源与失败码。

**依据**：`ProviderConfiguration` 已将受校验的配置和实例映射传给 `SpringAiProviderServiceImpl`。`ContextLoader` 负责 Skill 读取及真实路径边界，由同一解析入口支撑运行提示词和诊断，报告可以定位断链及缺失说明。单条绑定异常作为报告行呈现，其他可用行仍可读。

**备选**：将 Spring 模型 Bean 或全局工具列表作为来源会混入目标 Agent 未授权的依赖。调用 `systemPrompt` 后解析正文也无法独立定位每项故障。

## D-03 · MCP 来源、时效与作用域

**决定**：关联服务集合来自 Profile 声明的 `mcpServers` 加上 028 对声明工具查到的服务归属。对每个关联服务读取 `McpServerRegistry.findStatus`。无快照时，用定义的存在性识别 `UNKNOWN` 或 `UNCONFIGURED`。保留状态快照的观测时间和配置版本，时间差达到 5 分钟标记 `stale`。`loadedToolCount` 直接取服务快照，Agent 的工具列表仍按自己的有效范围裁决。

**依据**：028 的 `McpClientService` 同时服务 MCP 管理端点与诊断。配置后未探测用 `UNCHECKED` 表示，尝试失败用 `UNREACHABLE`，过期观测仍保留原结果和时间。在慢连接和状态变化时，页面可解释观测先后。

**备选**：维护独立状态表增加同步问题，查询时刷新 MCP 还会改变连接和工具注册。

## D-04 · 先授权，再投影安全字段

**决定**：以 [018 信任模型](../018-live-run-events/contracts/rest-sse-api.md#11-可信凭证来源)验证主体，目标名有效后要求 Agent 管理权，再读取 Profile 或依赖。全局管理员和具有对应对象授权的 Agent 管理员可访问。对诊断 DTO 明确列出安全字段，凭据只输出状态，路径只输出逻辑来源。依赖错误使用固定问题码及文案。日志记录观测结果和脱敏的关联字段。

**依据**：原 Agent Controller 仍承载旧流程。独立 Controller 能让新增 GET 的入口保护、错误投影和缓存控制可单独验证。018 净化器可处理具名标识中的已知秘密和控制字符。原始异常、命令、环境变量、URL、凭据引用与绝对路径应当始终留在对应子系统内部。

**备选**：借助页面隐藏按钮不能保证服务端隔离，对原有对象直接序列化也会扩大公开字段。

## D-05 默认诊断与可选能力

**决定**：首版覆盖已登记对象的被动报告与授权页面。草稿诊断适用条件是未来有独立的草稿诊断入口和与草稿同版本的依赖视图。显式健康探测适用条件是现有 `ProviderHealthProbe` 支持按目标选择、受控时限和无模型调用。在本轮任务拆分与验收时，两项条件均记为未启用。终端可凭 018 认证请求同一个 REST，原 `status` 保持轻量，仍输出工作区、会话库和 Agent 目录数。

**依据**：当前 `HttpProviderHealthProbe.probe()` 顺序检查整个清单，`SystemApiController` 的 `/info` 会触发该方法。管理台 `AdminLayout` 的挂载与全局刷新会查 `/info`，因此诊断用独立路由并让该路由按需刷新安全报告。诊断报告采用 `UNCHECKED` 表示已登记 Provider 的连通性未观察，MCP 独立显示既有观测。发现问题后，维护者可按权限显式发起 [030 试跑](../030-agent-preflight-run/spec.md)。

**备选**：在页面加载时并发拉取 `/info` 会扩大健康探测范围，无法满足 FR-005 的默认只读边界。另设本地自动启动运行时的命令，会看到另一个进程的注册表并可能启动 MCP。

## 依赖核实

本计划依赖仓库内 Java 契约和现有管理台构建链。第三方依赖沿用父 POM 和前端 lockfile 的版本，031 的快照聚合不直接调用外部 SDK。实现期以 [quickstart.md](quickstart.md) 的既有 `HttpProviderHealthProbeTest`、`McpClientServiceTest` 和新验收夹具核对行为。
