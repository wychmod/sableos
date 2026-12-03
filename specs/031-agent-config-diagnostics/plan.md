# 实施计划 — Agent 配置和依赖诊断

**Feature**：`031-agent-config-diagnostics` | **日期**：2026-12-03 | **规格**：[spec.md](spec.md)

**输入**：[技术方案 §8.2–8.3](../../docs/TechnicalSolution.md)、[宪章](../../.specify/memory/constitution.md)及 018、020、021、028 的契约。

## Summary

从管理台 Agent 详情进入独立的诊断视图，并提供 `GET /api/v1/agents/{name}/diagnostics`。由服务端校验管理员对目标 Agent 的权限，按请求从运行时 Profile、实际 Provider 映射、工具授权和 MCP 状态聚合报告，并检查该 Agent 的磁盘定义及 Skill 绑定来源。页面与终端调用共享同一个安全响应。现有 `status` 仍走轻量工作区检查。

首版面向已登记 Agent。配置对照范围是磁盘定义能否派生为当前 Profile，另外显示按运行规则即时读取的正文及 Skill 的来源和可用性。可选功能的交付条件见 [research.md](research.md#d-05-默认诊断与可选能力)。

## Technical Context

| 维度 | 设计基线 |
| --- | --- |
| Language/Version | JDK 21，遵守父 POM 的 PMD 6.55.0 与 P3C 2.1.1。 |
| Primary Dependencies | Spring Boot 3.5.16、Spring MVC、现有 Vue 3 / TypeScript 管理台。复用已锁定的 Spring AI 1.1.8、Spring AI Alibaba 1.1.2.4-security-fix 和 028 MCP SDK 1.1.4 的运行时输出。 |
| Storage | 复用进程内注册表与工作区文件。031 不引入 Flyway 迁移，已有 SQLite 和 PostgreSQL 持久化及审计契约照常运行。 |
| Testing | JUnit 5 单测、MockMvc 端点测试、隔离工作区和受控依赖的 Boot 集成验收。详见 [quickstart.md](quickstart.md)。 |
| Target Platform | 既有单进程 fat JAR 与内置管理台，验证 Linux CI 与 Windows 本地软链接语义。 |
| Project Type | Maven 多模块的只读管理端点与内置页面。 |
| Performance Goals | 单次查询只读一个 Agent 定义及该 Agent 的显式绑定，只投影与其有关的已声明工具及 MCP 服务。远端请求、模型调用和 MCP 重连均为零。 |
| Constraints | 请求授权先于目标查找。时间以服务端 UTC 为准。读取期间 Profile 登记变更最多重读一次，持续变化返回 `409`。 |
| Scale/Scope | 日报维护者可以定位生效配置、未生效的 Profile 变更、绑定错误，以及关联 MCP 服务的最近状态。观察时间描述本次查询，依赖状态附各自观测时间。 |

## Constitution Check

| 原则 | Phase 0 前 | Phase 1 复核依据 |
| --- | --- | --- |
| I · JDK 21 / Boot 3.x | 通过 | 复用现有 Maven 模块与单体装配，查询在既有 Web 请求线程执行。 |
| II · 自实现 ReAct | 通过 | 诊断只消费运行时配置快照，与 Agent 执行入口独立。 |
| III · Spring AI 使用边界 | 通过 | 读取已构造的 Provider 映射元数据，模型与工具调用数均为零。 |
| IV · 显式 Provider 映射 | 通过 | 从装配给实际 Provider 服务的同一映射取登记状态，模型能力沿用 020。 |
| V · Tool 模块与 Agent 归属 | 通过 | 工具与 MCP 实现留在原模块，绑定路径规则仍由 `ContextLoader` 管理。 |
| VI · 审计落库 | 通过 | 诊断没有模型或工具执行。正常请求审计写入流程继续由原入口承担。 |
| VII · 沙箱契约 | 通过 | Agent 定义与 Skill 读取沿用受控目录检查，报告仅包含逻辑来源。 |
| VIII · 核心范围 | 通过 | 复用 018 已验证主体和 Agent 授权，交付单 Agent 配置报告。 |
| IX · 可演示故事 | 通过 | [quickstart.md](quickstart.md) 覆盖两套配置、失联、越权及无副作用的四个验收用例。 |

## Project Structure

### 设计产物

```text
specs/031-agent-config-diagnostics/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── contracts/
│   ├── diagnostics-core.md
│   └── diagnostics-rest.md
└── quickstart.md
```

### 实施落点

| 模块 | 路径与职责 |
| --- | --- |
| core | `sableos-core/src/main/java/com/sableos/core/diagnostics/AgentDiagnosticsService.java` 及同包报告值对象。复用 `profile/ProfileRegistry.java`、`agent/AgentDefinitionFile.java`、`agent/AgentLoader.java`、`agent/AgentStore.java`，在 `context/ContextLoader.java` 共用绑定验证。018 的 `security/AccessAuthorizer.java` 提供对象级管理判定。 |
| provider | `sableos-provider/src/main/java/com/sableos/provider/ProviderChatModelFactory.java` 输出的显式映射与 `ProvidersProperties.java` 提供净化的 Provider 元数据，能力取 020 的 `ModelCapabilityRegistry`。 |
| tool | `sableos-tool/src/main/java/com/sableos/tool/mcp/McpClientService.java` 提供 028 `McpServerRegistry`，`sableos-tool/src/main/java/com/sableos/tool/ToolRegistry.java` 与 021 授权服务提供工具可用性。 |
| boot | 在 `sableos-boot/src/main/java/com/sableos/boot/provider/ProviderConfiguration.java` 从同一显式映射装配只读 Provider 视图，`sableos-boot/src/main/java/com/sableos/boot/agent/AgentConfiguration.java` 装配诊断服务。 |
| web | 新增 `sableos-web/src/main/java/com/sableos/web/api/AgentDiagnosticsApiController.java`。管理台使用 `sableos-web/src/main/frontend/src/pages/AgentDiagnosticsPage.vue`、`pages/AgentDetailPage.vue`、`router/index.ts`、`api/endpoints.ts`、`types/api.ts` 和既有国际化。在 `components/AdminLayout.vue` 控制诊断路由的系统探测触发。 |
| tests | 新建 `sableos-core/src/test/java/com/sableos/core/diagnostics/AgentDiagnosticsServiceTest.java`、`sableos-web/src/test/java/com/sableos/web/api/AgentDiagnosticsApiControllerTest.java`、`sableos-boot/src/test/java/com/sableos/boot/AgentDiagnosticsIT.java`。复用提供方健康探测、MCP、Profile、ContextLoader 与管理端点既有测试。 |

## Phase 0 · Research

[research.md](research.md) 记录 Profile 与实时文件的区分、028 状态来源和时效、授权范围与可选能力。031 依赖 018 对象授权、020 能力注册表、021 有效工具计算和 028 只读 MCP 快照。实施顺序及条件适用项在后续任务与验收报告中沿用本计划。

## Phase 1 · Design

1. [data-model.md](data-model.md) 定义报告、依赖状态与观察时间。
2. [diagnostics-core.md](contracts/diagnostics-core.md) 定义读取边界、跨模块接口与脱敏。
3. [diagnostics-rest.md](contracts/diagnostics-rest.md) 定义 REST、管理台和终端访问。
4. [quickstart.md](quickstart.md) 对照各 TC 留出可复跑的验证入口。

## Complexity Tracking

宪章 I–IX 均通过设计检查。实施后按 H0–H6 记录实跑和 CI 结果，设计阶段完成后进入人工评审。
