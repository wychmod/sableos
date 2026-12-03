# Implementation Plan — Agent 上线前试跑

**Feature** `030-agent-preflight-run` · **Date** 2026-12-03 · [功能规格](spec.md)

## Summary

在管理台提供显式试跑入口，以注册生效的 `weather-daily` 作为首个可复验样本。受权维护者提交一条试跑指令后，使用生效 Agent 的配置快照、新建受保护会话、018 运行记录与现有 ReAct/Provider 执行。每次真实读取均经过 021 权限、试跑准入及原有沙箱。通知预览沿用正式渠道的解析语义，真实投递仅允许预配置的隔离测试接收器。被拒、模拟、跳过、实际执行和不确定的测试投递均有据可查。

首版交付已登记配置的试跑。草稿试跑须另做未登记配置解析与审查，TC-030-04 的草稿断言在首版记为条件未触发。试跑详情从 V18 报告与 018、029 的运行审计组装。034 可独立清理登记的临时报告附件。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 语言及框架 | JDK 21、Spring Boot 3.5.16、Maven 多模块，复用 Spring AI 1.1.8 / Spring AI Alibaba 1.1.2.4-security-fix 的 Provider 适配，新增第三方依赖为零 |
| 执行入口 | Spring MVC 管理端、现有 Vue 管理台。运行提交、查询、取消和审计依赖 018，复用现有虚拟线程及上下文传播 |
| 存储 | SQLite 默认档、PostgreSQL 部署档、Spring Data JPA。两档新增 `V18__preflight_runs.sql`，由 018 的 `runs` 驱动运行状态，019 原始审计与 029 Hook 审计继续由各自存储管理 |
| 规模与时限 | 单运行沿用 018 的执行预算，默认及硬上限为 60 秒。取消停止接纳新副作用，等待中的报告可查询。每个运行允许至多一次测试投递尝试 |
| 工程验证 | JUnit 5 / Mockito、MockMvc、隔离 SQLite 与 PostgreSQL 迁移验证、受控模型与两个计数接收器。Spotless、Checkstyle、PMD 6.55.0 / P3C、SpotBugs，CI 独立 Dependency-Check |

## Constitution Check

| 原则 | Phase 0 设计准入 | Phase 1 设计复核 |
| --- | --- | --- |
| I 技术栈 | 沿用单体与 JDK 21 | 复用既有虚拟线程执行、显式快照及装配根，Java 版本维持 21 |
| II 自实现 ReAct | 试跑复用正式循环 | 以运行模式与输入快照隔离，试跑同样由 AgentService/ReActLoop 驱动 |
| III Spring AI 半用 | AI 框架仅适配 Provider | 派发从 ToolExecutor 统一经过运行策略，框架自动执行维持禁用 |
| IV 显式 Provider 映射 | 从生效 Profile 取得 Provider | 使用注册名和实际模型，查不到的配置在执行前报错 |
| V 单工具模块 | 沿用内置、Skill、MCP 入口 | 工具适配留在 tool，Agent 配置解析留在 core |
| VI 落库审计 | 复用 018 关联和物理审计 | V18 保存报告扩展数据，真实、模拟、跳过均按 runId 和调用 ID 写审计 |
| VII Sandbox | 继续采用现有沙箱 | 试跑额外收窄动作，测试 HTTP 目标仍经沙箱校验 |
| VIII 核心范围 | 限于单工作区的 Agent 发布前验证 | 复用已有对象授权、运行与审计契约，报告查询限定试跑对象 |
| IX 可演示验收 | 两个用户故事都有夹具 | [Quickstart](quickstart.md) 覆盖四个验收用例及前序回归，实现后留证 |

## Dependencies and sequencing

1. 必需依赖为 [018](../018-live-run-events/contracts/run-events-and-core.md) 的受保护会话、运行协调器与审计，[021](../021-tool-discovery-concurrency/contracts/tool-authz-and-discovery.md) 的授权与分类，[027](../027-memory-candidates-recall/contracts/memory-candidates-core.md) 的试跑候选排除，[029](../029-runtime-lifecycle-hooks/contracts/hooks-core.md) 的试跑 Hook 策略。
2. 先完成受权创建、配置快照、上游失败与唯一终态，再完成真实读取、隔离通知与报告，最后在管理台接入并跑隔离验收。022 的审批可在正式运行使用，试跑遇到询问或审批时记录跳过，且仅清晰可判定的默认路径继续。
3. 034 生效后，临时附件使用其登记、读取及清理接口。试跑摘要、报告基线、运行关联与审计由 V18、V8、V17 各自保留。
4. V18 须先于或随 032 的 V19 同批发布。此顺序约束数据库迁移，032 的模型恢复可以独立开发及验收。

## Project Structure

```text
specs/030-agent-preflight-run/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── contracts/
│   ├── preflight-core.md
│   └── preflight-api.md
└── quickstart.md
```

| 模块及现有路径 | 实施落点 |
| --- | --- |
| `sableos-core/src/main/java/com/sableos/core/agent/AgentService.java`、`context/ContextLoader.java`、`prompt/PromptBuilder.java`、`tool/ToolExecutor.java`（同一 Java 包根） | 复用 Agent 执行及上下文解析，新增 `core/preflight/` 的策略、服务和存储契约，使用 018 的 `core/run/` |
| `sableos-tool/src/main/java/com/sableos/tool/builtin/NotifyTools.java`、`HttpTools.java` | 复用渠道解析、Http GET 和沙箱，试跑策略接入受控测试投递 |
| `sableos-memory/src/main/java/com/sableos/memory/MemoryServiceImpl.java` | 核对显式长期记忆工具及 027 自动候选写入均受试跑约束 |
| `sableos-storage/src/main/java/com/sableos/storage/` | `preflight/` 下实现 `JpaPreflightStore`、实体和查询，`src/main/resources/db/migration/{sqlite,postgresql}/` 加 V18 |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java`、`sableos-boot/src/main/java/com/sableos/boot/react/ReactConfiguration.java` | 沿用应用装配，以既有配置注入运行协调器、报告存储、通知与沙箱 |
| `sableos-web/src/main/java/com/sableos/web/api/`、`sableos-web/src/main/frontend/src/pages/AgentsPage.vue` | 新增 `PreflightController` 和试跑 DTO，管理台接入显式发起、报告及取消 |
| `sableos-core/src/test/java/com/sableos/core/preflight/`、`sableos-web/src/test/java/com/sableos/web/api/`、`sableos-boot/src/test/java/com/sableos/boot/` | 策略、控制器权限和双接收器 E2E，计划测试名见 Quickstart |

## Design Artifacts

- [Phase 0 决策](research.md)
- [Phase 1 数据模型](data-model.md)
- [Core 契约](contracts/preflight-core.md)
- [Web 与运维配置契约](contracts/preflight-api.md)
- [验收指南](quickstart.md)

## Complexity Tracking

设计复核无宪章例外。进入 checklist 前按仓库流程审阅本计划及相邻契约。
