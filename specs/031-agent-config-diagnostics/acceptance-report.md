# 验收报告 — Agent 配置和依赖诊断（031）

**Feature**: `031-agent-config-diagnostics` · **Flyway**: 无新增迁移 · **验收日期**: 2026-12-06

**提交**: 见本 PR（分支 `031-agent-config-diagnostics`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `com.sableos.core.diagnostics`：`AgentDiagnosticsService`、`ProviderDiagnosticsSource` / `ProviderMetadata`、`AgentDiagnosticsReport` 与 `ProfileView` / `ProviderView` / `ToolView` / `SkillView` / `McpView`、五个状态枚举、`DiagnosticsSnapshotConflictException`；`AccessAuthorizer.requireAgentAdmin`；`ContextLoader.inspectSkillBindings` 与运行提示词共用的逐绑定解析 |
| boot | `ProviderConfiguration` 从同一 `ProvidersProperties` 显式清单装配只读 `ProviderDiagnosticsSource`；`AgentConfiguration` 装配诊断服务；`ProvidersDiagnosticsSource` 只投影类型、登记与凭据配置态 |
| web | `AgentDiagnosticsApiController`（`GET /api/v1/agents/{name}/diagnostics`）、`NoStoreCacheInterceptor`、`GlobalExceptionHandler` 新增 409 映射 |
| 管理台 | `AgentDiagnosticsPage.vue`、路由 `/agents/:name/diagnostics`、`getAgentDiagnostics` API、诊断类型定义；Agent 详情页入口；诊断路由挂载/刷新跳过 `/info` 主动探测 |
| 测试 | core `AgentDiagnosticsServiceTest`（7）、web `AgentDiagnosticsApiControllerTest`（7）、boot `AgentDiagnosticsIT`（4） |

未新增 Maven 模块、第三方依赖、表、列或索引。

## 2. 自动化验收用例（TC-031-01 ~ 04）

| 用例 | 覆盖测试类 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| TC-031-01 对照两个 Agent 的生效版本 | `AgentDiagnosticsServiceTest`、`AgentDiagnosticsIT.reportsRegisteredProfileAndPendingDiskChanges` | A / B 各自显示已登记模型、工具、Skill 与 `observedAt`；A 的断链为 `MISSING/BROKEN_LINK` 且同目录有效绑定仍 `EFFECTIVE`；磁盘改为可解析新模型后为 `PENDING_RELOAD` 且仍用登记对象；改为不可解析后为 `INVALID`；登记刷新后回到 `MATCHES_REGISTERED` | 通过 |
| TC-031-02 服务状态来源和数量 | `AgentDiagnosticsServiceTest`、`AgentDiagnosticsIT.reportsAuthoritativeMcpStatusAndFreshness` | 同一 `McpServerRegistry` 快照给出 `AVAILABLE(2)` / `UNREACHABLE` / `UNCHECKED` / 禁用 `UNCONFIGURED`；缺配置与缺快照分别 `MCP_CONFIG_MISSING` / `MCP_STATUS_UNAVAILABLE`；观测超过 5 分钟 `stale=true`；无关服务不出现；`findStatus` 被读取而变更计数为 0 | 通过 |
| TC-031-03 净化与范围 | `AgentDiagnosticsServiceTest`、`AgentDiagnosticsApiControllerTest`、`AgentDiagnosticsIT.redactsReportAndLogs` | A 管理员 / A 终端 200，B 管理员与隐藏名 403（同一固定文案，且目标不存在时相同），匿名 401；越权在读取来源前结束；假凭据、URL 查询参数、绝对路径与 CR/LF 在响应和日志中出现 0 次；所有结果 `Cache-Control: no-store` | 通过 |
| TC-031-04 只读与可选探测 | `AgentDiagnosticsServiceTest`、`AgentDiagnosticsIT.readsWithoutModelProbesOrMutations`、`AgentDiagnosticsApiControllerTest` | 重复查询模型调用、工具执行、MCP 连接/刷新、审计写入与配置文件均不变；Provider 默认 `UNCHECKED`、MCP 用既有快照；管理台诊断路由只调用诊断 GET 与 `/health`，不进入会主动探测 Provider 的 `/info` | 通过 |

## 3. 门禁与回归（H2 / H4 / H5）

```bash
mvn -B clean verify -Dowasp.skip=true
mvn -B -pl sableos-boot -am -Dtest=AgentDiagnosticsIT -DexcludedGroups= -Dgroups=integration \
  -DfailIfNoTests=false test -Dowasp.skip=true
```

跨功能回归（H2）：`ContextLoaderTest`（运行提示词绑定解析行为不变）、`ToolAuthorizationServiceTest` / `ToolExecutorTest`（工具范围与审计不变）、`McpClientServiceTest` / 028 MCP 管理端点测试（状态来源不变）、`HttpProviderHealthProbeTest`（`/info` 探测语义不变）、`ArchitectureTest`（core 零反向依赖）、`ProfileRegistryRuntimeTest`。

## 4. 全局不变量核对（H4）

| 不变量 | 证据 |
| --- | --- |
| 默认诊断只读 | 查询路径不调用模型、不执行工具、不重连 MCP、不写审计；`AgentDiagnosticsIT` 对比前后计数 |
| 先授权再查找目标 | `inspect` 顺序为认证 → 名称校验 → `requireAgentAdmin` → `ProfileRegistry.get`；403 与目标是否存在无关 |
| 凭据零回显 | Provider 与 MCP 只输出 `CONFIGURED` / `MISSING` / `NOT_REQUIRED` / null；标识经 `SensitiveDataSanitizer` 净化并截断 160 |
| 路径只出逻辑来源 | 报告只出现 `workspace:agents/...` 形态；URL、绝对路径、查询参数整体替换为 `[HIDDEN]` |
| MCP 状态单一权威源 | 只读 `McpServerRegistry.findStatus` / `findDefinition` / `ownerServerOfTool`，未新建状态表或缓存 |
| 磁盘定义边界 | `resolveWithin` + 真实根 + 直接子目录 + 定义文件真实父目录四重校验，拒绝跨 Agent / 逃逸软链 |
| 不新增模块 / 依赖 / 迁移 | 全部落在既有 9 模块；零 Flyway 变更 |
| 前端只读与防串台 | 诊断页只调用诊断 GET；请求序号丢弃迟到响应；401/403 清空旧报告；全量文本插值无 `v-html` |

## 5. 条件项与限制

- **H3 依赖核实**：本规格不直接调用第三方 SDK；复用 020 `ModelCapabilityRegistry`（纯内存）、021 工具授权与 028 MCP 只读快照。零新增第三方依赖。
- **显式健康探测**：按 research D-05 条件未启用；Provider 连通性显示 `UNCHECKED`，MCP 使用既有观测。
- **草稿诊断**：条件未启用；报告只针对已登记 Profile。
- **Provider `INVALID`**：真实装配中显式清单为每个合法 provider 构建实例，该分支主要由 core 单测 stub 覆盖，保留为防御性状态。
- **并发换代**：core 单测与 web mock 覆盖两次换代 409；未在 boot IT 中制造真实 Watcher 竞态。
- **管理台页面**：`npm run build` 通过；页面可见性、越权直达清空旧报告等交互留待部署实例人工复验。

## 6. 构建实跑记录

`mvn -B clean verify -Dowasp.skip=true` 结果：**BUILD SUCCESS**，9 个模块全绿，测试总数 **1281**（core 439 / provider 43 / tool 255 / storage 141 / memory 83 / channel-cli 17 / web 222 / cli 14 / boot 67），SpotBugs / PMD / Checkstyle / Spotless 全部通过。

`AgentDiagnosticsIT` 显式 integration 实跑：**Tests run: 4, Failures: 0, Errors: 0, Skipped: 0**。

管理台：`npm install --no-audit --no-fund` 与 `npm run build`（`vue-tsc --noEmit && vite build`）通过，静态资源已按仓库惯例重新生成。

## 7. 状态

- `spec.md` 状态：Draft → **Implemented**
- `tasks.md`：T001–T021 全部完成
- `ROADMAP-018-034.md`：第 12 项（031）已勾选
- `AGENTS.md` §10：已同步 031 落地索引与硬约定
