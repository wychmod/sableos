# SableOS 阶段一待办与 PRD 核查

> 核查日期为 2026-12-01，源码基准为 `main@bbafc63` 与第 31 节实施工作区。逐份核对 `docs/class/` 根目录的 31 份资料（12 份 PPTX、19 份 Markdown），并以当前源码、Spec-Kit 任务、历史验收记录和本次实测为依据。课件配图属于资料附件。
>
> **2026-12-07 复核**：源码基准 `main@b39e353`（017–034 批次 17/17 已验收，Flyway V8–V20）。本轮逐条回到代码核对勾选状态，把 018–034 已交付的条目改为已勾并注明落点；未完成项保留未勾并写清缺口。复核范围仅限第 3、4、6、7 章的勾选状态与第 1、5 章的结论口径，核查项本身没有增删。

## 1. 当前结论

**第 31 节三个业务 Agent 已实现并实跑。** 发布材料随本提交齐备，课程标签记为 `v0.1.0`，Maven 版本仍是 `0.1.0-SNAPSHOT`。正式渠道连续两个自然日收件，以及另一台干净机器的 30 分钟部署，没有留证。

**截至 2026-12-07 复核**：扩展批次 017–034 已 17/17 完成开发验收（`specs/ROADMAP-018-034.md`），Flyway 迁到 **V20**，全量门禁 **1490 Surefire + 8 Failsafe = 1498 项全绿**。第 6、7 章登记的运行底座、对话页、工具治理、记忆候选、Skill/MCP、Hook、试跑、诊断、恢复、CLI 单次执行与产物清理均已落地。仍未交付的是：**三个运维页**（通知渠道 / 沙箱白名单 / 审计查询）、**审计按会话与 `traceId` 的查询 API**、**管理台会话搜索分页与 Markdown 渲染**、**管理台按 Agent 过滤会话**、**跨业务 Agent 委派的成功路径验收**、Persona 与知识库模块、三个 IM 入站渠道，以及第 3、4 章的留证项。

**2026-12-08 二次复核**：上述缺口已全部收口。审计按会话 / `traceId` 的查询 API、**管理台审计查询页**、通知渠道页、沙箱白名单页、记忆结构化条目（含新增的 `GET /memory/entries`）、会话页 Agent 筛选与游标翻页、**Markdown 渲染**、跨 Agent 委派成功路径用例均已完成；另修掉 023 的并行写入死配置、一个 Windows 路径断言缺陷、favicon 404，并补上 022 的 TC-022-06 重启集成用例。集成后 `mvn -B clean verify` **1476 Surefire + 8 Failsafe** 全绿，`vue-tsc` 零错误，Markdown 解析 29 项 `node:test` 全绿，`static/admin/**` 已重建。**仍缺**：Persona 与知识库模块、三个 IM 入站渠道、第 3、4 章的留证项（正式渠道收件、干净机器部署、真实 Mem0 联通）。

| 核查项 | 已完成或已验证 | 仍待完成或留证 |
| --- | --- | --- |
| 运行时与管理面 | Provider、ReAct、会话与记忆、Tool 与 MCP（stdio + Streamable HTTP）、应用层白名单、定时任务、出站 Webhook、REST、Vue 管理台、动态 Agent 管理，以及 018–034 的运行事件、工具治理、交互审批、委派、文件保护、Hook、试跑、诊断、故障恢复与产物清理已落地。调度页通过浏览器复测 | 正式外部投递与剩余验收见第 3、4 节；运维面三个页面见第 6.4 节 |
| Maven 构建 | `mvn -B clean verify` 通过 **1490 Surefire + 8 Failsafe**，0 失败、0 错误、0 跳过，生成 `sableos-boot-0.1.0-SNAPSHOT.jar` | OWASP 依赖扫描按仓库配置由 CI 独立执行，本次本地构建跳过 |
| 真实模型和运行验收 | 9 项集成测试全部通过。三个 Demo 使用指定模型、真实数据源与本机 Webhook 接收器跑通。并发 200 路全部返回 200，上游故障返回 503，上游超时约 60 秒返回 504 | 见第 3、4 节剩余验收 |
| Spec-Kit 留证 | 33 个 feature 目录，018–034 各带验收报告（022、029、032、033 无 `tasks.md`，以验收报告为准） | 第 31 节正式发布任务待完成；022 三项用例缺独立自动化证据 |
| 首版发布 | 发布材料已写入本提交：许可证、贡献指南、第 32 节、文档口径和官网。可执行文件仍是 `sableos-boot-0.1.0-SNAPSHOT.jar`，课程标签记为 `v0.1.0` | 正式渠道连续两日收件、另一台干净机器的 30 分钟部署没有留证 |

构建配置与公开发布记录见 [根 POM](../../pom.xml)、[CI](../../.github/workflows/ci.yml)、[项目官网](https://wychmod.github.io/sableos/)、[GitHub Tags](https://github.com/wychmod/sableos/tags)、[GitHub Releases](https://github.com/wychmod/sableos/releases)。

```mermaid
flowchart LR
    CLI[CLI]
    WEB[REST 与管理台]
    CRON[定时调度]
    AGENT[Agent 配置与 ReAct 循环]
    MODEL[LLM Provider]
    TOOLS[内置工具与 MCP]
    MEM[会话与长期记忆]
    NOTIFY[Webhook 通知]
    DB[SQLite 审计与执行历史]
    CLI --> AGENT
    WEB --> AGENT
    CRON --> AGENT
    AGENT --> MODEL
    AGENT --> TOOLS
    AGENT --> MEM
    TOOLS --> NOTIFY
    AGENT --> DB
    CRON --> DB
```

## 2. 逐份课件核查

| 课件 | 核查结果 | 已做事项及剩余验收 |
| --- | --- | --- |
| 第 1 节 · 给学员的一封信 | 导学资料已查阅 | 说明训练营定位、学习目标和成果预期，无 SableOS 独立代码任务。 |
| 第 2 节 · 课程架构与学习路径 | 导学资料已查阅 | 定义 11 周学习路径，包含多个独立实战项目。SableOS 仓库可核查其自身交付。 |
| 第 3 节 · AI 编程认知力 | 方法论资料已查阅 | 讲设计、拆解、执行和验证的分工。仓库的规格及测试可作为实践实例。 |
| 第 4 节 · AI 编程工具选型 | 方法论资料已查阅 | 讲工具分层与选型。仓库已落地 Qoder 的 Spec-Kit 集成和多宿主项目指南。 |
| 第 6 节 · SDD、Harness 与 Loop Engine | 方法论已有实践 | 规格、项目宪章及质量门禁可查。课程中的通用 Loop Engineering 概念由方法论课承载。 |
| 第 7 节 · 企业级项目工作流 | 方法论已有实践 | PR 提交链、逐节规格、代码和验收记录可追溯。 |
| 第 8 节 · Agent 架构拆解 | 架构已有实践 | 模型、工具、记忆、循环和执行环境均有实现，分别由第 16–28 节落地。 |
| 第 9 节 · OryxOS 的定位、架构与价值 | 架构资料已查阅 | 课件讲 OryxOS 的架构。SableOS 的单机底座已有对应实现，分布式能力属于路线图。 |
| 第 10 节 · 需求分析与任务拆解 | 工程产物已落地 | 已有需求、技术方案与逐节任务。后续规格以 [需求分析](../DemandAnalysis.md)、[技术方案](../TechnicalSolution.md) 和对应 feature 为据。 |
| 第 12 节 · 开发前工程准备 | 工程产物已落地 | Maven 父 POM、9 个核心模块、分支和 PR、Spec-Kit 工作区与开发节奏均可查。见 [项目指南](../../AGENTS.md)。 |
| 第 13 节 · Spec-Kit 教程 | 流程已采用 | 2026-10-05 已初始化，存在宪章、模板、Qoder 集成和 15 个 feature（含第 31 节）。见 [Spec-Kit 宪章](../../.specify/memory/constitution.md)。 |
| 第 15 节 · 用 init skill 起工程地基 | 已实现，门禁已跑 | JDK 21、9 模块骨架、结构化日志、Actuator/Prometheus、OpenAPI、统一响应、CI 与质量门禁已落地。依赖扫描见独立 CI 作业。见 [初始化技能](../../.qoder/skills/sableos-init/SKILL.md)、[CI](../../.github/workflows/ci.yml)。 |
| 第 16 节 · Provider | 已实现，真模型已通过 | 显式路由、协议适配、禁用框架自动执行工具和模型审计已验证。`ProviderSmokeIT` 使用指定模型跑通。见 [001 验收](../../specs/001-lesson16-provider/acceptance-report.md)。 |
| 第 17 节 · ReAct | 已实现，真模型已通过 | 自实现循环、迭代上限、历史截断、工具结果回填和失败审计已有覆盖。真模型天气任务完成选工具、HTTP 取数、推送与审计。见 [002 验收](../../specs/002-lesson17-react/acceptance-report.md)。 |
| 第 18 节 · CLI | 已实现，真模型已通过 | 轻重命令与 SQLite 会话持久化有测试。可执行 JAR 启动 CLI 后与真模型完成两轮对话，退出并重启后可读会话。多通道接入归扩展阶段。见 [003 验收](../../specs/003-lesson18-cli/acceptance-report.md)。 |
| 第 19 节 · Notify | 已实现，本地 Webhook 实跑通过 | Webhook 适配器、通知工具和运行期渠道注册表已验证。真模型成功向本地接收器投递。正式目标渠道收件见第 3 节。见 [004 验收](../../specs/004-lesson19-notify/acceptance-report.md)。 |
| 第 20 节 · Tool 体系 | 已实现，Skill 和 MCP 真模型实跑通过 | 注册过滤、Java 注解工具、MCP stdio 和失败隔离已有覆盖。科技日报使用绑定的 Skill，GitHub 日报调用真实 stdio MCP 工具。独立 Java 工具接入缺口见第 4 节。见 [005 验收](../../specs/005-lesson20-tool/acceptance-report.md)。 |
| 第 21 节 · Memory 设计评审 | 设计已由第 22 节落地 | 会话、核心与归档记忆设计已有对应实现。内置向量层、自动记忆提炼和知识图谱留在扩展阶段。见 [006 规格](../../specs/006-memory-service-backends/spec.md)。 |
| 第 22 节 · Memory 实现 | 已实现，Markdown 和 SQLite 真模型已通过 | 两个本地后端完成真模型写入。Markdown 偏好用于定时组稿，SQLite 偏好在新会话召回。Mem0 有实现和自动化，外部服务联通是可选验收。见 [006 验收](../../specs/006-memory-service-backends/acceptance-report.md)。 |
| 第 23 节 · Sandbox 设计评审 | 设计已由第 24 节落地 | 文件、命令和 HTTP 三类应用层校验已落地。容器和 microVM 属后续隔离档。见 [007 规格](../../specs/007-lesson24-sandbox/spec.md)。 |
| 第 24 节 · Sandbox 实现 | 已实现，自动化和本地联动已通过 | 三类白名单、工具校验、拒绝审计和白名单 CRUD 有自动化覆盖。三个 Agent 在实际白名单配置下完成取数和本地 Webhook 投递。见 [007 验收](../../specs/007-lesson24-sandbox/acceptance-report.md)、[008 验收](../../specs/008-sandbox-whitelist-admin/acceptance-report.md)。 |
| 第 25 节 · 定时任务模块 | 已实现，真模型按 cron 触发通过 | cron、时区、重叠跳过和失败隔离已有覆盖。三个真模型任务由 cron 到点触发，执行历史、Webhook 收件、模型和工具审计一致。见 [009 验收](../../specs/009-lesson25-scheduler/acceptance-report.md)。 |
| 第 26 节 · Web Service 与管理台 | 已实现，真实 HTTP 和稳定性实测通过 | REST、OpenAPI、管理台及响应信封已有验收，真模型从 HTTP 入口执行任务。使用 Mock Provider 的 200 路本地并发全返回 200，故障上游返回 503，延迟上游约 60 秒返回 504。见 [010 验收](../../specs/010-lesson26-web-service/acceptance-report.md)。 |
| 第 27 节 · 人推主流程 | 已实现，真模型端到端已通过 | CLI、REST、管理台联动、会话与审计已有记录。启用真实模型后 `HumanTriggerFlowIT` 的 6 项全部通过。记忆按 Agent 查询。见 [011 验收](../../specs/011-lesson27-human-trigger-flow/acceptance-report.md)。 |
| 第 28 节 · 定时子系统 | 已实现，真模型及浏览器已通过 | 真模型按 cron 执行并投递，独立进程重启后恢复会话和任务。浏览器验证 `/api/v2/schedules` 列表、停用、启用、立即执行和历史，均返回 200。见 [012 验收](../../specs/012-lesson28-scheduler-subsystem/acceptance-report.md)、[本轮复测](../../specs/016-lesson31-demos/acceptance-report.md)。 |
| 第 29 节 · 插件化 Agent | 已实现，实际工作区已通过 | 在空工作区安装文件式 Agent，确认相对软链绑定 Skill，编辑定义后由文件监听热更新，同一 Agent 随后以新配置定时推送。见 [013 验收](../../specs/013-lesson29-pluggable-agent/acceptance-report.md)。 |
| 第 30 节 · 动态管理 Agent | 已实现，真模型和浏览器已有验收 | 已验证 API 录入、真模型草稿生成、生成预览后另行保存、试聊与归档。通过 API 录入的天气 Agent 使用真模型按 cron 投递。见 [014 验收](../../specs/014-lesson30-dynamic-agent/acceptance-report.md)。 |
| 第 31 节 · 三个业务 Agent 与首版发布 | **三个 Demo 已实现。** `v0.1.0` 按课程口径随本提交发布 | 三个 Agent 均使用指定模型读取实际数据并由 cron 投递到本地接收器。正式连续两日收件和独立机器部署仍未留证。见 [第 31 节验收](../../specs/016-lesson31-demos/acceptance-report.md)。 |
| 第 32 节 · 总结、规划与社区推进 | 收官叙述、许可证和贡献指南已补 | 课件改为三个 Agent。根目录有 `LICENSE` 与 `CONTRIBUTING.md`。正式两日收件仍见第 3 节。 |
| 附录 · Harness 设计 | 已采用，验收报告已归档 | 质量门禁、分节测试和 H0–H6 验收记录可查。既有 feature 的独立报告已补齐，真实模型和本机 Webhook 实跑另见第 31 节。 |
| 附录 · Spec-Kit 执行指导 | 已采用，已完成规格改为 Implemented | 有验收报告的 feature 不再标 Draft。 |

编号 **5、11、14** 在 `docs/class/` 中没有独立源文件。第 32 节提到第 5 节官网，现有 [官网](https://wychmod.github.io/sableos/) 和 [Pages 工作流](../../.github/workflows/pages.yml) 可核实这个交付。第 11、14 节缺原始验收口径，暂无法逐项判断。

## 3. 第 31 节发布待办

三套定义、安装步骤与本地定时对账见 [Demo 快速开始](../../examples/lesson31/README.md) 和 [第 31 节验收](../../specs/016-lesson31-demos/acceptance-report.md)。

> 2026-12-07 复核：两项仍无留证，代码侧无新增交付可替代它们（连续两日真实收件与干净机器部署都只能由发布执行人留证）。

- [ ] **正式时段收件**。确认目标 Webhook 接收地址及企业群格式。连续两个自然日核实 08:00 天气、09:00 科技日报、09:30 GitHub 日报，每次只收到一条并能与审计对上。
- [ ] **干净机器部署**。从另一台干净机器按快速开始做 30 分钟部署验收。打上 `v0.1.0` 不代替这项留证。
- [x] **更新第 32 节收官材料**。课件收官叙述改为三个 Agent。根目录已有 `LICENSE`（Apache-2.0）和 `CONTRIBUTING.md`。

发布判据见 [第 31 节课件](<../class/第31节：天气、科技日报、GitHub 日报 Agent 开发与演示 发布、打包、第一个版本.md>) 和 [第 32 节课件](<../class/第32节：第一阶段总结、后续规划与社区推进.md>)。

## 4. 实跑与验收补档

> 2026-12-07 复核：三项均未完成，缺口与原记录一致，逐项复核结果见下。

- [x] **独立 Java 工具扩展**。课件要求业务 `@Tool` Bean 能被自动发现。当前启动配置显式登记内置工具，自定义工具可用 `ToolRegistry.registerAnnotated` 登记。仍需确认自动发现口径并补一次独立 Java 工具的真模型演示。
  - 复核（2026-12-08）：**已交付**。`ToolBeanScanner`（`sableos-boot/.../tool/`）实现 `SmartInitializingSingleton`，在全部单例就绪后扫描 `sableos.tools.bean-scan.base-packages` 命中的 Bean，经 `ToolRegistry.registerAnnotated` 同一路径登记（含 `@ToolAttributes` 解析），内置工具顺序不变；同名冲突拒绝启动并点名工具名与两个来源。**显式 opt-in**：`enabled` 默认 `false`、`base-packages` 默认空 = 不扫。`ToolBeanScanStartupTest` 在完整容器里证明扫描到的 `demo_lookup` 出现在工具列表且总数 = 内置 26 + 1。
- [ ] **真实 Mem0 联通（可选）**。使用 Mem0 Platform 或自托管服务做一次外部写入和召回。
  - 复核（2026-12-07）：`Mem0MemoryStore` 已实现并有 `ThreeBackendCompatibilityTest` 覆盖，但外部服务联通仍属可选验收，`AGENTS.md` §10 维持同口径。
- [x] **管理台静态资源与构建依赖**。浏览器请求 `/favicon.ico` 返回 404。`npm audit --omit=dev` 为 0，完整审计有 3 个中等级通报，均来自 `vue-tsc` 的开发依赖链。
  - 复核（2026-12-08）：**favicon 已修**——`design/assets/favicon.svg` 复制到 `sableos-web/src/main/frontend/public/favicon.svg`，`index.html` 加 `<link rel="icon" type="image/svg+xml" href="/admin/favicon.svg">`，构建产物已含该文件。`npm audit --omit=dev` 仍为 **0**；完整 `npm audit` 的 **3 个中等级**来自 `vue-tsc → @vue/language-core` 开发依赖链，**有意保留**：`vue-tsc` 是类型检查门禁，升到修复版会引入 breaking change，且不进入运行时产物。
- [x] **清理文档漂移**。README、技术方案、需求分析、`AGENTS.md` 和官网已写成「目标 14 模块、v0.1.0 交付 9 个」。技术方案 §6.2 与 README 按当前 14 个内置工具列出。Markdown 记忆写成 `agents/<name>/MEMORY.md`，无上下文时回退 `memory/<profile>/MEMORY.md`。定时管理仍以 `/api/v2/schedules` 为主路径。`docs/images/` 的 11 张架构图改为已入库。10 份仍标 Draft 的 spec 改为 Implemented。官网不再写「文档先行」。

重点证据见 [第 26 节验收](../../specs/010-lesson26-web-service/acceptance-report.md)、[第 28 节验收](../../specs/012-lesson28-scheduler-subsystem/acceptance-report.md) 和 [Markdown 记忆实现](../../sableos-memory/src/main/java/com/sableos/memory/store/MarkdownMemoryStore.java)。

## 5. 核心阶段之外的待办

| 方向 | 当前边界 | 待办及完成判据 |
| --- | --- | --- |
| Persona 与知识库 | 两个规划模块尚未加入 Maven | 交付 Persona 预设和 CRUD，以及知识库的解析、切分、索引和检索。 |
| 企业 IM 入站 | 已有 CLI，`gateway` 可启动。当前通用 Webhook 提供出站通知 | 补飞书、企微、钉钉入站适配器，验证收消息、路由、回复和重连。按需补专用通知适配器和管理页。 |
| 认证与治理 | 管理面目前依靠外部访问边界。已有 Profile 工具选择和应用层白名单；018 起具备运行级 `security.mode` + Bearer 令牌与 `AccessAuthorizer`，021 起具备执行期授权交集，029 起具备 Hook 收窄 | 补 SSO、RBAC、多租户与 Tool Policy。涉及执行不可信代码时，增加容器或 microVM 隔离。 |
| 审计查询 | 模型和工具调用已落库，支持 traceId 关联；018 起可按 `runId` 读取运行审计，023 起可按工单下钻子运行审计 | 按会话和 `traceId` 的查询 API 与管理台列表、Token 统计见第 6.4 节（已回收，详见对应条目）。 |
| 交互体验 | Web 同步 `POST` 保留原有信封与 60 秒上限；018 起提供 SSE 运行事件、唯一终态与取消，022 起支持提问与审批等待，管理台会话页与 Agent 详情页已消费同一套事件 | 管理台会话列表的分页 / 搜索与 Markdown 渲染见第 6.1、6.3 节（已回收，详见对应条目）。 |
| 主会话派发子会话 | 023 已交付同一 Agent 的只读同步工单、独立子会话 / 子运行、父会话回摘要、子运行审计下钻与 022 交互路由；跨 Agent / 异步 / 并行写入三项门禁默认关闭 | 条件门禁的开启验收、跨业务 Agent 委派见第 6.5 节。 |
| 会话并发与多副本 | 同一会话写入有进程内串行化，SQLite 首次并发建会话和 200 路本地并发已验。调度器、注册表和文件监听基于单实例 | 多副本上线前补跨实例数据库更新保护，验证任务全局只跑一次、会话不丢更新和 Agent 注册可同步。 |
| 依赖升级 | 当前锁定 Spring Boot 3.5.16，Spring Framework 6.2.x 的 6 条 CVSS≥8 CVE 以抑制放行 | 按项目路线单独立项迁移 Boot 4，联动 Spring AI、springdoc 和测试栈，复核依赖覆盖与抑制；抑制移除条件 = 迁移落地。 |

治理与技术债依据见 [技术债清单](../TECH_DEBT.md)、[项目路线图](../../README.md#路线图) 和 [技术方案](../TechnicalSolution.md)。

## 6. 使用面与运维面待办

> 登记于 2026-12-02。管理台（`/admin`）和 REST 已经在，缺的是给人聊天的使用面，以及接口已有、页面或查询还没有的运维项。第 6.5 节是在此之上的派发模型：主会话接人，子会话干活并单独留审计。不另起后端，不另起进程。认证、RBAC、多租户仍归上一节「认证与治理」。定时任务的 cron 定义仍只写在 `AGENT.md`，不列入本清单。

### 6.1 新对话

现状：使用面已能显式新开，规格见 [017](../../specs/017-explicit-new-session/spec.md)。粘性三段标识仍是 `channel:user:profile`，新开的会话在后面再加一段实例。定时任务和管理台固定会话仍各是一条。技术债见 [TD-002](../TECH_DEBT.md)。第 6.5 节的子会话以后复用这次的新开动作。

- [x] **定身份方案并写成 spec。** 粘性默认保留：定时任务（`scheduler`）和管理台固定会话（`admin:console:<name>`）继续一条积上下文。使用面另加实例维度，拼接仍只在 `SessionManager.sessionId` 一处。既有三元组 id 要能继续打开。
- [x] **能显式新开一条。** 同一 channel、user、profile 下可再有一条独立历史；旧的留着可查。归档后可以新开，而不是又回到被归档的那条。
- [x] **列表分得清。** `GET /api/v1/sessions` 与 `sableos session list` 能区分同一 Agent 下的多条。会话变多后补分页和服务端搜索（现在只取最近 100 条），管理台会话页和对话页共用。
  - 复核（2026-12-08）：**管理台已接入**。`SessionsPage.vue` 调 `searchSessions`（`/sessions/search`），提供 Agent 下拉、关键词、状态与游标翻页；无筛选时仍走 `listSessions()` 保持原行为。
  - 复核（2026-12-07）：**API 与 CLI 已交付，管理台未接。** `GET /api/v1/sessions/search` 支持 `keyword` / `agent` / `status` / `activeAfter` / `activeBefore` / `cursor` / `limit`（`SessionApiController:194`）；`sableos session list` 支持 `--agent` / `--status` / `--keyword` / `--since` / `--until` / `--limit` / `--cursor`（`SessionListCommand`），026 验收覆盖。`SessionsPage.vue:145` 仍只调无参 `listSessions()`，管理台没有搜索与翻页入口——剩余缺口仅此一处。
- [x] **CLI 能新开一轮。** `sableos chat --new` 新开一条，`--session <id>` 继续指定的一条。活动的粘性会话在不带这两个参数时仍被接着用。
- [x] **改测试口径。** `SessionManagerTest` 里「同一三元组永远同一条」改成「默认粘性，显式新开才是另一条」。有迁移或兼容测试证明旧 id 仍能读。

### 6.2 流式

现状（2026-12-03 口径，仅作历史快照）：发消息是同步 `POST`，前端干等到整段回复（最长约 60 秒）。需求文档把流式放在扩展阶段，第 32 节的触发信号是「交互体验成为瓶颈」。没有 SSE / WebSocket。

> 2026-12-07 复核：三条均已由 **018（V8）** 交付，验收见 [018 验收报告](../../specs/018-live-run-events/acceptance-report.md)。

- [x] **发消息增加 SSE。** 同步 `POST .../messages` 继续用现有响应契约。运行时提供统一事件，至少包含文本增量、工具开始、工具结果、完成与失败。事件用 `runId`、`sessionId`、`traceId` 和事件序号关联，可与原有模型及工具审计对账。
  - 落点（2026-12-07）：`RunEvent` / `RunEventType` / `RunEventBus` / `RunEventSink` 提供统一事件；`GET /api/v1/runs/{runId}/events` 走 SSE，`POST .../runs/stream` 为发起入口；事件按 `runId` / `sessionId` / `traceId` / 单调序号关联，`llm_calls` 与 `tool_invocations` 按 `runId` 对账；同步 `POST .../messages` 契约未变。
- [x] **失败、超时和取消有明确终态。** 每次运行只记录一个终态。定义 SSE 断开和主动取消各自的行为，验证模型读取、工具和会话写入如何收尾。同步调用继续沿用 60 秒上限和 504 语义。
  - 落点（2026-12-07）：`RunStore` 单终态条件 CAS（仅 `ACCEPTED`/`RUNNING`/`WAITING_INPUT` 可写终态）；`RunCoordinator` 唯一 `RUN_TERMINAL`；断线只摘订阅不取消运行，取消走 `POST /api/v1/runs/{runId}/cancel`；截止时间在 `accept` 固定。
- [x] **页面边生成边显示。** 管理台会话页和第 6.3 节的对话页消费同一套事件。有脚本消费需求时，CLI 可直接把该事件序列输出为 JSON Lines。
  - 落点（2026-12-07）：管理台 `SessionsPage.vue` / `AgentDetailPage.vue` 经 `streamSessionRun` / `streamAgentSessionRun` 消费 SSE，`RunProgressPanel` 实时渲染；CLI 侧由 **026** 的 `RunEventRenderer` 渲染进度，**033** 的 `sableos run --output jsonl` 输出 JSON Lines（`SingleRunOutputWriter`）。
- [x] **让 CLI 和 Web 的进度提示对应实际运行阶段。** 请求模型后、收到首段文本前，显示「正在请求模型」。收到 `TOOL_STARTED` 时显示「正在处理工具请求」，按后续事件区分等待审批、实际执行和被拒绝。 [工具事件入口](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutor.java#L337) · [管理台进度面板](../../sableos-web/src/main/frontend/src/components/RunProgressPanel.vue#L82) · [课件参考](https://aicodex.cc/student/lesson/e92639b6-0b57-4cee-a03f-4d4dbe9e234a)
  - 验收用延迟首段输出的模型和需要审批的工具，核对 CLI 与 Web 在等待、批准后执行及拒绝时的提示，并与运行审计核对工具是否实际执行。
  - **落点（2026-12-11）**：[041](../../specs/041-run-progress-stages/spec.md)。新增非终态 `RunEventType.MODEL_REQUESTED`（负载只有 `turn`），由 `ReActLoop` 在 `buildWithBudget` 之后、真正发起模型调用之前发布——上下文超预算（零调用）时零发布；032 恢复路径经 `executeModelStep` 五参重载在**每次物理尝试**前各发一次。`RunEventRenderer` 仅 DETAIL 视图渲染「正在请求模型 / 正在处理工具请求 / 等待审批 / 已批准执行 / 已拒绝」，Web 由 `RunProgressPanel` 同口径展示。新增 `ReActLoopModelRequestedTest` 6 条 + 恢复路径 2 条 + CLI 渲染 6 条。
- [x] **运行结束后将 Web 流式回答交给会话历史展示。** 确认本次运行的最终回答已载入历史后，再收起运行面板中相同的正文，保留工具进度和完成统计。 [会话历史刷新](../../sableos-web/src/main/frontend/src/pages/SessionsPage.vue#L454) · [课件参考](https://aicodex.cc/student/lesson/6ac2cd25-2fb1-4834-b5b0-3eaa4476e7fa)
  - 验收正常完成、历史刷新失败和中途出错三种场景。成功载入历史后正文只显示一次。历史刷新失败或输出中断时，保留已收到的文本，并沿用对应的错误或「输出未完成」提示。
  - **落点（2026-12-11）**：[041](../../specs/041-run-progress-stages/spec.md)。`SessionsPage` 与 `AgentDetailPage` 在刷新**成功且历史中存在正文等价助手消息**（`role=ASSISTANT` 且 `content.trim()` 与 `liveText.trim()` 相等）后才收起 `liveText`——只判刷新返回成功不够，回答可能尚未落库。`liveTools` 与五项完成统计保留到下一次发送。三种分支的验收矩阵见 041 验收报告 §3.3（前端无单测框架，以 `vue-tsc` + 矩阵核对）。
- [x] **在 CLI 详细视图和 Web 进度面板标记工具结果预览已截断。** 使用 `TOOL_FINISHED` 的 `truncated` 字段，只在后端摘要被截断时显示「预览已截断」。 [工具事件字段](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutor.java#L969) · [课件参考](https://aicodex.cc/student/lesson/6ac2cd25-2fb1-4834-b5b0-3eaa4476e7fa)
  - 验收短结果和超过摘要上限的长结果。核对两个界面的截断标记一致，工具成功或失败仍按 `success` 字段展示。
  - **落点（2026-12-11）**：[041](../../specs/041-run-progress-stages/spec.md)。CLI 在 DETAIL 的摘要后追加「（预览已截断）」，Web 在工具条目里作为独立标签；只在 `truncated=true` 时出现，短结果零标记。`success` 仍是独立字段，截断不改变成败展示。

### 6.3 对话页

现状（2026-12-03 口径，仅作历史快照）：`/admin` 的「会话」页和 Agent 详情里的固定会话能发消息，形态是运维表单：先选 profile 或贴会话 ID，回复是纯文本加 `role`。`ask_user` 在 `serve` / `gateway` 上是 `UnsupportedUserInteraction`，会直接失败，避免堵在 `System.in`。

> 2026-12-08 复核：本节全部条目已交付——对话路由、网页版 `ask_user`、工具审批、等待执行边界、失败约定由 018 / 022 / 026 交付；**Markdown 渲染**已补（零依赖 token 解析器，无 `v-html`）。

- [x] **在现有管理台加对话路由。** 选 Agent、看这个 Agent 下的会话、新开一轮、接着某一条聊。构建仍进 `sableos-web` 的 `static/admin/`，由 `sableos serve` 托管。
  - 落点（2026-12-07）：`router/index.ts` 的 `/sessions` 与 `/agents/:name`（会话页签）；会话页可加载 Agent 列表（`useProfiles`）、按 `?id=` 打开指定会话、`createSessionAndOpen` 新开一条；Agent 详情页经 `getAgentSession` 进入该 Agent 的固定会话。留 `static/admin/**` 入库产物的构建方式未变。
  - 残留边界：**「看这个 Agent 下的会话」尚不能按 Agent 过滤**——`SessionsPage` 的「最近会话」列表不带 `profile` 筛选（API 的 `agent` 参数已就绪，见 6.1）。
- [x] **Markdown 渲染。** 用户消息和助手回复按 Markdown 显示，代码块和链接可用。
  - 复核（2026-12-08）：**已交付。** 自实现零依赖解析器 `src/utils/markdown.ts`（token 模型，**不用 `v-html`**，模板以 `v-for` + `v-if` 逐项渲染），支持标题 / 列表 / 粗体 / 行内代码 / 围栏代码 / 链接 / 表格；链接只放行 `http:` / `https:` / `mailto:` 与相对地址，`javascript:` / `data:` / `vbscript:` 降级为纯文本；外链补 `rel="noopener noreferrer"`。用户消息仍按纯文本显示（有意为之）。流式半围栏线性降级为文本。29 项 `node:test` 全绿（含 50k 字符性能与未闭合标记不回溯）。
- [x] **工具步骤展开。** 展示工具名、参数摘要、成功或失败、结果。不要只留一条 role 文本。
  - 落点（2026-12-07）：实时阶段由 `RunProgressPanel` 展示工具名、`argumentPreview`（`ToolExecutor:930`）、执行状态与耗时（`SessionsPage.vue:327-348`）；历史回看由 `MessageView` 的 `TOOL` 角色渲染工具名、成功 / 失败与完整输出（`SessionsPage.vue:850-859`）。`MessageView` 有意不输出模型原始调用参数，参数摘要只在实时事件里出现。
- [x] **网页版 `ask_user`。** 模型反问时，问题出现在对话页，用户回答后回到同一次运行。等待请求按运行与会话定位，涵盖超时、重复提交和取消。无人值守的定时任务和 webhook 仍保持「不支持、立刻失败」。
  - 落点（2026-12-07）：**022（V11）**。`GET /api/v1/sessions/{id}/waiting` 定位等待请求，`POST /api/v1/interactions/{requestId}/respond` 答复；`InteractionDrawer.vue` 与 `useRunInteractions` 负责呈现与提交；重复决策幂等、超时 `EXPIRED`、取消 `CANCELLED`；`ToolExecutor` 在 `cli_run` 或 `unattended=true` 时快速失败、零等待行（033 复用该路径）。
- [x] **计划和工具审批。** 在网页版 `ask_user` 的等待机制上增加审批类型。审批记录绑定本次运行、请求和具体动作，展示计划或待执行工具及参数摘要。批准后重新校验工具权限与白名单，拒绝、过期或取消时结束该请求。已认证的审批人身份和权限复用第 5 节的治理能力，执行时限与等待时限在专项规格中明确。
  - 落点（2026-12-07）：`InteractionType.APPROVAL` + `ExecutionPhase` 状态机；审批记录绑定 `runId` / `requestId` / `toolName` / `logicalTarget` / `resolvedTarget` / `targetVersion` / `paramsHash` / `paramsSummary`；`ToolExecutor#executeApproved` 按 PRE_TOOL（装了 Hook 时）→ 取消 → 授权 → 目标版本 / 参数 → 沙箱 → `DISPATCHING` 顺序复检；审批人按 `InteractionPolicy.approverRoles()` 判定。
  - 复核（2026-12-08）：**TC-022-02 / 03 的自动化留证已补齐**（[040](../../specs/040-approval-recheck-evidence/spec.md)）。`ToolExecutorApprovalTest` 2 → 15 条：TC-022-02 断言挂起时 `ResolvedTarget` 五字段逐项相等、载荷往返等价；TC-022-03 覆盖授权撤销（`AUTHORIZATION_REVOKED`）、漂移三态与漂移重审（`TARGET_DRIFT`）、沙箱拒绝（`SANDBOX_DENIED`）、`[DENIED:CANCELLED]` / `[DENIED:TIMED_OUT]` 前缀，每条都断言 `tool.execute()` 零调用、至少一条失败审计、零派发。零生产代码改动，随默认构建执行（未打 integration tag）。
  - **取消留痕缺口（2026-12-08 发现，2026-12-10 已修）**：原三处缺陷——① `executeApproved` 的取消检查抛在 `closeInteraction` / `auditedFailure` 之前（无失败审计、交互行停在 `PRE_EXEC`）；② `onRunCancelled` 只查 `PENDING`，已批准未执行的关不掉；③ 无 `APPROVED + PRE_EXEC` 的对账方，被取消或崩溃后留下永久悬空行。现均已修复：取消分支改为先收口交互行并落审计、再抛运行信号；`onRunCancelled` 追加扫 `findApprovedPreExecByRunId`；`reconcileOnStartup` 新增 `reconcileExpiredApprovedPreExec`（只收口**已过期**的，未过期不碰）。用例见 `ToolExecutorApprovalTest` 的两条取消断言与 `DispatchingReconciliationTest` 新增的 3 条。详见 `AGENTS.md` §10-A。
  - [x] 补齐 TC-022-03 的目标变化自动化用例。发起文件编辑审批，等待期间由另一操作修改目标文件，再批准原请求。断言原请求记录 `TARGET_DRIFT` 且工具 `execute()` 未被调用。按策略分别核对返回拒绝和发起新审批，并确认磁盘保留等待期间的修改。 [022 验收报告](../../specs/022-web-interaction-approval/acceptance-report.md#L62)
    - **落点（2026-12-11）**：[042](../../specs/042-approval-evidence-and-diff-preview/spec.md)。`sableos-tool` 新增 `FileApprovalTargetDriftTest`（3 条）：真实 `@TempDir` 文件 + 生产 `FileTargetVersionResolver` + 真实 `ToolExecutor`，覆盖同长度改写、不同长度改写与 `repromptOnTargetDrift=true` 重审。三者均断言交互行收 `PRE_EXEC` + `NONE` + `TARGET_DRIFT`、`execute()` 零调用、`casMarkDispatching` 零次、至少一条失败审计、磁盘保留外部修改；重审分支断言新 `ResolvedTarget` 的写前哈希等于漂移后磁盘内容、新预览指纹等于新绑定串。**放置差异**：任务书写 `sableos-core`，但真实解析器在 `sableos-tool` 且 `ArchitectureTest` 禁止 core 依赖 tool，故落在 tool 侧（已写入验收报告）。
  - [x] 验证审批清单的配置覆盖。在隔离的 Web 交互测试环境，将 `sableos.interaction.approval-required-tools` 仅配置为 `edit_file`。在两个工具均获授权且目标合法的前提下，核对 `edit_file` 进入审批等待，`write_file` 创建新文件时无需审批，确认该配置决定完整的生效清单。 [审批策略装配](../../sableos-boot/src/main/java/com/sableos/boot/interaction/InteractionConfiguration.java#L49)
    - **落点（2026-12-11）**：[042](../../specs/042-approval-evidence-and-diff-preview/spec.md)。`InteractionProperties` 新增 `toPolicy()`，`InteractionConfiguration` 的 `@Bean` 改为调它（行为不变）。`ApprovalRequiredToolsBindingTest` 4 条：`ApplicationContextRunner` 绑定 `approval-required-tools=edit_file` 后清单**恰为** `{edit_file}`（默认 7 项一个不剩）、空清单即零审批、未配置保持默认 7 项，以及用派生策略驱动真实 `ToolExecutor` 证明 `edit_file` 挂起且零执行、`write_file` 直接执行一次。
  - [x] 在 Web 文件审批抽屉中展示限长、脱敏的 diff 预览。复用 025 的文件差异计算，将预览关联到当前 `requestId` 和 diff 指纹。验收时核对批准前能看到预期增删行，截断有明确提示，敏感值已隐藏。等待期间若目标发生变化，重新审批时同步刷新预览。 [025 审批绑定验收](../../specs/025-safe-file-changes/acceptance-report.md#L112) · [课程参考](https://aicodex.cc/student/lesson/e97009f9-b4e5-470a-a24e-d60f467a4a86)
    - **落点（2026-12-11）**：[042](../../specs/042-approval-evidence-and-diff-preview/spec.md)。新增 `ApprovalPreview` / `ApprovalResolution`，`create(...)` 先 `UnifiedDiffGenerator.render` → `SensitiveDataSanitizer` → `truncatePreview`；**指纹按原始 diff 计算**（与脱敏解耦），且等于 025 审批绑定串里的 `#diffSha256`。预览随 `RUN_WAITING` 与 `RunInteractionView` 下发，经 `run_interactions.prompt_payload_json` 承载，**零新增迁移**。`InteractionDrawer.vue` 以等宽 `<pre>` 逐行渲染 `+`/`-`（**无 `v-html`**），截断显示「预览已截断」、脱敏显示「敏感值已隐藏」。后端 5 条单测；等待期漂移重审时预览随新 `requestId` 刷新。
- [x] **等待与继续的执行边界。** 当前同步调用最长 60 秒，`AgentService` 在整轮持有会话锁。交互运行需要可恢复的等待状态，避免等待人类时占住同步请求或会话锁。继续时校验仍是同一待处理请求，并延续同一会话的写入串行化。验证超时、归档或重复答复时的处理。
  - 落点（2026-12-07）：`RunCoordinator.markWaiting` 把运行切 `WAITING_INPUT` 并暂停活动预算，工作线程立即退出、**释放会话锁**；恢复时按剩余活动预算刷新本段截止；等待中会话拒绝新运行（409）；`SuspendedRunState` 持久化挂起快照供重启恢复（重启对账的自动化留证仍见上一条）。
- [x] **沿用现有失败约定。** 空态、发送中、超长输入（32768 字符）、错误文案与 `traceId` 诊断，和现在的会话页一致。
  - 落点（2026-12-07）：`ApiConstraints.MAX_MESSAGE_CHARS = 32 * 1024` 与前端 `MAX_MESSAGE_CHARS = 32_768` 同口径（`SessionsPage.vue:34` / `AgentDetailPage.vue:44`），超限在提交前拦下并显示计数；空态、发送中态与 `ErrorState` 未变；各错误条均带 `traceId` 与「诊断」入口。

对话页可直接复用第 6.1 节已交付的显式新建和指定会话能力。列表分页、服务端搜索、流式展示与交互等待由对应待办补齐。

### 6.4 运维面配齐

接口或落库已经有、管理台还不能管的项。

> 2026-12-07 复核：四项**均未完成**——后端接口在，管理台页面或查询接口缺。`router/index.ts` 至今只有 8 条路由（总览 / 会话 / Agents / 定时任务 / Agent 诊断 / Agent 详情 / 工具 / 记忆），前端对 `notify-channels`、`sandbox/whitelist`、`audit` 零引用。

- [x] **通知渠道页。** 对接已有的 `GET/POST /api/v1/notify-channels` 与 `PUT/DELETE /api/v1/notify-channels/{name}`。核心阶段类型仍是 webhook，域名仍走 `http.allowed_domains`。企业微信 / 飞书 / 钉钉专用适配器仍归上一节「企业 IM 入站」，不塞进这一页。
  - 复核（2026-12-08）：**已交付**。`NotifyChannelsPage.vue` 对接四个端点（列表 / 新建 / 更新 / 删除），重名 409、不存在 404 均带 `traceId` 与诊断入口；路由 `/notify-channels`，侧栏已加「通知渠道」。运行时实测列表端点返回 200。
- [x] **沙箱白名单页。** 对接已有的 `/api/v1/sandbox/whitelist` 列表、查看、新增、修改、删除。文件、命令、HTTP 三类都要能管，拒绝原因在页面上看得见。
  - 复核（2026-12-08）：**已交付**。`SandboxWhitelistPage.vue` 支持三类筛选与完整 CRUD，400 拒绝原因直接展示，`sableos.sandbox.admin.enabled=false` 时提示 404；路由 `/sandbox-whitelist`。
- [x] **审计查询。** `llm_calls` 与 `tool_invocations` 已写入。补按会话和 `traceId` 查询的 API，以及管理台列表。带 Token 统计。第 6.5 节落地后，要能从父会话翻到子会话的账。没有查询接口之前不做只有空壳的看板。
  - 复核（2026-12-08）：**已交付（API + 页面）。** 新增 `GET /api/v1/sessions/{sessionId}/audit` 与 `GET /api/v1/audit/traces/{traceId}`（`AuditQueryApiController`）：双列表独立 `id DESC` 游标、SQL 侧分页、三态用量汇总（`null` / `0` / 正数严格区分，缓存字段不参与求和）、复用 018 `AccessAuthorizer`。运行时实测：同一会话返回 2 条模型审计 + 1 条工具审计、`totalTokens=4`、`llmLimit=1` 时分页 `nextCursor` 正确。管理台 `AuditPage.vue`（路由 `/audit`）提供按会话 / 按 `traceId` 双模式、两张表各自独立的上一页 / 下一页、三态用量卡片（`null` 显示「不可用」且缓存字段注明「已含在输入 Token 内，不重复计入」）与 401/403/404/400 可读失败态。
  - [x] 在工具审计入库前最小化参数。按工具字段保留对账所需的目标路径、参数指纹和操作摘要，隐藏文件正文、替换文本及凭据。用假 token 验证审批摘要、数据库审计记录和查询响应，确认三处都隐藏凭据原值，并保留足以关联运行和工具调用的信息。 [现有审计落库](../../sableos-storage/src/main/java/com/sableos/storage/JpaToolInvocationAuditor.java#L110)
    - **落点（2026-12-11）**：[048](../../specs/048-audit-argument-minimization/spec.md)。新增 `ToolAuditArgumentMinimizer`（**可枚举白名单**：工具 → 保留字段；未登记工具退到「只留键名」的 fail-closed 默认），在 `JpaToolInvocationAuditor.save` 这个唯一写库口最小化 `tool_invocations.input_json`。`paramsHash` 复用 `CompositeTargetVersionResolver` 按**原文**计算，与 022 审批同值，所以「审批参数 == 审计参数」可证。`input_json` 语义从「模型入参原文」收紧为「最小化参数摘要」，历史行不回填、不迁移。查询侧：`ToolInvocationAuditView` 原本就不暴露 `inputJson`，本次新增 `inputMinimized` + `inputSummary` 两字段，历史行恒为 `false` / `null`。**读取侧判定收紧为三键齐全**（`minimized` + `paramsHash` + `operation`），防止历史行里模型自己写出的 `minimized:true` 被误判成已最小化而把原文当摘要回显（core 与 storage 各一条对应用例）。零新增迁移、零新增依赖。
- [x] **长期记忆的写入与清理。** 现在只有 `GET /api/v1/agents/{name}/memory`，页面只读。需求里的手动写入和清理要补 API，再补到 Agent 记忆页。`recall_memory` 仍是 Agent 工具，不做成第二个搜索框，除非写入 API 需要按关键词定位某一条。
  - 复核（2026-12-08）：**已交付**。后端在 `MemoryAdminApiController` 的写入 / 作废之外，补了 `GET /{name}/memory/entries?includeInvalidated=`（按 Agent 列出结构化条目）；`MemoryPage.vue` 新增结构化条目区（列表 / 新增 / 作废 / 候选批准·拒绝·对账），并删除了「控制台不提供任何修改入口」的旧文案。运行时实测：能读到 Agent 运行时 `save_memory` 写入的条目，手工写入返回新 `entryId`。

### 6.5 主会话派发子会话

参照 DeepSeek 公开的 [`dsh-superagent`](https://github.com/deepseek-ai/dsh-superagent-prototype) 研究原型：人对着一条主会话，主会话把每件活开成工单，工单在自己的会话和目录里做完，再把结果说回原来的对话。扩展阶段先交付同一业务 Agent 内的子会话，复用 `AgentService`。跨业务 Agent 委派按后续条目跟踪。

依赖第 6.1 节的显式新建。定时任务的 `scheduler` 会话和管理台的 `admin:console:<name>` 继续是粘性单会话，不自动变成总管。

> 2026-12-07 复核：前六条已由 **023（V12）** 交付并通过验收；「外层产品另立」是范围声明，已完成；「跨业务 Agent 委派」有门禁骨架但未验收，仍为后续项。

- [x] **工单与子会话。** 主会话仍是现有粘性三元组，只负责接话、决定是否开工、收回摘要。每张工单新建一条 `sessions` 行，记下父会话 id 和工单 id。id 拼接仍只在 `SessionManager`。子会话走现有 `AgentService.process`，可以用同一个 Profile。
  - 落点（2026-12-07）：`work_orders` 表同时记 `parentRunId` / `parentSessionId` / `childRunId` / `childSessionId`（`WorkOrder`）；子会话 id 由 `SessionManager.childSessionId` 单点生成（`DefaultDelegationServiceImpl:272`），子运行走 `AgentService`。
- [x] **摘要回主会话，正文留在子会话。** 主会话历史只留工单、子会话 id 和结果摘要。子会话的 `messages_json` 不抄回主会话。
  - 落点（2026-12-07）：`WorkOrderOutcome.summaryForParent` 只带脱敏摘要；`DelegationService` 契约明写「绝不回灌子会话原始历史」；摘要经 `SensitiveDataSanitizer` 且按 `summaryMaxChars` 截断。
- [x] **审计落在子会话。** `llm_calls` 与 `tool_invocations` 继续按 `session_id` 记账，因此记在子会话上。补父会话到子会话的关联，供第 6.4 节从主会话翻到这些账。不另建一套审计表。
  - 落点（2026-12-07）：审计仍走既有两表按 `session_id` / `runId` 记账，未另建表；父→子关联由 `work_orders` 承载，`WorkOrderAuditView` + `GET /api/v1/work-orders/{id}/audit` 按子 `runId` 下钻、零串账（验收 TC-023-01）。
- [x] **主会话工具收窄，子会话按委派权限执行。** 主会话只可直接派工、查状态和收摘要。子会话工具范围由明确的委派授权与子会话 Profile、沙箱共同约束。主会话的直接执行工具集与委派授权分别配置。首版先验收同一业务 Agent 内的只读委派。
  - 落点（2026-12-07）：`Profile.delegation().delegatableTools()` 与直调工具集分开配置（`AgentLoader:324-334`）；`DelegationPolicy.resolveGrant` 求「父可委派池 ∩ 目标声明 ∩ 工单请求 ∩ 目录可用」三方交集，v1 硬过滤为 `readOnly && sideEffectClass == READ_ONLY`（交互场景额外放行 `ask_user`）。
- [x] **工单运行边界。** 记录子运行状态、实际 token 用量和超时或取消结果。工单内相关审计可从父会话追到子运行。并行工单设槽位上限，涉及文件或命令的并行工单须先分配各自的工作目录并纳入沙箱白名单。
  - 落点（2026-12-07）：`WorkOrder` 记 `status` / `promptTokens` / `completionTokens` / `totalTokens` / `budgetMs` / `activeDurationMs` / `errorMessage`；`DelegationQuotaManager` 设单父运行并发槽位与全局槽位；父取消级联子取消（TC-023-03）。
  - **2026-12-08 修正**：此前 `parallel-write-enabled` 只有定义、无读取分支（死配置），`DelegationGrant.workspaceId` 恒为 `null`。现已改为真门禁——开启时每张含写工具的工单分配 / 复用 025 `TaskWorkspace` 并绑定到子运行，拿不到工作区即 `WRITE_REQUIRES_TASK_WORKSPACE` 拒绝（fail-closed）；关闭时维持只读硬过滤且不分配工作区。
- [x] **问人回到主会话。** 子会话的提问或审批复用第 6.3 节的等待机制，由主会话呈现。定时和 webhook 触发的子会话仍保持「不支持、立刻失败」。
  - 落点（2026-12-07）：`ChildInteractionRouter` 的 `onChildWaiting` / `onChildResumed` 把子运行 `WAITING_INPUT` 映射到工单与父运行同步等待、按原剩余预算恢复；`isInteractiveSupported` 对定时 / 无交互入口恒 `false`，子运行快速失败且零等待行（TC-023-04）。
- [x] **外层产品另立。** 本项不做 GitHub / 飞书监听、主动巡检和 Watchdog。那些仍归第 5 节的企业 IM 与后续扩展。
  - 复核（2026-12-07）：范围声明，023 未越界；企业 IM 入站仍在第 5 章未开工。
- [ ] **跨业务 Agent 委派（后续）。** 同一 Agent 内的子会话跑通后，再允许把检索或分析交给另一个命名 Agent。独立规格明确可委派对象、可传递数据、工具权限与取消归属，复用父子运行关系、独立会话和现有审计。
  - 复核（2026-12-08）：**能力已验证，但按设计仍默认关闭。** 成功路径现由 `DefaultDelegationServiceTest#tc023_02_crossAgentSuccessPath` 覆盖（`cross-agent-enabled=true` + `allowed_targets` 含目标 + 目标声明所需只读工具）：子会话 / 子运行各 1、`grantedTools` 只含交集、任务数据按 `allowedDataFields` 过滤、审计按子 `runId` 归档。本条要求「独立规格明确可委派对象 / 可传递数据 / 工具权限 / 取消归属」，这些语义已由 023 的 `allowed_targets` + `filterTaskData` + 三方交集 + 父取消级联实现，**剩余的是是否默认启用这一产品决策**，不是代码缺口。
  - 同批修正：`parallel-write-enabled` 由死配置转为真门禁（详见 `specs/023-.../acceptance-report.md` 条件门禁表）。


- [x] **调查类子任务回传结论和证据。**
  - **落点（2026-12-13）**：[052](../../specs/052-delegation-evidence-contract/spec.md)。`DelegationTaskTemplate` 在 `taskPrompt` 末尾**追加**三段要求（结论 / 依据 / 未验证项），不改原文、不写入 `task_input_json`、不参与 `request_fingerprint`（同参重放仍命中幂等）；`DelegationResultSummary` 先脱敏再判结构，缺失段显式标注，超 `summaryMaxChars` 时保留结论 + 未验证项并把依据折叠为子会话引用。开关 `sableos.delegation.evidence-contract-enabled`（默认 true，关闭回退 023 行为）。15 条新用例。 在现有委派任务模板中约定三项回传内容：结论、文件依据（路径及行号或相关片段）、未验证项。沿用工单的脱敏摘要交回主 Agent，便于复核和后续交接。 [课件参考](https://aicodex.cc/student/lesson/f6d8b2ef-4011-4747-a823-d1efabdcd71b)
  - **验收**。分别派只读工单调查启动入口与环境条件。核对主 Agent 能沿两份摘要找到依据。若只查过配置和源码，最终启动说明应保留「未实跑」。若依据缺失，先补查，再写入结论。

- [x] **让只读子会话接着工作。**
  - **落点（2026-12-13）**：[054](../../specs/054-delegation-continuation/spec.md)。Flyway **V21** 去掉 `work_orders.child_session_id` 唯一约束、新增 `source_work_order_id` 与两个索引。`WorkOrderRequest.sourceWorkOrderId`（保留 8 参兼容构造）+ `delegate_task` 可选参数；`resolveContinuation` 8 类 fail-closed 校验后复用来源子会话、新 `workOrderId` / `childRunId`，授权取本轮交集，`AgentService` 会话锁串行追加。只读端点 `GET /api/v1/sessions/{sessionId}/delegations/continuations`。20 条新用例（含真 SQLite V21 迁移）。 主 Agent 用上一张工单的编号提交追问。沿用原子会话的历史，为追问新建工单和子运行，单独记录状态、摘要和审计。复用现有 `AgentService`，让同一子会话按顺序完成任务。 [课件参考](https://aicodex.cc/student/lesson/88b8ca4b-a2bd-4726-9354-1d55397c4f7f)
  - **实现边界**。首版从同一主会话对已完成只读工单的追问做起。续派时校验会话归属，重新计算本轮工具授权，并检查旧历史是否仍可使用。当前 `work_orders.child_session_id` 有唯一约束，迁移时将关联改为同一子会话可对应多张工单，同时保持每张工单的子运行标识唯一。 [现有工单约束](../../sableos-storage/src/main/resources/db/migration/sqlite/V12__work_orders.sql#L5)
  - **续派流程**。在现有委派入口增加可选的来源工单编号。先用它查到原子会话，再从存储读取该会话的历史并追加本次追问。通过现有会话串行机制等待前一次写入完成，单独保存本轮结果。旧历史的可用权限无法确认时，改走新开工单流程。
  - **子会话查询**。按主会话维护运行时内存索引，存子会话编号、最近可续派的工单编号和任务状态。提供只读查询入口，按当前主会话与调用方权限列出关联子会话。索引缺失或进程重启后从数据库补查，数据库保留工单关系和会话历史。验收时在主模型上下文里省略旧编号，确认能查询后续派，并核对其他主会话查不到这些编号。
  - **验收**。首次调查启动入口，随后追问同一环境变量在哪里读取。两次返回同一 `childSessionId`，各有独立的 `workOrderId` 和 `childRunId`，第二次能沿前一次的材料继续查。并发追问串行落历史，其他主会话不能通过工单编号续派，撤权后不能继续使用失去授权的工具或历史材料。

### 6.6 Agent 运行收尾与工具调用诊断

> 来自 Agent Loop 课件对照。建议先交付停止原因，再增加运行摘要。重复失败停止从只读工具开始验证，按 Agent 启用。 [循环基础](https://aicodex.cc/student/lesson/26218de5-12a4-4620-b826-292f8022a627) · [继续与停止](https://aicodex.cc/student/lesson/10fc406e-ab85-42fa-a674-9ebac6e5aadb) · [035 实施待办](../../specs/035-run-outcome-tool-diagnostics/tasks.md)

- [x] **优先补齐结构化停止原因。** `ReActLoop` 正常答完和达到轮数上限目前都可沿 `Finished` 路径得到 `terminalReason=COMPLETED`。沿现有 `terminalReason` 字段和 `RUN_TERMINAL` 事件传递具体原因，CLI 和管理台据此区分正常收尾与达到轮数上限。 [循环收尾](../../sableos-core/src/main/java/com/sableos/core/react/ReActLoop.java#L234) · [运行终态](../../sableos-core/src/main/java/com/sableos/core/run/RunCoordinator.java#L561)
  - 验收覆盖正常答完、达到轮数上限、取消和超时。最后一个允许的模型轮次若已给出回答且没有工具请求，应记为正常完成。检查运行详情与终态事件一致，每次运行只发布一个终态。
  - **落点（2026-12-08）**：`RunStopReason`（`NATURAL` / `MAX_ITERATIONS`）随 `ReActOutcome.Finished` 传递，`RunCoordinator.complete` 写入 `terminalReason`；`toolCalls().isEmpty()` 分支先于迭代递增，故最后一轮自然收尾判 `NATURAL`。CLI chat、`sableos run` stderr 与管理台运行进度面板展示。用例 `ReActLoopStopReasonTest`（5）覆盖含边界的两向断言。
- [x] **按 `runId` 显示运行摘要。** 复用模型和工具审计，汇总模型尝试次数、重试次数、工具实际执行次数和执行前拒绝次数。在 CLI 和管理台的运行结束处展示。工具计数以实际进入 `execute()` 为准，现有 `REAL` 审计也可能来自参数校验等提前返回的分支。 [运行审计读取](../../sableos-storage/src/main/java/com/sableos/storage/JpaRunAuditReader.java#L28) · [工具执行边界](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutor.java#L331)
  - 验收时让同一次运行的两个模型步骤各因限流重试一次，确认共 4 次模型尝试、2 次重试，并核对工具实际执行和授权拒绝的明细。`attempt_index` 在每个步骤从 1 开始，按审计逐条汇总失败尝试和实际发生的重试。
  - **落点（2026-12-08）**：`RunSummary` / `RunSummaryReader` / `AuditRunSummaryReader`，五项计数严格按 `runId` 聚合；`retryCount` 按 `recovery_action` 逐条识别而非取 `attempt_index` 最大值。新增 `ToolExecutionMode.NOT_EXECUTED`，把「工具不存在 / 入参非法 / 人工答复回填」移出 `REAL`，使 `REAL ⇔ 真正进入 execute()` 成为可依赖判据。摘要并入 `GET /api/v1/runs/{runId}` 的 `summary` 字段与 `RUN_TERMINAL` 负载；`--output json` 扩为 13 字段。运行时实测：一次 mock 运行给出 `llmCallCount=2 / attemptCount=2 / retryCount=0 / toolExecutedCount=1`。
- [x] **对连续重复失败的只读工具提前收尾。** 在单次运行中，识别同一工具、等价参数连续返回同一种失败的情况。按配置达到阈值后停止，并在终态关联工具调用 ID 和脱敏失败摘要。 [结构化工具结果](../../sableos-core/src/main/java/com/sableos/core/tool/ToolResult.java#L11)
  - **落点（2026-12-08）**：`RepeatedFailureState` 按 `toolName` + 022 `paramsHash` + 规范化失败类别计连续次数，任一变化或一次成功即清零，按运行隔离；只对只读工具生效。`Profile` 增第 14 组件 `RepeatedFailureConfig`（默认关闭，阈值默认 3、下界 2）并补齐构造器重载；`AgentLoader` 解析 `AGENT.md` 的 `repeated_failure` 段。停止时 `RunStopReason.REPEATED_FAILURE` 经 `complete(runId, reason, detail)` 把工具调用 ID 与脱敏摘要写入 `errorMessage`。CLI chat 与管理台运行进度面板均已展示该原因与明细。运行时实测：`threshold: 1` 被拒（「必须 ≥ 2」），配置校验生效。
  - 验收时用相同 `grep` 请求连续返回同类失败触发停止，确认终态可回查最后一次失败。达到阈值前换搜索条件时应继续，计数从新条件重新开始。另覆盖更换工具、中途成功以及并发运行独立计数。
  - 后续评估用工具调用记录观察 `A → B → A → B → A` 模式，核对命中是否确实停滞，并把正常回查纳入样例，再决定是否启用提前停止。

### 6.7 会话任务计划与进度

> 来自 ReAct 与 Planning 课件对照。第 7.7 节已交付会话清单持久化与共享任务。本节补齐用户看进度、Agent 按证据更新计划以及续接任务时读取已有清单的能力。 [课程参考](https://aicodex.cc/student/lesson/a64d358f-f6bc-4f82-8cfa-f71e5539ec39)

- [x] **优先在管理台会话页展示 Todo。** 复用 `GET /api/v1/sessions/{sessionId}/todos`，展示各项状态和进行中的 `activeForm`。打开或切换会话时加载，`todo_write` 成功后按现有运行事件刷新。 [会话清单接口](../../sableos-web/src/main/java/com/sableos/web/api/SessionTodoApiController.java#L59) · [会话页运行事件](../../sableos-web/src/main/frontend/src/pages/SessionsPage.vue#L403)
  - 验收用持续多轮的任务检查计划更新，清空后检查空态，切换会话后检查数据隔离，并验证有权用户能回看归档会话的清单。
  - **落点（2026-12-08）**：新增 `SessionTodoPanel.vue`；`SessionsPage` 在打开 / 新建 / 刷新 / 清空会话时同步加载与清空，请求带序号使迟到响应被丢弃；`todo_write` 成功后在既有 `TOOL_FINISHED` 事件里重载一次，未新增轮询。状态按后端直传的小写常量（`pending` / `in_progress` / `completed`）建模，未知值中性显示不崩溃。
- [x] **为复杂任务约定可验收的计划步骤。** 在适用的 Agent 指令或 Skill 中，约定跨文件、需要多步验证的任务使用 `todo_write`。步骤要写清动作和完成依据，拿到对应结果后再标记完成。遇到阻塞时说明原因和替代路径。简单问题可以直接处理。 [会话清单工具](../../sableos-tool/src/main/java/com/sableos/tool/builtin/TodoTools.java#L57)
  - 验收覆盖跨文件分析、首次查找失败后改走替代路径、简单查询三种场景。检查已完成步骤均有源码或执行结果支持。
  - **落点（2026-12-08）**：`sableos profile create` 骨架新增「任务计划约定」五条；新增 `examples/lesson31/skills/plan-with-todos/SKILL.md` 提供好坏步骤对照、阻塞写法与「`todo_write` 是全量替换」提醒；`ProfileCommandTest` 锁住骨架内容。人工端到端验收（跨文件分析案例）仍待执行，见 [specs/036 tasks T015](../../specs/036-session-plan-progress/tasks.md)。
- [x] **让 Agent 在接续长任务时读回会话清单。** 复用 `SessionTodoStore.get(sessionId)`，为启用计划能力的 Agent 提供按当前会话读取清单的只读工具。继续已有任务时，先确认已完成、进行中和待处理的步骤，再选择下一步。 [会话清单存储契约](../../sableos-core/src/main/java/com/sableos/core/task/SessionTodoStore.java#L21)
  - 验收时写入部分完成的计划，重启进程并继续同一会话，检查 Agent 能读回原清单并接着处理剩余项。另验证空清单、跨会话隔离和只读行为。
  - **落点（2026-12-08）**：`TodoTools` 新增 `read_todos`——**零入参**（运行时核对 `inputSchema` 为 `properties:{}` / `required:[]`），会话只取 `TraceContext` 当前会话、绝不从参数接收（与 `todo_write` 同一口径）；空清单返回 `items:[]` 加 `note`。`@ToolAttributes(readOnly=true, sideEffectClass=READ_ONLY)`，已进 `ToolSandboxWiringTest.EXEMPTIONS` 与内置工具清单。五组用例覆盖读回 / 空清单 / 跨会话隔离 / 只读不变状态 / 注解契约。

### 6.8 工具契约与写入验收

> 来自 Tool Calling 课件对照。复用现有工具注册、受保护写入和运行审计。 [课程参考](https://aicodex.cc/student/lesson/160c746c-b493-44b1-9f5b-3eedef54a44b) · [现有写入保护](#76-代码-agent-工作流)

- [x] **优先补清文件工具的使用场景。** 在 `write_file` 的模型可见描述里写清适合新建或整文件覆盖，单处局部修改用 `edit_file`，同一文件内多处精确替换可用 `multi_edit`。 [文件工具定义](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L210)
  - 验收时检查注册后的工具描述，并分别给 Agent 一道新建文件和一道只改一处的任务，核对实际工具选择。
  - **落点（2026-12-08）**：三个写类工具的描述已重写——`write_file` 明确「新建 / 整文件覆盖，单处修改不要用」，`edit_file` 明确「已有文件里一处精确替换，多处改动用 `multi_edit`」，`multi_edit` 明确「同一文件多处、一次提交、任一条失败整批拒绝」。`ToolDescriptionContractTest` 把三条场景变成可执行断言（含「三个描述互不相同」）。
- [x] **验证工具声明与执行行为一致。** 复用 `SableToolContractTest` 的注册基线与各工具现有用例，先核对高频文件工具注册后的 `required`、可选参数默认值、缺参或类型错误的反馈，以及空结果的含义。按现有覆盖补缺口。 [工具契约测试](../../sableos-tool/src/test/java/com/sableos/tool/SableToolContractTest.java#L32) · [读取工具边界用例](../../sableos-tool/src/test/java/com/sableos/tool/builtin/FileToolsTest.java#L118) · [036 T015 契约问答](../../specs/036-session-plan-progress/tasks.md#51-t015-跨文件分析验收案例)
  - 验收从运行时注册的 Schema 取必填与可选字段，用实际工具输出核对默认行为和错误反馈。覆盖搜索无命中与搜索执行失败两个场景。
  - **落点（2026-12-08）**：`SableToolContractTest` 扩到 38 项——`required` 与声明交叉核对、`read_file` 的 `offset` / `limit` 默认值经真实执行验证、缺参与类型错误可定位（新增 `ToolArgumentValidator` 按注册 schema 前置校验，把裸 NPE 变成「缺少必填参数：path」）、「无命中」与「执行失败」语义分离。
  - **行为收紧（有意，与 schema 对齐）**：`edit_file` 显式省略 `newString`、`write_file` 传 `content: null` 不再走实现里的宽松兜底（前者曾被静默当作「删除该段」、后者会清空文件），现在按声明的契约失败并点名参数。
- [ ] **验收一次完整的「修改 → 查看差异 → 跑目标测试」。**（人工验收脚本，尚未执行；步骤见 [037 T016](../../specs/037-tool-contracts-and-search-efficiency/tasks.md)） 在隔离的练习仓库交给 Agent 一处有目标测试的小修改，使用现有文件工具和获准的 `shell` 命令。按同一 `runId` 核对真实写入、Git 差异和目标测试结果。 [运行审计](../../sableos-web/src/main/java/com/sableos/web/api/RunApiController.java#L186) · [工具执行模式](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutionMode.java#L4)
  - [ ] 验收新文件的写、读、跑、验。新建实现和测试，局部修改测试后回读，运行目标测试，并用 `git status --short` 核对两个 `??` 路径。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#新文件的写读跑验)
  - [ ] 验收同一条目标测试先失败后通过。先用测试捕获故意写错的实现，修正实现后用同一命令复跑，保留两次结果。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#同一条目标测试先失败后通过)
  - [ ] 验收批准创建后拒绝编辑。批准 `write_file` 并回读文件，再拒绝 `edit_file`，核对文件内容、Git 状态及 `REAL` / `DENIED` 审计。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#批准创建后拒绝编辑)
  - [ ] 对照同一个 `edit_file` 调用的两种拒绝。规则拒绝直接返回 `RUN_GRANT_DENIED`，人工拒绝经审批返回「审批已拒绝」。分别核对审批记录、`DENIED` 审计和目标文件内容。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#批准创建后拒绝编辑)
  - [ ] 验收同一轮的两次写入分别审批。批准第一项、拒绝第二项，按同一 `runId` 对照两个审批请求和工具调用，核对第一份文件只写一次，第二份文件未创建。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#同一轮的两次写入分别审批)
  - [ ] 验收文件修改和运行测试分别审批。批准 `edit_file` 后回读，等待独立的 `shell` 审批时核对测试进程尚未启动，批准命令后核对目标测试实际通过。 [037 T016 验收步骤](../../specs/037-tool-contracts-and-search-efficiency/tasks.md#文件修改和运行测试分别审批)
  - 验收以预期文件差异、目标测试的成功状态及输出为依据。用试跑或跳过的记录做对照，核对验收结论能区分实际改动与模拟结果。

### 6.9 搜索读取与目录排除

> 来自「搜索内容与列出文件」课件对照。 [课程参考](https://aicodex.cc/student/lesson/30564b1b-1e45-4bcd-ba1e-ff79dc54a5e1)

- [x] **优先让 `grep` 逐行读取。** 参考 `read_file` 的缓冲读取方式，扫描时只保留有限的匹配行。沿用全局 200 条上限，确认第 201 条有效命中后再提示截断。若某个文件后段解码失败，丢弃该文件已收集的命中，按现有跳过语义继续搜索。 [读取窗口](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L161) · [grep 匹配实现](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L480)
  - 验收覆盖大文件、恰好 200 条、超过 200 条，以及前段命中但后段存在非法 UTF-8 的文件。核对结果内容、行号和截断提示。
  - **落点（2026-12-08）**：`appendMatches` 改为 `BufferedReader` 逐行读取，输出格式 `file:line:content` 不变。实测 64MB 堆可扫 110MB / 400 万行文件（改动前整读同一文件必 OOM），8MB 堆也能完成。恰好 200 条不提示截断、第 201 条有效命才提示；单文件解码失败丢弃该文件已收集的命中并继续搜索。
- [x] **给 `grep` 和 `glob` 增加可配置的目录排除规则。** 两个工具共用排除口径，在遍历进入匹配的子目录前就跳过该目录，适用于依赖目录和构建目录。搜索结果提示本次使用了哪些排除规则。 [grep 与 glob 入口](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L297)
  - 验收对同一测试目录分别使用空配置与显式排除配置。核对两个工具都跳过指定子树，其他目录里的命中照常返回。仅在排除子树中存在匹配时，结果应显示当前范围内无匹配，并带上排除说明。
  - **落点（2026-12-08）**：新增配置键 `sableos.tools.search.exclude`（默认空列表）。匹配语义是**相对路径段尾部序列、大小写不敏感**，不是 glob。`grep` 与 `glob` 共用 `SearchExclusions`，用 `preVisitDirectory` + `SKIP_SUBTREE` 在**进入目录前**跳过；结果附本次使用的排除说明，仅排除子树有匹配时给出「当前范围内无匹配」。空配置行为与改动前完全一致（有回归用例）。

### 6.10 文件编辑定位与回执

> 来自「文件读取、写入与局部修改」课件对照。复用 §6.8 的写入验收流程核对编辑结果。 [课程参考](https://aicodex.cc/student/lesson/8df184e9-d4c4-4a26-bc6e-295e3679777d) · [写入验收](#68-工具契约与写入验收)

- [x] **优先给 `edit_file` 的匹配失败补定位提示。** 完整旧文本未命中时，如果首行能在同一文件中定位，返回少量候选行号，提示 Agent 先用 `read_file` 回读并从源码重新选取旧文本。旧文本多处命中时返回候选行号，并提示扩大前后文，直到定位唯一。 [现有精确匹配](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileEditTransformer.java#L25)
  - 验收覆盖首行有候选但整段不符、整段多处匹配、完全无候选三种情况，核对提示的行号和重试指引，并确认失败前后文件内容一致。
  - **落点（2026-12-08）**：三种失败互斥且都可操作——「首行有候选、整段不符」给候选行号（上限 5）与回读指引；「多处匹配」给各匹配行号与扩大前后文的指引；「无候选」明确区分。`multi_edit` 复用同一套定位。**唯一性判定保持 025 的严格口径**：重叠出现也算多处（用 `indexOf(old, first + 1)` 判重，不用非重叠扫描），否则 `"aaa"` 里的 `"aa"` 会被当成一处、等于放松语义。失败路径零写入有断言守住。
- [x] **在 `edit_file` 成功回执中报告修改位置。** 除文件路径外，返回替换前的起止行，以及旧片段和新片段的行数。Agent 可以从修改起点回读目标范围。 [现有编辑回执](../../sableos-tool/src/main/java/com/sableos/tool/builtin/FileTools.java#L247)
  - 在「修改 → 查看差异 → 跑目标测试」验收里覆盖单行扩为多行、多行缩短两种替换，核对回执中的位置和行数与实际 diff 及回读内容一致。
  - **落点（2026-12-08）**：回执含「已编辑: <path>」「位置: <起>-<止>（替换前，1 起算）」「行数: 旧片段 N 行 → 新片段 M 行（±K）」以及回读指引。`multi_edit` 逐条给出替换次数、位置与行数，行数按**该条应用前**的文本计算，与「后一条看到前一条改完的文本」语义一致。

### 6.11 命令执行结果与超时

> 来自「执行命令并读取结果」课件对照，补齐目标测试的过程留证。 [课程参考](https://aicodex.cc/student/lesson/5cc857f8-1ba1-4517-8516-aa8b1ef9dc7f) · [写入与测试验收](#68-工具契约与写入验收)

- [x] **优先保留退出码和两路输出。** 给 `shell` 提供机器可读的命令结果，分别记录 `exitCode`、`stdout`、`stderr` 和终止状态。按实际退出状态判断成败，保留有输出的两个通道。 [现有结果处理](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L99)
  - 验收覆盖退出码为 `0` 且 `stderr` 有警告，以及非零退出且失败详情只写到 `stdout`。核对 Agent 能同时获得成败和诊断内容。
  - **落点（2026-12-08）**：`ShellTools` 返回固定键 JSON（`exitCode` / `stdout` / `stderr` / `terminationStatus` / `stdoutTruncated` / `stderrTruncated`，记录体在 `ShellTools.CommandResult`）。成败只看退出码——`completed` 在 `exitCode != 0` 时抛**不可重试**的 `ToolFailureException`，且失败消息是「一行人话 + 完整结果 JSON」，**两路输出都在**（此前 `stderr.get()` 后直接抛，`stdout` 被丢弃）。`terminationStatus` 取 `EXITED` / `TIMED_OUT` / `INTERRUPTED`，超时与中断同样保留已收集输出。用例 `ShellToolsTest#shell_exitZeroWithStderrWarningSucceeds` / `#shell_nonZeroExitKeepsStdoutDetail` / `#shell_terminationStatusesAreDistinct`。
- [x] **在采集阶段限制输出的内存占用。** 为 `stdout` 和 `stderr` 分别设置保留上限。超限后继续并行排空管道，只保留有界的日志头尾，并标记哪一路被截断。 [现有管道读取](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L85) · [当前缓冲方式](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L120)
  - 验收用同时写满两路的大输出命令，确认命令能正常结束、保留量受限、末尾诊断可见，且截断标记对应正确的通道。
  - **落点（2026-12-08）**：`ShellTools.drain(InputStream, int)` 用「头部 `maxBytes/2` + 环形尾部其余」两段保留，中间读入即丢但**照常排空**（停读会让子进程写阻塞、被误判超时）。截断标记由尾部累计写入量判定，**恰好填满一轮不标记**——`drain_truncationBoundaryIsExact` 直接对字节流钉住这条边界。标记严格按通道，未超限的一路恒为 `false`。上限来自 `sableos.tools.shell.stdout-max-bytes` / `stderr-max-bytes`（默认各 64 KiB，`ShellToolProperties` 防御性校验，< 2 或 timeout ≤ 0 在启动期快速失败）。用例 `#shell_largeOutputIsBoundedOnBothStreams` / `#shell_truncationFlagIsPerChannel` / `#shell_largeOutputStillDrainsSoProcessDoesNotBlock`。
- [x] **让整次 `shell` 调用共用一个截止时间。** 等待进程结束、收集输出和有界清理都使用同一份剩余时间。到达期限时保留已收集的输出和明确的超时状态，并触发现有进程树清理。 [现有等待与清理](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L88)
  - 验收覆盖命令超时、命令接近截止时间退出但输出仍在收尾两种场景。核对调用能在预算内收尾，并保留可用的诊断信息。
  - **落点（2026-12-08）**：`shell` 起进程后立刻以 `System.nanoTime()` 落一个 `deadline`，`process.waitFor` 与两路 `awaitBounded(future, remaining(deadline))` 都只拿**剩余预算**；剩余 ≤ 0 时 `Future#get(0)` 立即超时、不退化成无界等待（此前 `stdout.get()` / `stderr.get()` 无参数，命令已退出但残留子进程攥着管道就会挂到进程树自然死掉）。超时路径先 `killTree`（子孙 → 自身）再在 `KILL_GRACE`（200 ms）内收已读内容。`awaitBounded` 刻意**不** `cancel(true)`：`InputStream.read` 不响应中断，真正让排空线程停下的是 `killTree` 关掉写端；`DRAINER` 也刻意不 `close()`，因为 `ExecutorService.close()` 会无限期等在途任务，等于把无界等待引回来。用例 `#shell_timeoutKeepsCollectedOutput` / `#shell_exitedButPipeHeldReturnsWithinBudget`（父进程立刻退出、派生进程继承管道的跨平台夹具）。
- [x] **让 `shell` 实时发布脱敏后的命令输出。** 复用运行事件，按 `toolCallId` 关联增量并标明 `stdout` 或 `stderr`。增量在发布前按各通道缓冲和脱敏，与输出限长一并验证。命令结束后仍返回退出码、终止状态和最终工具结果。 [现有输出读取](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L85) · [课件参考](https://aicodex.cc/student/lesson/e92639b6-0b57-4cee-a03f-4d4dbe9e234a)
  - 验收用分两次输出的测试命令，确认首段在进程退出前可见，两路标记正确，跨片段的假凭据已经脱敏。进程结束后核对退出码和最终结果。
  - **落点（2026-12-11）**：[045](../../specs/045-shell-live-output/spec.md)。新增非终态 `RunEventType.TOOL_OUTPUT`，固定负载 `toolCallId` / `stream` / `seq` / `text` / `redacted`。`StreamingOutputPump` 在保留裁剪**之前**按行切分发布，脱敏集中在 core 的 `RunEventToolOutputPublisher`（`SensitiveDataSanitizer`）。端口 `ToolOutputPublisher` / `ToolOutputContext` 定义在 core、tool 侧消费（依赖倒置），`ToolExecutor` 执行期安装，**无事件口零发布**。发布上限 `publish-max-bytes`（默认 32 KiB/通道）与 039 的保留上限**互相独立**。39 条新用例（core 11 + tool 16 + cli 5 等），`ShellToolsTest` 既有 17 条一行未改。
  - **已知遗留（有意）**：单行超过发布上限且落在 carry 里时，切点仍可能截断凭据；PEM 多行模式只在行内匹配。
- [x] **为 `shell` 流式输出补充无换行尾段的验收。** 命令退出时将各通道缓冲的尾段脱敏后发出，再展示结束状态。 [命令输出读取](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L85) · [课件参考](https://aicodex.cc/student/lesson/6ac2cd25-2fb1-4834-b5b0-3eaa4476e7fa)
  - 用测试命令在 `stdout` 和 `stderr` 各写一段不带换行的尾部文字。核对每段文字完整显示一次、通道标记正确，随后独立展示退出状态和最终工具结果。
  - **落点（2026-12-11）**：[045](../../specs/045-shell-live-output/spec.md)。EOF / 收尾时把两路 carry 尾段各发一次且**早于 `TOOL_FINISHED`**；`StreamingOutputPumpTest` 断言每段只发一次、通道标记正确，随后独立展示退出状态与最终结果。
- [x] **为 `shell` 增加子命令和参数级授权。** 保留可执行程序白名单，在启动进程前按结构化 `arguments` 检查获准的子命令和参数范围。例如为只查仓库的 Agent 允许 `git status`、`git diff` 等明确的查询操作。 [现有程序白名单](../../sableos-tool/src/main/java/com/sableos/tool/sandbox/WhitelistSandbox.java#L145) · [课件参考](https://aicodex.cc/student/lesson/0e54a080-3279-453f-9023-ea0c71c7e142)
  - 验收对同一个已在白名单内的可执行程序提供一组获准参数和一组未获准参数。核对获准请求按现有流程执行，未获准请求返回参数策略拒绝原因。
  - **落点（2026-12-11）**：[043](../../specs/043-shell-argument-authorization/spec.md)。新增 `ToolPreExecutionGuard`（core 端口）+ `ShellArgumentGuard`（tool 实现），判定点前移到 `tool.execute()` **之前**；`WhitelistSandbox` 与 `ShellTools` 内各做一次直接调用兜底。策略语义：首 token 子命令 + 子命令选项白名单 + 全局选项顺序 + `--` 终止符 + **危险选项优先**；**无条目即不收紧**（向后兼容）。实现比规格更严一处（危险选项额外匹配 `--opt=value` 形态），已回写 spec FR-005。配置 `sableos.tools.shell.arguments.*`，**零 Flyway 迁移**。拒绝落 `[DENIED:ARGUMENT_POLICY]` + `execution_mode=DENIED`。
- [x] **验收启动进程前的拒绝与启动后的失败。** 复用现有白名单测试，用进程启动测试替身断言程序或参数策略拒绝时启动调用为零。再用可控的测试进程返回非零退出码，核对命令结果和审计能区分两种情况，并且只有实际退出时才记录退出码。`REAL` 表示进入工具 `execute()`，子进程是否启动需单独核对。 [现有命令测试](../../sableos-tool/src/test/java/com/sableos/tool/builtin/ShellToolsTest.java#L36) · [执行审计](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutor.java#L436)
  - **落点（2026-12-11）**：[043](../../specs/043-shell-argument-authorization/spec.md)。进程创建抽成 `ShellProcessLauncher`，`ShellToolsLaunchTest` 用 `CountingLauncher` 断言「程序或参数策略拒绝时 `start()` 零调用」；`ShellArgumentAuditTest` 断言拒绝路径落 `execution_mode=DENIED` 且**不带 `exitCode`**，获准后真实非零退出落 `REAL` 且带实际 `exitCode`——两者可从审计区分。

### 6.12 普通任务中断后的恢复与核对

> 目前重启后可以找回会话，等待提问或审批的运行也有挂起快照。普通运行中断后会标记为失败，在原会话里发送“继续”会发起新一轮请求。以下两项配套交付，复用现有数据库、工具审计和挂起状态。 [课程参考](https://aicodex.cc/student/lesson/77fd1d9e-d7cb-49be-9846-eea44ee67dee) · [重启处理](../../sableos-storage/src/main/java/com/sableos/storage/JpaRunStore.java#L85) · [已有挂起快照](../../sableos-core/src/main/java/com/sableos/core/interaction/SuspendedRunState.java#L17)

- [x] **为普通任务增加断点续执行。**
  - **落点（2026-12-13）**：[057](../../specs/057-run-checkpoint-resume/spec.md)。Flyway **V22** `run_checkpoints`（`(run_id, version)` 唯一）；四类写入点 `TASK_START` / `PRE_TOOL` / `POST_TOOL_RESULT` / `TERMINAL`，载荷经 048 同口径最小化并在落库前逐条脱敏；恢复用**新 runId** 接手并 `inheritProgress` 继承已确认进度，重放拦截按当前运行判定；预算**不重置**；普通「继续」仍走新一轮对话。取消时保留已确认结果 / 消息 / 待办 / 用量，在外副作用标 `UNKNOWN`。 在任务开始、工具执行前、工具结果写入历史后、任务停止时保存带版本的运行快照。记录原任务、消息和待办进度、待执行的工具及已确认结果、剩余预算和现场校验信息。按调用编号单独记录动作状态及其是否会改文件或影响外部系统。保存必要的引用和脱敏信息，排除密钥。重启后在原会话提供“恢复中断任务”入口，展示上次进度和待核对项，保留原运行与恢复记录的关联。
  - 验收用“读取文件 → 修改文件 → 运行测试”。在修改成功且结果已保存、测试尚未开始时中断服务。重启后选择恢复，校验通过后接着跑测试，核对修改只执行一次、预算未重置。另测普通发送“继续”仍走新一轮对话，已完成的任务不会自动重跑。
  - [x] **取消任务时保存最后一份完整快照。**
    - **落点（2026-12-13）**：[057](../../specs/057-run-checkpoint-resume/spec.md)。`CANCEL` 快照先于终态写入，`COMPLETE` 后禁止再写 `RUNNING`（条件更新）；保存失败只提示失败、保留上一份完整快照，不伪装成功。 收到取消请求后停止派发新工具，通知子任务停止，保留已确认的结果、消息、待办和用量。已经开始但无法确认结果的写入、通知或脚本标记为 `unknown`。同一运行按版本顺序保存，旧的 `running` 快照不得覆盖最终快照。分别提示任务已取消和进度是否保存成功。 [取消处理](../../sableos-core/src/main/java/com/sableos/core/agent/AgentService.java#L346) · [课程参考](https://aicodex.cc/student/lesson/e55fb80d-a7a8-49e2-a13c-90725735bd96)
    - 验收覆盖正常取消、旧快照延迟写入、保存失败和强制退出。保存失败时保留上次完整快照并提示失败。断电后若只留下 `running` 记录，恢复前仍须核对可能已生效的操作。
- [x] **恢复前核对现场与结果不明的操作。**
  - **落点（2026-12-14）**：[058](../../specs/058-run-resume-verification/spec.md)。`ResumeVerifier` 七项检查（快照完整性与会话归属 → 权限与工具可用性含沙箱白名单 → Agent/模型配置指纹 → 任务工作区 → 子任务 → 待办 → 工具动作）按序短路，首个拦截即 `BLOCKED` 并给原因码 + 影响范围 + 核对方法；采集或检查自身异常一律 fail-closed。`UNKNOWN` 写入用 025 `file_change_records` 的 postVersion 与现盘比对（一致即「已生效、不重放」）；通知一律拦下且绝不自动重发。只读端点 `GET /api/v1/runs/{runId}/resume-verification`。零新增迁移。 校验快照版本、会话归属、当前权限、Agent 与模型配置、工作目录、适用的 Git 提交与文件指纹、子任务状态。结合工具审计和实际结果核对写入、通知及外部调用。发现现场变化、权限失效、子任务状态缺失或操作可能已执行但结果不明时，暂停恢复并说明原因、影响范围和核对方法。核实后重新校验，禁止自动重放未确认的操作。
  - 验收分别模拟文件已写入但结果未保存、通知已送达但回执丢失、同一提交下手改文件、权限被撤销。核对恢复被拦截并给出具体原因，文件不重复写、通知不重复发。对照组在纯读取中断且现场校验通过时允许重新读取。
  - [x] **恢复时给缺失工具结果的调用补上中断说明。**
    - **落点（2026-12-14）**：[058](../../specs/058-run-resume-verification/spec.md)。`RunContext.resumeNoticeToolCallIds` + `PromptBuilder.resumedPairing`：按 `runId` + `toolCallId` 配对后只给**模型可见副本**补「上次调用中断，结果未确认，请先核对」，幂等、不触发任何执行；`sessions.messages_json` 与 `tool_invocations.result_json` 一字不动。 通过恢复检查后，在原会话内按 `runId` 和 `toolCallId` 配对。保留已有结果，仅在发给模型的消息中给缺失项补上“上次调用中断，结果未确认，请先核对”。保留原始审计，不补造成功结果。写入或通知结果仍不明确时继续阻止恢复。 [消息配对](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java#L794)
    - 验收用同一轮两次同名工具调用，只有第二次缺结果。核对第一条结果原样保留，第二条只补一条说明，重复恢复不重复补写，也不因补消息自动执行工具。

### 6.13 终端 Markdown 排版与流式输出

> 在第 7.8 节已有终端渲染基础上改进 `sableos chat`。排版只影响终端显示，保留回答和会话历史原文，保持 `sableos run` 的 JSON、JSONL 输出不变。 [课程参考](https://aicodex.cc/student/lesson/3f4fe427-1174-40ab-ae29-f638b79455cb)

- [x] **识别代码块和表格，保留代码原文。**
  - **落点（2026-12-13）**：[053](../../specs/053-terminal-markdown-blocks/spec.md)。新增 `MarkdownBlockRenderer`（正文 / 围栏 / 表格三态）与 `TerminalDisplayWidth`（East Asian Width 常用区间，宽字符按 2 列）；围栏内**逐字节保留**原文，`formatPlain` 的 `**` / 反引号剥离只作用于非代码行。顺带修掉 `AnsiMarkdownFormatter` 里前导 4+ 空格行整行消失的既有缺陷。 终端渲染时区分正文、围栏代码块和表格。代码块内保留运算符、注释、缩进和空行，表格按列展示。 [AnsiMarkdownFormatter.java](../../sableos-channel-cli/src/main/java/com/sableos/channel/cli/AnsiMarkdownFormatter.java#L47)
  - 验收用带 `# example` 和 `result = 2 ** 3` 的 Python 代码块，后接一张两列表格。当前纯文本模式会删掉注释开头的 `#` 和乘方符号 `**`。修复后在彩色终端和 `--plain` 下核对代码内容一致、表头与数据对齐，纯文本不含颜色控制符。
- [x] **普通文字逐行显示，代码块和表格按块缓冲。**
  - **落点（2026-12-13）**：[053](../../specs/053-terminal-markdown-blocks/spec.md)。`RunEventRenderer` 改为按块缓冲：完整正文行立即输出，围栏与表格攒齐后一次排版；`flushPending` 在工具事件与终态前收尾未闭合块（按原文输出），换 `runId` 清空缓冲。17 条新用例。 收到完整正文行就显示，仅对需要跨行判断的内容暂存，块结束后一次排版输出。工具进度仍及时显示。 [RunEventRenderer.java](../../sableos-channel-cli/src/main/java/com/sableos/channel/cli/RunEventRenderer.java#L134)
  - 验收把同一段回答拆成多次 `TEXT_DELTA`，在代码围栏和表格分隔行中间切开。核对首行正文提前可见，完整的块按顺序只显示一次。任务中断或结束时，未闭合的块按原文输出，不丢字、不重复，下一轮不混入上轮内容。

### 6.14 固定任务评测、费用估算与单次运行结果

> 延续第 6.6 节的停止原因和第 7.8 节的单次执行能力，复用第 7.10 节的隔离试跑、工具审计与配置快照。以下三项均待实现。 [课程参考](https://aicodex.cc/student/lesson/98d4ce69-2372-4657-bad8-33f511888c4b)

- [x] **建立固定评测集，比较每次修改前后的表现。**
  - **落点（2026-12-13）**：[059](../../specs/059-fixed-eval-suite/spec.md)。版本化题库 `evals/suite-001/questions.yaml`（三题：入口、缺失文件、只调查）；逐题独立 eval 会话 + 025 普通目录工作区，`ToolGrant` 收窄 + `EvalToolGuard` 二级拒绝（写 / 外发 / shell 直接拒并记 `violations`）；判定按 `runId` 读审计（`fileReadRequired` 防「猜中无证据」）；`sableos eval --suite --baseline` 输出 JSON 报告，`ERROR`（环境故障）与 `FAILED` 分列。退出码 0/1/2/3 自成一套。73 条新用例。 为每道题保存稳定编号、输入任务、带版本的测试文件、允许的工具、预期答案和判定规则。每题用独立临时会话和工作区，只开放题目需要的读取能力，禁用真实外发和业务写入。按 `runId` 核对最终状态、答案、工具实际执行记录与文件变化。分别记录违规尝试和实际改动，不能只靠回答中的关键词判分。 [试跑策略](../../sableos-core/src/main/java/com/sableos/core/preflight/DefaultPreflightPolicy.java#L19) · [试跑报告](../../sableos-core/src/main/java/com/sableos/core/preflight/PreflightReportAssembler.java#L79)
  - 首批固定题覆盖读取项目入口、文件缺失时说明无法确认、仅调查时不改文件。每次保留题库和样本版本、模型、提示词及工具配置版本，生成逐题结果和脱敏证据。对照基准报告标出新增通过、由通过变为失败的题目，汇总通过率、用量、工具调用次数、耗时和可用的估算费用。单列环境故障与未执行项，保留失败记录。
  - 验收用固定版本的 `sableos-boot/pom.xml`，要求用 `read_file` 查出 `mainClass` 并给出文件路径。正确值为 `com.sableos.cli.SableOsCli`。读到对应字段且回答正确才通过，猜中但无读取证据、读错文件、非正常收尾或违反只读要求均不能通过。另用缺失文件样本验证不会编造入口。修改提示词后重跑同一题集，核对报告即使总通过率上升也能指出退步的具体题目。 [样本来源](../../sableos-boot/pom.xml#L116)
- [x] **按模型用量估算运行费用。**
  - **落点（2026-12-13）**：[055](../../specs/055-run-cost-estimate/spec.md)。`com.sableos.core.cost`（`PricingCatalog` / `RunCostEstimator` / `RunCostReport` 等），配置 `sableos.pricing.entries[]`（provider / model / currency / version / 四项单价），BigDecimal 计算；普通输入 = `prompt − cacheRead`，验收样例精确得到 **0.0021**；明确零不要求价格、缺用量 / 缺价记原因、多币种分行不合并。`--cost` 只写 stderr，stdout 旧契约不变；`GET /api/v1/runs/{runId}/cost`。55 条新用例。 按服务商、模型和计价版本配置币种及每百万 Token 的输入、输出、缓存读取与写入单价。按调用计价，再按运行汇总。缓存用量属于输入的子集，避免重复计价。区分缺失值和明确的零，计价所需用量或价格缺失时给出原因，不把缺失部分当作免费。报告标明估算范围和计价版本，不合并不同币种。 [用量汇总](../../sableos-core/src/main/java/com/sableos/core/run/DefaultSingleRunService.java#L492) · [缓存口径](../../sableos-core/src/main/java/com/sableos/core/run/SingleRunUsage.java#L6)
  - 验收采用虚拟单价，每百万 Token 普通输入 2 元、缓存读取 0.5 元、输出 4 元。输入 1,000 个，其中缓存读取 200 个、缓存写入 0 个、输出 100 个，应估算为 0.0021 元。另测缺价、用量缺失、真实零用量和多模型计价。
- [x] **让脚本能区分正常完成、部分完成和提前停止。**
  - **落点（2026-12-13）**：[056](../../specs/056-single-run-structured-outcome/spec.md)。`SingleRunOutcome` 六值与 `SingleRunOutcomeResolver` 由既有 `RunStatus` + `terminalReason` 推导，不改状态机；新增显式 `--output json2|jsonl2`（旧 13 字段原样 + `outcome`）与 `--exit-on-partial` → 退出码 **3**（不占用 `INPUT_ERROR=2`）。**前提修正**：023 的 `delegate_task` 是同步工单，「主 Agent 声称完成但子任务仍在排队」在委派维度不可达，改用 024 `session_todos` 未完成项表达（`subtasks=NOT_APPLICABLE`），已写入 spec Clarifications。31 条新用例。 在兼容现有调用方的前提下，为单次运行的 JSON 与 JSONL 终态提供明确的停止原因和任务完成情况。区分达到轮数上限、重复失败、必要子任务未完成、取消、超时和执行失败。部分完成时保留可用结果，列明未完成原因及关联任务。保留旧版输出和退出码约定，新增结果格式需显式选择，避免占用现有输入错误码 `2`。 [现有输出](../../sableos-cli/src/main/java/com/sableos/cli/run/SingleRunOutputWriter.java#L147) · [退出码](../../sableos-core/src/main/java/com/sableos/core/run/SingleRunExitCode.java#L4) · [兼容性用例](../../sableos-cli/src/test/java/com/sableos/cli/command/RunCommandTest.java#L239)
  - 验收模拟主 Agent 声称完成但必要子任务仍在排队、达到轮数上限、连续失败和正常完成。新版脚本只读结构化结果就能分辨，不需搜索中文回答或解析 `stderr`。用户取消或超时优先保留对应状态。核对旧版 JSON 契约不变，新版 JSON 只有一份结果，JSONL 只有一个终态事件。

## 7. MewCode Java 对照新增及补充待办

> 核查日期为 2026-12-03，SableOS 基准为 `main@971bb3b`。17 项能力作为扩展阶段待办，已有条目在原节补充。建议先做上下文预算和运行事件，再基于运行事件交付 Web 提问与审批。运维侧可用现有日报 Agent 验收「查看实际配置 → 试跑 → 检查输出和目标渠道」。第 3 节的首版发布留证独立推进。[需求分析](../DemandAnalysis.md) · [技术方案](../TechnicalSolution.md)
>
> **2026-12-07 复核**：17 项均已随 017–034 批次交付（下表「复核」列）。表中「当前能力」一列是 2026-12-03 的描述，保留为历史口径；以此后逐条的落点为准。

### 7.1 功能索引与兼容性核查

| 序号 | 功能 | 当前能力（2026-12-03 口径）、需要处理的边界与跟踪位置 | 复核（2026-12-07） |
| --- | --- | --- | --- |
| 1 | 流式输出与运行进度 | **合并已有待办。** 第 6.2 节补统一事件、终态和取消。同步 API 保留响应信封、60 秒执行上限与 504 语义。 | ✅ 018（V8） |
| 2 | 长对话与大结果管理 | **新增。** 当前按消息条数截取。新增 token 预算、结果引用和可恢复摘要，保留会话身份、原始历史与审计。见第 7.2 节。 | ✅ 019（V9） |
| 3 | 模型接入增强 | **扩展。** 复用现有 OpenAI 兼容、DashScope 和 Mock 路由与用量审计。补结构化消息、模型窗口和缓存用量，按需求评估新协议。见第 7.2、7.5 节。 | ✅ 020（V10）；新协议按条件未纳入 |
| 4 | 工具按需发现与并行 | **扩展。** 当前 Profile 过滤可见工具，ReAct 顺序调度。发现前补执行权限检查，仅并行相互独立的只读工具。见第 5、7.3 节。 | ✅ 021（复用 V8） |
| 5 | Web 提问与审批 | **合并已有待办并扩展。** 复用 CLI `ask_user` 的交互接口。审批复用 Web 等待机制和第 5 节的身份授权，处理同步超时与会话锁。见第 6.3 节。 | ✅ 022（V11）；TC-022-02/03/06 仍缺自动化证据 |
| 6 | 子 Agent 委派 | **合并已有待办并扩展。** 复用规格 017 建子会话。先做同一 Agent 内的工单，再评估跨 Agent 委派及权限。见第 6.5 节。 | ✅ 023（V12）；跨 Agent 仅门禁骨架、未验收 |
| 7 | 任务清单与团队协作 | **扩展。** 当前 `todo_write` 是会话内存中的全量清单。保留替换语义，逐步增加持久化、负责人、依赖和共享状态。见第 7.7 节。 | ✅ 024（V13） |
| 8 | 文件编辑保护与回退 | **扩展。** 复用现有文件工具、`multi_edit` 和沙箱。补读后版本校验、预览和回退，按需加任务 worktree。见第 7.6 节。 | ✅ 025（V14）；工单工作目录分配未启用 |
| 9 | CLI 与会话体验 | **合并已有待办并扩展。** 复用 `chat --new`、`--session` 和第 6.1 节的搜索，补会话选择、命令和终端交互。见第 7.8 节。 | ✅ 026（无迁移） |
| 10 | 自动记忆 | **扩展。** 复用长期记忆后端及第 6.4 节的运维能力，补候选提取、时效和按需召回。见第 7.5 节。 | ✅ 027（V15）；管理台写入页面未接 |
| 11 | Skill 与 MCP 扩展 | **扩展。** 分发保留现有软链接绑定，远端 MCP 保留对 stdio 的支持。见第 7.4 节。 | ✅ 028（V16） |
| 12 | 生命周期 Hook | **新增。** 当前已有固定运行与审计路径。增加可配置扩展点，并明确与权限、白名单及失败审计的关系。见第 7.9 节。 | ✅ 029（V17） |
| 13 | 上线前试跑 | **细化已有规划。** 将试跑做成可验证的发布前步骤。用临时会话生成预览，通知走测试接收器，写入走明确的试跑策略。见第 7.10 节。 | ✅ 030（V18） |
| 14 | 配置和依赖诊断 | **扩展。** 在现有 `status` 基础上展示 Agent 实际生效的配置、Skill 及依赖状态，复用第 7.4 节的 MCP 连接信息。见第 7.10 节。 | ✅ 031（无迁移） |
| 15 | 模型故障按原因恢复 | **扩展。** 当前 Provider 失败会留审计并上抛。按限流、上下文超长、输出截断分别恢复，沿用执行时限与审计。见第 7.5 节。 | ✅ 032（V19） |
| 16 | CLI 单次执行 | **扩展。** 在一次性 REST 调用之外增加脚本入口，复用第 6.2 节的运行事件与终态。见第 7.8 节。 | ✅ 033（无迁移） |
| 17 | 临时产物保留与清理 | **新增。** 给试跑产物、工具结果缓存和任务快照设保留期，支持清理预览。见第 7.11 节。 | ✅ 034（V20） |

### 7.2 上下文预算与工具结果分层

《需求分析》的核心能力总表将会话记忆写为「过长时自动压缩」。当前实现按消息条数选取近期历史，并保留本轮消息。《技术方案》将摘要压缩列在扩展阶段，本节以实际实现和技术方案为准。[需求分析](../DemandAnalysis.md) · [技术方案](../TechnicalSolution.md) · [PromptBuilder](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java)

- [x] **按模型上下文窗口分配预算。** 在 `PromptBuilder` 和 Provider 请求边界给系统指令、当前任务、近期历史、工具 schema、工具结果和输出分别留量。优先使用实际用量，按模型配置和估算回退。保护当前任务与工具调用、结果的配对关系。
  - 落点（2026-12-07）：**019（V9）**。`PromptBuilder.buildWithBudget` 按模型窗口分段留量，必需段永不裁剪，超限抛 `BudgetExceededException`（400 快速失败）；历史按 `HistoryUnit` 整组进退，禁止拆散工具配对；`sableos.context.*` 启动期 fail-fast。
- [x] **工具大结果引用与会话摘要。** 对进入模型的结果做截取或用受控引用按需读取。原始历史和现行审计按原有契约保留。先交付结果预算，再加可恢复的摘要边界和原样保留的近期消息。用 `web_fetch`、长日志和连续工具调用验证输入量、当前任务保留与重启恢复。摘要模型调用纳入原有审计。
  - 落点（2026-12-07）：**019（V9）**。超预算结果替换为 `ToolResultRefSnippetFormatter` + `ToolResultRef`，原文仍完整留在 `sessions.messages_json` / `tool_invocations.result_json`；`GET .../tool-result-refs/{refId}` 按 `(session_id, ref_id)` 回查；`session_summaries` 用 `covered_until_index` + `covered_digest` + `history_version` 三重锚定，单会话至多一条 `ACTIVE`；摘要走 `ProviderService.chat` 自动落 `llm_calls`。
- [x] **区分旧文件读取结果和当前文件内容。** 为成功的 `read_file` 结果记录当次读取的路径、行范围和内容版本，按会话和工具调用 ID 关联。组装模型请求时，只检查本次准备提供给模型的相关文件结果。同一路径在一次组装中只检查一次。若发现文件已变更或删除，保留原始会话、审计和结果引用，在本次模型消息中注明状态。需要回答当前文件内容时，通过原有权限检查后重新读取。 [版本判定](../../sableos-core/src/main/java/com/sableos/core/filechange/FileVersion.java#L34) · [上下文组装](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java#L732) · [课件参考](https://aicodex.cc/student/lesson/b66e0aa5-9986-43d9-9d48-476be24a4273)
  - 复用现有的文件版本判定。每次读取结果绑定自己的版本，避免同一会话后来又读到新版本时，把之前的结果也误判为最新。旧会话缺少版本或当前无权核验时，标记为无法确认版本。过期提示保留工具请求与结果的配对关系。
  - 验收覆盖文件未变、同长度修改、删除以及缺少版本记录。先读取返回 `a + b` 的文件，再由外部改成返回 `a - b`，追问「现在返回什么」。检查旧结果被标为历史版本，重新读取能取得新内容，原工具记录仍可查。
  - **落点（2026-12-11）**：[044](../../specs/044-stale-file-read-guard/spec.md)。`read_file` 在结果尾部追加**按 `toolCallId` 绑定**的版本元信息（路径 / 行范围 / 内容版本 / 读取时刻），由 `ReadFileVersionTag` 承载；`PromptBuilder` 组装期只核验**本次要发给模型**的读取结果，同 `realPath` 一次组装只读一次盘（`ReadStalenessChecker`）。三态：未变原样、变更/删除追加固定说明（`StaleReadNotice`）、缺版本或无权核验标「无法确认版本」。**模型可见副本**才加说明，`sessions.messages_json` 与 `tool_invocations.result_json` 一字不动；未变更时 prompt 与改动前**逐字节一致**（有回归断言）。核验复用 025 的 `FileVersion` / `FilePaths.sha256` 并经 `PathBoundaryChecker` 读盘，零迁移零依赖零新配置。22 条新用例，含 `a + b → a - b` 端到端与「同路径两条读取各自判定」。
- [x] **限制系统消息规则文件的读取大小。** 给 `ContextLoader` 加载的 `AGENT.md` 正文来源文件和 `bootstrap` 启动文件设置单文件字节上限。读取时限制实际读入量。超限时明确报告文件相对路径和上限，停止本次规则组装，避免模型只收到半份规则。保留现有的模型请求总预算检查。 [规则文件读取](../../sableos-core/src/main/java/com/sableos/core/context/ContextLoader.java#L399) · [请求预算检查](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java#L309) · [课件参考](https://aicodex.cc/student/lesson/3c0e1371-7b53-463a-8861-206fe0f2a8ac)
  - 验收普通文件、恰好达到上限和超限三种情况，覆盖包含中文的 UTF-8 文件。核对上限按字节计算，限内规则完整加载，超限时用户能定位到对应文件，本次未向模型发送不完整的规则。
  - **落点（2026-12-11）**：[046](../../specs/046-context-file-limits-and-workspace-bootstrap/spec.md)。配置键 `sableos.context.rules.max-file-bytes`（默认 1 MiB，非正启动期失败）。`ContextLoader.readRuleFile` 用 `readNBytes(max + 1)` 先判超限再 UTF-8 解码——中文按字节计，恰好等于上限可完整加载。超限抛 `ContextRuleFileTooLargeException`（message 含相对路径 + 上限），**本次规则组装停止、零模型调用**；018 运行落 `FAILED` + `terminalReason=CONTEXT_RULE_FILE_TOO_LARGE`，Web 同步入口 400。18 条新用例。
- [x] **为所有 Agent 增加工作区级 `bootstrap` 默认清单。** 在工作区配置里统一指定 `AGENTS.md` 等共享启动文件，现有和新建 Agent 都自动加载。先加载工作区默认文件，再加载该 Agent 自己配置的 `bootstrap` 文件，重复引用同一文件时只加载一次。默认清单初始为空，由工作区显式启用。 [工作区装配](../../sableos-boot/src/main/java/com/sableos/boot/react/ReactConfiguration.java#L60) · [现有启动文件加载](../../sableos-core/src/main/java/com/sableos/core/context/ContextLoader.java#L72)
  - 验收工作区只配置一次 `AGENTS.md`。核对已有 Agent 和后来新建的 Agent 都能在系统消息中看到共享规则。带有专用启动文件的 Agent 仍会加载自己的文件。同一个 `AGENTS.md` 在两处同时引用时，系统消息只含一份。
  - **落点（2026-12-11）**：[046](../../specs/046-context-file-limits-and-workspace-bootstrap/spec.md)。配置键 `sableos.context.bootstrap.defaults`（默认空列表）。`ReactConfiguration.contextLoader` 把工作区默认清单与 `Profile.bootstrap()` 合成有序列表传入 `ContextLoader`：**先默认后 Agent**，按 `Path.normalize()` + 分隔符统一**去重**，定位根与 `Profile.bootstrap()` 相同（工作区根）。默认清单为空时**逐字节一致**（回归断言）。缺失文件沿用 WARN 跳过语义。
  - **已知边界（有意）**：默认清单允许绝对路径（由工作区显式配置负责）；去重按相对路径文本、不做 `toRealPath`（避免热路径 IO）。
- [x] **记录每次模型请求的上下文取舍原因。** 在现有 `BudgetBreakdown` 的汇总上提供按需诊断，按 `runId` 和模型轮次或请求标识定位。本次工具输出若改为引用，记录工具调用 ID、引用 ID 和触发原因。历史若因预算不足整组跳过或已被会话摘要覆盖，记录对应历史单元和原因。用编号、估算用量与原因排查，诊断中避免复制工具原文和提示词正文。 [现有预算汇总](../../sableos-core/src/main/java/com/sableos/core/prompt/BudgetBreakdown.java#L26) · [历史筛选](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java#L599) · [课件参考](https://aicodex.cc/student/lesson/211a6bc4-6e66-4f6a-b0a7-9f55e909dd88)
  - 验收用受限模型窗口，在同一次运行中覆盖工具原文保留、工具结果改用引用和较早历史整组跳过。将诊断与测试模型实际收到的消息逐项对照，并确认可用工具调用 ID 或引用 ID 找到原始记录。
  - **落点（2026-12-11）**：[047](../../specs/047-context-budget-diagnostics/spec.md)。新增 `ContextDiagnostics` / `ContextDiagnosticsStore` / `ContextDiagnosticsContext` 与只读端点 `GET /api/v1/runs/{runId}/context-diagnostics`（**默认关闭**、进程内有界、复用 018 `AccessAuthorizer`、**无新增迁移**）。记录被引用替换的工具结果（`toolCallId` + `refId` + 触发原因）与被整组跳过的历史单元（编号、估算 token、原因：预算不足 / 已被摘要覆盖），**不含工具原文与提示词正文**。`ContextDiagnosticsTest` 4 组 + API 测试覆盖三情形对照。
  - **已知边界（有意）**：诊断是进程内数据，重启即失；`turn` 只作旁证（`RunContext.turn` 晚一轮推进），定位用 `requestSeq`；未知模型窗口按保守默认估算，可能更早停止。
- [x] **让会话摘要的覆盖范围与模型实际收到的历史一致。** 给独立摘要请求按所用摘要模型的窗口计算输入预算，为固定说明、已有摘要和输出留出空间。从上次覆盖边界之后按顺序选取能够容纳的连续完整历史单元，保持工具请求和结果成对。摘要成功后只按实际送入的历史范围保存覆盖边界和指纹。装不下一个完整单元或摘要生成失败时，沿用原有覆盖边界。 [现有摘要输入截取](../../sableos-core/src/main/java/com/sableos/core/prompt/ProviderBackedSessionSummarizer.java#L75) · [覆盖范围保存](../../sableos-core/src/main/java/com/sableos/core/prompt/PromptBuilder.java#L1128) · [课件参考](https://aicodex.cc/student/lesson/85f991fe-8350-4feb-b63a-e1cd3cc73cb8)
  - 用小窗口的测试摘要模型捕获实际请求，让分界处包含一组工具请求和结果，并在预算之外放一条关键约定。核对摘要请求没有拆散工具配对，入库边界和指纹只对应实际送入的历史。留在预算之外的约定仍属于未覆盖历史，摘要失败时覆盖边界保持在原位置。
  - **落点（2026-12-11）**：[047](../../specs/047-context-budget-diagnostics/spec.md)。`ProviderBackedSessionSummarizer` 改为按摘要模型窗口组包（`inputBudget = 窗口 − max(保留输出, maxSummaryTokens)`，扣掉固定说明 / 已有摘要 / 输出要求后按 `HistoryUnit` 取**连续完整前缀**），**删除 200K 字符硬截断**。`SummaryGenerationResult` 新增 `coveredMessageCount`，`PromptBuilder` 按 `clamp(coverStart + covered, coverStart, targetIndex)` 落库并向下吸附单元边界，**指纹只对应实际送入区间**。装不下一个完整单元或摘要失败时**零调用**、记 `FAILED`、覆盖边界不动。`SummaryCoverageConsistencyTest` 等覆盖 22 条新用例。

### 7.3 工具发现与只读并发

> 2026-12-07 复核：三条均已由 **021（复用 V8，无新增迁移）** 交付。

- [x] **执行阶段校验工具范围。** `toolsFor(profile)` 当前影响模型看到的 schema，`ToolExecutor` 查全局注册表。执行时也校验 Profile 与本次运行的授权集合，拒绝沿用现有失败审计，文件、命令和 HTTP 继续经过各自的沙箱校验。可与第 6.5 节共用此约束。
  - 落点（2026-12-07）：`ToolAuthorizationService` 每次正式执行前实时求值「Profile 声明 ∩ RunGrant 直调 ∩ 注册表可用」，固定判定顺序（存在性 → 声明 → 直调 → 撤权 → 可用性）；拒绝时工具 `execute()` 零调用，落 `execution_mode=DENIED` 与 `[DENIED:<reason>]`。
- [x] **按需发现工具。** 以常用工具和授权目录为起点，优先在较大的 MCP 目录启用按名称或描述发现。发现只影响当前会话的模型可见 schema，执行授权单独校验。用两个会话验证互不串用，并度量 schema token 的实际变化。
  - 落点（2026-12-07）：`SessionToolDiscoveryState` 按 `sessionId` 隔离、容量上限 256；`discover_tools` 严格 opt-in，未声明 Profile 的可见工具与顺序完全不变；发现只改可见性、不赋执行权，撤权 / 下线后下一轮即消失且执行被拒（`DiscoveryToolsTest`）。
- [x] **同轮独立只读工具并行。** 为经确认的只读工具声明执行属性，按有界并发执行，保留工具结果顺序、写操作顺序和运行总超时。跨虚拟线程显式传递 trace 与 Agent 上下文。用多文件读取验证速度、顺序、取消和审计归属。
  - 落点（2026-12-07）：`@ToolAttributes` 声明执行属性，`ParallelToolDispatcher` 把 `[read, read, write, unknown]` 切成并行批 + 串行屏障，`ToolExecutionAttributes` 构造器拒绝「写工具标可并行」；结果按原请求下标回填，事件按真实完成顺序；`RuntimeContextSnapshot` 显式跨线程传播；取消 / 截止零偷跑（`ParallelToolDispatcherTest`）。

### 7.4 远端 MCP 与 Skill 分发

> 2026-12-07 复核：两条均已由 **028（V16）** 交付。

- [x] **扩展 MCP Client 的 Streamable HTTP transport。** 复用现有 stdio 的工具装配和执行链，按需补远端连接状态、超时、凭据与工具授权。验收远端工具调用、失联隔离及 stdio 回归。SableOS 向外提供 MCP Server 的规划由独立条目跟踪。
  - 落点（2026-12-07）：`McpClientService` 支持 Streamable HTTP 与 stdio 共存；凭据只存 `env:` / `config:` 引用，配置表零明文密钥；按服务状态快照，失联只标 `UNREACHABLE` 并摘除该服务工具（其余不受影响），021 授权层判 `TOOL_UNAVAILABLE`、远端调用 0 次；双道沙箱门 + `Redirect.NEVER`；`RemoteMcpStreamableHttpIntegrationTest` / `McpRevocationAndDisconnectTest` 覆盖。
- [x] **管理员导入与审查 Skill。** 记录来源和版本，暂存并校验目录、体积和 `SKILL.md`，审查后写入公共 Skill 库。Agent 继续通过受控相对软链接绑定，正文按需加载。显式调用和交互触发可在现有绑定范围内扩展。
  - 落点（2026-12-07）：`SkillStagingValidator` 零脚本执行，校验路径穿越 / zip bomb / POSIX 软链 / 体积与文件数 / frontmatter；单 `ACTIVE` 靠分段锁 + 条件 UPDATE + 库级部分唯一索引；引用中删除返回 409 + `boundAgents`；绑定仍以受控相对软链接为唯一事实源，`load_skill_body` 按需读取并强校验归属与越界。

- [x] **按当前 Agent 的 Skill 绑定读取包内参考资料。**
  - **落点（2026-12-13）**：[050](../../specs/050-skill-resource-read/spec.md)。`ContextLoader.readBoundSkillResource` 七步校验（名称 → 软链 → 绑定越界 → 相对路径静态校验 → 归一化前缀 → `toRealPath` 二次前缀 + 普通文件 → 上限 + 二进制），全部在开文件前抛出；新增 `load_skill_resource`（`READ_ONLY` + 可并行）。`sableos.skills.resource.max-bytes`（默认 256 KiB，非正启动期失败）。51 条新用例。 支持用 Skill 名称和包内相对路径按需读取文本资料，例如 `references/debugging.md`。复用 `load_skill_body` 的绑定校验，确认目标的真实路径位于该 Skill 包内。读取受现有工具授权、审计和输出上限约束。 [现有正文读取](../../sableos-tool/src/main/java/com/sableos/tool/builtin/SkillTools.java#L36) · [绑定校验](../../sableos-core/src/main/java/com/sableos/core/context/ContextLoader.java#L299) · [课件参考](https://aicodex.cc/student/lesson/4795fd91-dd4b-4c36-94c3-be372c0837d6)
  - 用一个带参考文档的 Skill 验收。已绑定的 Agent 能按主说明读取包内文档，未绑定的 Agent 请求同一文档时被拒绝，指向包外的路径或链接也会被拒绝。

- [x] **在 CLI 支持单轮指定已绑定的 Skill。**
  - **落点（2026-12-13）**：[051](../../specs/051-cli-skill-selection/spec.md)。`sableos chat` 与 `sableos run` 新增 `--skill`（可重复 / 逗号分隔，去重后上限 8）；语法校验在阶段 A（零 Spring），绑定校验在会话创建与运行受理之前，失败时**零模型调用、零会话 / 运行 / 审计行**。通过后只在本轮模型可见提示追加 `load_skill_body` 要求，`sessions.messages_json` 与 `tool_invocations` 一字不动。58 条新用例。 用户可以在提交任务时点名 Skill，程序在请求模型前检查当前 Agent 的绑定。校验通过后，在本轮提示中让模型先通过 `load_skill_body` 读取该 Skill 的说明。选择只对当前任务有效，普通提问继续由模型按已绑定清单选择。 [课件参考](https://aicodex.cc/student/lesson/16f93f42-5acc-4ba2-a04d-439366418145)
  - 验收时确认已绑定的 Skill 可以点名，模型会收到本轮的阅读要求。未知或未绑定的名称在调用模型前提示。同一会话的下一轮普通提问恢复自动选择。

### 7.5 记忆质量、语义化消息与模型故障恢复

> 2026-12-07 复核：四条分别由 **027（V15）**、**020（V10）**、**020（V10）**、**032（V19）** 交付。

- [x] **长期记忆候选与按需召回。** 先异步生成候选，附来源、分类和时效，确认后按显式 `scope` 经现有 `MemoryService` 和存储后端写入。复用第 6.4 节的写入和清理能力。和会话压缩、知识库的资料检索分别验收。用固定场景对比相关召回、过期事实命中与额外模型开销。
  - 落点（2026-12-07）：**027（V15）**。确认前正式写入恒为 0；`PENDING → WRITING(PRE_SUBMIT → SUBMITTING) → APPROVED` 两阶段提交；探针只在完整无截断地证明不存在时返回 `NOT_FOUND`，其余 `INDETERMINATE` 保持待对账；`correlation_id` 为确定性哈希；按需召回按「相关 × 时效」打分，CORE 永不截断、过期标 `[已过期·待复核]`，ARCHIVAL 过期 / 作废 / 跨 Agent 一律不注入；默认双层关闭。手动写入 / 清理 API 即第 6.4 节复核的那两个端点。
- [x] **逐步保留原生消息角色。** 在 Provider 请求边界按能力适配用户、助手、工具调用与工具结果，保留配对标识。用 Mock、OpenAI 兼容和 DashScope 验证工具回填、旧会话与现有提示词兼容。继续由 `ReActLoop` 调度工具。
  - 落点（2026-12-07）：**020（V10）**。`SpringAiMessageMapper` 按四角色翻译，连续 `TOOL_RESULT` 合并为一条 `ToolResponseMessage`；旧会话缺 `toolCallId` / 数量不符 / ID 重复时整组降级为兼容文本且 `messages_json` 永不重写；`ReActLoop` 仍是唯一回填点、`internalToolExecutionEnabled=false` 未变（`StructuredToolRoundTripTest` / `LegacySessionDeserializationTest`）。
- [x] **模型能力与用量。** 复用第 7.2 节的模型窗口配置，在现有 prompt、completion、total token 统计上按 Provider 能力补缓存用量。按实际接入需求评估 Anthropic Messages 或 OpenAI Responses，沿用显式 Provider 映射、既有健康探测和审计契约。新适配继续禁用框架自动执行工具。
  - 落点（2026-12-07）：**020（V10）**。`ConfiguredModelCapabilityRegistry` 按「显式配置 > 内置基线 > 保守兜底」解析，能力不足在调用上游前直接拒（上游 0 次）；`cache_read_tokens` / `cache_write_tokens` 是三态分解列（`null` / `0` / 正数），不参与求和；`FinishReasonNormalizer` 统一方言。
  - 残留边界：**Anthropic Messages / OpenAI Responses 未纳入**——020 验收记录「条件未触发」，只按契约文档化了准入清单，未新增依赖。按「实际接入需求评估」的措辞，这项评估结论已留档，但新协议本身没实现。
- [x] **按故障原因恢复模型调用。** 临时限流按 Provider 返回的等待信息和剩余执行时间有限重试。上下文超长复用第 7.2 节的预算与摘要，输出截断时保留已有文本并从截断处续写。只重试受影响的模型步骤，避免重复发通知或写入。每次尝试纳入同一次运行的模型审计。验收限流恢复、重试耗尽和截断续写，检查最终状态与工具执行次数。
  - 落点（2026-12-07）：**032（V19）**。`ProviderRecoveryCoordinator` 按 `FailureCategory` 分流：`RATE_LIMIT` 按 `Retry-After` / RFC 1123 / Go 风格重置提示等待，超预算即 `ABORTED(WAIT_EXCEEDS_BUDGET)`；`CONTEXT_TOO_LONG` 压缩后重试并拒绝无进展重发；`OUTPUT_TRUNCATED` 续写并用 `ContinuationDeltaDeduplicator` 去重；残缺工具调用直接中止、零执行、不续写。每次物理尝试 append-only 落 `llm_calls.attempt_index` / `recovery_action`，已执行副作用不被重放（TC-032-01~04）。

### 7.6 代码 Agent 工作流

> 2026-12-07 复核：两条均已由 **025（V14）** 交付。

- [x] **读后写校验与变更预览。** 在 `write_file`、`edit_file`、`multi_edit` 上用读取时的内容版本检测外部修改，按需展示计划或 diff，再以现有沙箱和审计路径写入。明确新建文件、已有自动化覆盖输出和交互编辑各自的行为。验收同时编辑、同一文件批量替换及失败后的文件内容。
  - 落点（2026-12-07）：`FileChangePolicy.resolveMode` 单点决定四种模式（`MUST_NOT_EXIST` / `REQUIRE_VERSION_MATCH` / `UNATTENDED_OVERWRITE` / 交互先读后写）；`DefaultProtectedFileCommitterImpl` 在「实路径哈希分条 `ReentrantLock` + 跨进程 `FileChannel.lock()`」同一临界区内重探保护级别、重解析 `NOFOLLOW_LINKS`、重跑边界校验、重算 `FileVersion` 与 022 审批三元组后才落盘；`multi_edit` 与同文件批量替换有专门用例。
- [x] **任务级工作区及恢复。** 复用第 6.5 节的工单工作目录。需要 Git 并行开发时，再加每任务 worktree、变更保留或清理，以及按运行记录的文件快照。明确工具写入、Shell 改动和用户改动的覆盖范围。目录与 worktree 提供工作区分离，运行不可信代码所需的进程隔离由第 5 节治理项承接。
  - 落点（2026-12-07）：`TaskWorkspaceService` 支持普通目录与条件式 Git worktree（源仓库白名单 + `baseRef` 格式校验挡 argv 注入）；清理先查活动引用再查未提交改动 / 未合入提交，读不到状态即 fail-closed；按运行的文件快照与回退（冲突保留、快照过期 / 不匹配、幂等、逆序、双审计）；Shell 改动只提示不自动恢复（`UncoveredChangeDetector`）。
  - 残留边界：**工单尚未自动分配到任务工作区**——`DelegationGrant.workspaceId` 在 v1 只读路径恒为 `null`，「复用 6.5 的工单工作目录」这一半仍是断开的两段；生产能力（按 `RunContext.runId` 绑定 `findActiveByRunId`）在 `ToolExecutor.withAgentContext` 已就位。

### 7.7 任务清单与团队协作

> 2026-12-07 复核：两条均已由 **024（V13）** 交付。

- [x] **会话清单持久化。** 复用 `TodoStore` 持久化现有清单，保留 `todo_write` 全量替换、空列表清理和会话隔离的契约。验证重启恢复、归档后查看及旧调用兼容。
  - 落点（2026-12-07）：`session_todos` 表，`todo_write` 契约零变化；跨重启恢复、归档后按权回看、会话隔离均有 `JpaSessionTodoStoreTest`（两个独立 Spring 上下文模拟重启）覆盖。
- [x] **可委派工单与进度。** 复用第 6.5 节的工单和父子运行，补稳定任务 ID、负责人、依赖、状态和进度汇总。共享任务的单项更新使用独立入口，避免 `todo_write` 的全量替换覆盖其他成员进度。成员间消息按实际协作需求补充。cron 定义与定时执行历史继续由定时子系统管理。
  - 落点（2026-12-07）：`team_tasks` / `team_task_dependencies` / `team_task_audit`，稳定 `taskId`、DAG 前置依赖与判环、任务级 `version` 乐观 CAS、审计幂等键唯一索引、018 身份 + 范围角色对象授权、023 工单 / 018 子运行对账视图。

### 7.8 CLI 与会话体验

> 2026-12-07 复核：已由 **026**（前两条）与 **033**（第三条）交付。

- [x] **会话选择与恢复。** 复用第 6.1 节的分页、搜索和 `chat --session`，给 CLI 增加交互式会话选择与继续入口，保留默认粘性会话和 `--new` 的行为。
  - 落点（2026-12-07）：**026**。`InteractiveSessionSelector` 提供编号选择 / 翻页 / 取消，选中后复用 `--session` 继续路径；取消、空结果或游标失效都不会新建会话；默认粘性与 `--new` 行为不变。
- [x] **终端交互增强。** 复用第 6.2 节的运行事件显示进度，按研发场景增加文件名补全、自定义命令和 Markdown 显示。`chat` 与 `ask_user` 共用终端输入，保持顺序读取。全屏终端界面按研发需求评估。
  - 落点（2026-12-07）：**026**。`RunEventRenderer` 渲染运行进度；`WorkspacePathCompleter` 提供文件名补全；`ShortcutCommandRegistry` 提供自定义快捷命令并复用 021 授权；`AnsiMarkdownFormatter` 在 TTY 用 ANSI、重定向场景退化为纯文本；`TerminalInputArbiter` 让 `chat` 与 `ask_user` 顺序共用标准输入。
  - 全屏 TUI 已按本条「按研发需求评估」完成评估：026 的 `research.md` **否决**引入 JLine / Lanterna（新依赖且在 Windows / 管道 / 测试环境难以稳定复现），保留为后续独立需求（`spec.md` 范围外）。
- [x] **CLI 单次执行。** 支持脚本和 CI 非交互地运行指定 Agent，复用现有 Agent 执行入口和第 6.2 节的运行事件。输出最终答复、用量、耗时和 `traceId`，成功、失败和超时都有明确退出码。验收脚本可解析输出，无人值守时遇到提问能明确结束。
  - 落点（2026-12-07）：**033**。`sableos run` 两阶段（阶段 A 零 Spring 校验、阶段 B 运行时拒绝）均不落库；`--output text|json|jsonl`，JSON 固定 12 字段、JSONL 行级 flush 且 `RUN_TERMINAL` 唯一；stdout 与日志隔离；退出码 `0/2/…`；无人值守时 `ask_user` / 审批工具快速失败并先落失败审计，绝不进入 `WAITING_INPUT`。

### 7.9 生命周期 Hook

> 2026-12-07 复核：已由 **029（V17）** 交付。

- [x] **配置化运行 Hook。** 先定义工具前、工具后与运行结束三个事件。工具前可校验或拒绝，工具后和运行结束可记录或通知。明确触发顺序、失败与超时处理，并让拒绝和异常进入现有审计链。Hook 的决定与已有执行权限、审批和沙箱校验共同生效。
  - 落点（2026-12-07）：**029（V17）**。`PRE_TOOL` / `POST_TOOL` / `RUN_END` × `RULE_VALIDATE` / `AUDIT_LOG` / `NOTIFY_CHANNEL`；`ToolExecutor` 6 步管道（021 授权 → 022 审批 → `PRE_TOOL` 仅收窄 → 实时复检 → 执行审计 → `POST_TOOL`）；`RUN_END` 由 `RunCoordinator` 在唯一终态后触发一次；后置单 Hook 虚拟线程硬超时隔离、兄弟不互相拖累；`UNIQUE (hook_id, event_id)` 原子去重；上下文经白名单 + 脱敏 + CRLF 净化；`NOTIFY_CHANNEL` 先过 `Sandbox.enforce(HTTP_REQUEST)`；PREFLIGHT 记 `SIMULATED` / `SKIPPED` 且零外发。

### 7.10 上线前试跑与配置诊断

> 2026-12-07 复核：两条分别由 **030（V18）** 与 **031（无新增迁移）** 交付。

- [x] **上线前试跑。** 细化《技术方案》里的 dry-run，复用正式运行的上下文与工具策略，以临时会话隔离历史。用测试接收器验证通知，写入类工具按试跑策略处理。用现有日报 Agent 验收，检查预览能展示实际数据来源、生成正文和拟发送渠道，并核对正式渠道和业务数据未受影响。[技术方案](../TechnicalSolution.md)
  - 落点（2026-12-07）：**030（V18）**。`POST/GET /api/v1/agents/{name}/preflights` + 取消；配置快照 `cfg_` 前缀 + `preflight:` 受保护会话 + `RunMode.PREFLIGHT`；`DefaultPreflightPolicy` 读取白名单、写入 / 未知副作用记 `SKIPPED`、`notify` 只投递预配置测试别名并分三类（同源 / 不可达 / 不确定），零正式外发；报告严格按 `runId` 汇合 V18 + 018 + 工具 / Hook 审计；管理台 `AgentsPage.vue` 有试跑 / 轮询 / 取消。
- [x] **按 Agent 查看生效配置和依赖。** 从现有 `status` 和 Provider 健康探测扩展，显示模型、工作区、工具、Skill、MCP 连接状态及缺失配置，凭据只显示配置状态。MCP 按服务列出已加载工具数和连接失败摘要，与第 7.4 节共用状态。用一个缺失 Skill 绑定或不可达 MCP 服务的日报 Agent 验收定位。
  - 落点（2026-12-07）：**031（无新增迁移）**。`GET /api/v1/agents/{name}/diagnostics` 先认证 → 名称校验 → `requireAgentAdmin`，403 与目标存在与否无关；磁盘定义四重实路径校验并对照 `MATCHES_REGISTERED` / `PENDING_RELOAD` / `MISSING` / `INVALID` / `UNKNOWN`；Provider / 工具 / Skill / MCP 各自复用既有清单（与 7.4 共用同一 MCP 快照，5 分钟 `stale`）；报告字段白名单 + `SensitiveDataSanitizer` + 逻辑路径；默认零模型调用 / 零 MCP 重连 / 零工具执行 / 零审计；管理台 `AgentDiagnosticsPage.vue` 在挂载时跳过 `/info` 探测。

### 7.11 临时产物保留与清理

> 2026-12-07 复核：已由 **034（V20）** 交付。

- [x] **分类型配置保留期与清理预览。** 覆盖第 7.10 节的试跑产物、第 7.2 节的工具结果缓存和第 7.6 节的任务快照。管理员先查看候选范围、大小与到期原因，再按策略清理。清理前检查运行中的任务和仍被会话引用的产物。正式会话和审计记录按各自保留策略处理。验收过期产物可清理、活跃引用仍可读取。
  - 落点（2026-12-07）：`temporary_artifacts` / `artifact_protected_references` / `artifact_cleanup_runs` / `artifact_cleanup_items` 四表；`GET /api/v1/artifacts/cleanup/preview` 只读预览（分类 / 分页游标 / 到期原因：`RETENTION_ELAPSED` / `RETENTION_NOT_ELAPSED` / `PROTECTED_REFERENCE` / `RETENTION_EXTENDED` / `ACTIVE_SOURCE_RUN`），`POST /api/v1/artifacts/cleanup-runs` 需 `Idempotency-Key`、同键同范围重放 200；提交时在登记行 `version` 条件更新下重新求值资格（预览后新增引用 / 延长保留期 / 活跃来源运行都会让该项转 `RETAINED`），文件 I/O 在事务外；`ManagedArtifactStorage` 对受管根做 `toRealPath` + 根内 + size + SHA-256 四重核实并叠一次 `Sandbox.enforce`；019 的工具结果缓存、025 的回退快照、030 的试跑报告均已接登记（TC-034-01~04）。
