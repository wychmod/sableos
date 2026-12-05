# Tasks: Agent 配置和依赖诊断

**Feature**: `031-agent-config-diagnostics` | **Branch**: `031-agent-config-diagnostics` | **Flyway**: 无新增迁移

> 输入：[spec.md](./spec.md) · [plan.md](./plan.md) · [data-model.md](./data-model.md) · [research.md](./research.md) · [contracts](./contracts) · [quickstart.md](./quickstart.md)
> 硬不变量：默认诊断**只读**（零模型调用、零 MCP 重连、零工具执行、零审计写入）；先授权再查找目标（403 与目标是否存在无关）；凭据只出状态、路径只出逻辑来源；MCP 状态必须来自 028 `McpServerRegistry` 同一权威源，不另建第二套；不新增 Maven 模块、不新增第三方依赖、不新增表。

## Phase 0 · 开工与依赖（H0/H3）

- [x] T001 核对前置（018 对象授权、020 能力注册表、021 有效工具、028 MCP 快照）已在 main；确认零新增依赖与零迁移
- [x] T002 H3 核实：`ModelCapabilityRegistry.resolve` 为纯内存、`McpServerRegistry` 全为只读快照方法（`listStatuses` / `findStatus` / `findDefinition` / `listDefinitions` / `ownerServerOfTool`）
- [x] T003 读实现：`ProfileRegistry` / `AgentLoader.parse` / `AgentDefinitionFile` / `AgentStore.resolveWithin` / `ContextLoader` / `ToolAuthorizationService.resolveScope` / `SensitiveDataSanitizer` / `AccessAuthorizer`

## Phase 1 · core 契约与聚合

- [x] T004 `core/diagnostics` 值对象：`AgentDiagnosticsReport` / `ProfileView` / `ProviderView` / `ToolView` / `SkillView` / `McpView`，枚举 `DefinitionState` / `ProviderConfigState` / `ToolState` / `SkillState` / `DependencyStatus`
- [x] T005 `ProviderDiagnosticsSource` + `ProviderMetadata` 接口；`DiagnosticsSnapshotConflictException`
- [x] T006 `AgentDiagnosticsService.inspect(Principal, String)`：读取顺序（授权 → 名字校验 → 对象鉴权 → Profile 快照 → 磁盘派生对照 → 正文/Skill → Provider → 工具 → MCP → 复读一次）

## Phase 2 · 各来源接入

- [x] T007 `AccessAuthorizer` 新增对象级 `requireAgentAdmin(Principal, String)`（全局 ADMIN / 显式 allowedAgents；AGENT_ADMIN 空集合不授权）
- [x] T008 Provider 视图：`ProviderDiagnosticsSource` 装配实现从 `ProvidersProperties` 安全投影（`UNCONFIGURED` / `INVALID` / `EFFECTIVE`），仅有效实例调 `ModelCapabilityRegistry.resolve` 取来源
- [x] T009 工具视图：`ToolGrant.fromProfile` + `resolveScope` 得 EAGER/DEFERRED；声明但不可用/缺失/被拒分别 `UNAVAILABLE`/`MISSING`/`DENIED`；`ownerServer` 取 028 `ownerServerOfTool`
- [x] T010 Skill 视图：`ContextLoader` 抽取逐绑定只读解析（软链 / 真实根 / `SKILL.md`），失败逐条映射固定问题码与文案；目录整体不可读用一条 `name=null`
- [x] T011 MCP 视图：`Profile.mcpServers()` ∪ 声明工具的 `ownerServerOfTool`；优先 `findStatus`，缺失回退 `findDefinition`；`stale` 阈值 5 分钟；无快照 `UNKNOWN`
- [x] T012 安全投影：来源 alias、凭据状态、固定问题码文案；标识经 `SensitiveDataSanitizer` 净化并截断 160

## Phase 3 · web 与装配

- [x] T013 `AgentDiagnosticsApiController`：`GET /api/v1/agents/{name}/diagnostics`，`Cache-Control: no-store`，五字段信封；400/401/403/404/409 映射
- [x] T014 DTO 与字段白名单映射（响应体不出现原始定义 / 快照 / 绝对路径 / 凭据值）
- [x] T015 boot 装配：`ProviderConfiguration` 产出只读 Provider 视图源；`AgentConfiguration` 装配 `AgentDiagnosticsService`

## Phase 4 · 测试

- [x] T016 core `AgentDiagnosticsServiceTest`：两 Agent 对照、PENDING_RELOAD / INVALID、断链、工具三态、MCP 四态与 stale、并发换代 409、只读零副作用
- [x] T017 web `AgentDiagnosticsApiControllerTest`：五字段信封、400/401/403（目标不存在同一文案）/404/409、`no-store`
- [x] T018 boot `AgentDiagnosticsIT`：tc-031-01/02/03/04 对应四条（`reportsRegisteredProfileAndPendingDiskChanges` / `reportsAuthoritativeMcpStatusAndFreshness` / `redactsReportAndLogs` / `readsWithoutModelProbesOrMutations`）

## Phase 5 · 门禁与验收（H5/H6）

- [x] T019 `spotless:apply` + `mvn -B clean verify -Dowasp.skip=true` 全绿
- [x] T020 写 `acceptance-report.md`（TC-031-01~04 追溯、实跑数、H0–H6）
- [x] T021 spec 状态 → Implemented；ROADMAP 勾选第 12 项；AGENTS.md §10 同步
