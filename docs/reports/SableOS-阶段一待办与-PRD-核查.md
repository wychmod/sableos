# SableOS 阶段一待办与 PRD 核查

> 核查日期为 2026-12-01，源码基准为 `main@bbafc63` 与第 31 节实施工作区。逐份核对 `docs/class/` 根目录的 31 份资料（12 份 PPTX、19 份 Markdown），并以当前源码、Spec-Kit 任务、历史验收记录和本次实测为依据。课件配图属于资料附件。

## 1. 当前结论

**第 31 节三个业务 Agent 已实现并实跑。** 发布材料随本提交齐备，课程标签记为 `v0.1.0`，Maven 版本仍是 `0.1.0-SNAPSHOT`。正式渠道连续两个自然日收件，以及另一台干净机器的 30 分钟部署，没有留证。

| 核查项 | 已完成或已验证 | 仍待完成或留证 |
| --- | --- | --- |
| 运行时与管理面 | Provider、ReAct、会话与记忆、Tool 与 MCP stdio、应用层白名单、定时任务、出站 Webhook、REST、Vue 管理台和动态 Agent 管理已落地。调度页通过浏览器复测 | 正式外部投递与剩余验收见第 3、4 节 |
| Maven 构建 | `mvn clean verify` 通过 662 项，0 失败、0 错误、0 跳过，生成 `sableos-boot-0.1.0-SNAPSHOT.jar` | OWASP 依赖扫描按仓库配置由 CI 独立执行，本次本地构建跳过 |
| 真实模型和运行验收 | 9 项集成测试全部通过。三个 Demo 使用指定模型、真实数据源与本机 Webhook 接收器跑通。并发 200 路全部返回 200，上游故障返回 503，上游超时约 60 秒返回 504 | 见第 3、4 节剩余验收 |
| Spec-Kit 留证 | 既有 14 个 feature 的独立验收报告齐备，第 31 节另有规格和实测报告 | 第 31 节正式发布任务待完成 |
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

- [ ] **正式时段收件**。确认目标 Webhook 接收地址及企业群格式。连续两个自然日核实 08:00 天气、09:00 科技日报、09:30 GitHub 日报，每次只收到一条并能与审计对上。
- [ ] **干净机器部署**。从另一台干净机器按快速开始做 30 分钟部署验收。打上 `v0.1.0` 不代替这项留证。
- [x] **更新第 32 节收官材料**。课件收官叙述改为三个 Agent。根目录已有 `LICENSE`（Apache-2.0）和 `CONTRIBUTING.md`。

发布判据见 [第 31 节课件](<../class/第31节：天气、科技日报、GitHub 日报 Agent 开发与演示 发布、打包、第一个版本.md>) 和 [第 32 节课件](<../class/第32节：第一阶段总结、后续规划与社区推进.md>)。

## 4. 实跑与验收补档

- [ ] **独立 Java 工具扩展**。课件要求业务 `@Tool` Bean 能被自动发现。当前启动配置显式登记内置工具，自定义工具可用 `ToolRegistry.registerAnnotated` 登记。仍需确认自动发现口径并补一次独立 Java 工具的真模型演示。
- [ ] **真实 Mem0 联通（可选）**。使用 Mem0 Platform 或自托管服务做一次外部写入和召回。
- [ ] **管理台静态资源与构建依赖**。浏览器请求 `/favicon.ico` 返回 404。`npm audit --omit=dev` 为 0，完整审计有 3 个中等级通报，均来自 `vue-tsc` 的开发依赖链。
- [x] **清理文档漂移**。README、技术方案、需求分析、`AGENTS.md` 和官网已写成「目标 14 模块、v0.1.0 交付 9 个」。技术方案 §6.2 与 README 按当前 14 个内置工具列出。Markdown 记忆写成 `agents/<name>/MEMORY.md`，无上下文时回退 `memory/<profile>/MEMORY.md`。定时管理仍以 `/api/v2/schedules` 为主路径。`docs/images/` 的 11 张架构图改为已入库。10 份仍标 Draft 的 spec 改为 Implemented。官网不再写「文档先行」。

重点证据见 [第 26 节验收](../../specs/010-lesson26-web-service/acceptance-report.md)、[第 28 节验收](../../specs/012-lesson28-scheduler-subsystem/acceptance-report.md) 和 [Markdown 记忆实现](../../sableos-memory/src/main/java/com/sableos/memory/store/MarkdownMemoryStore.java)。

## 5. 核心阶段之外的待办

| 方向 | 当前边界 | 待办及完成判据 |
| --- | --- | --- |
| Persona 与知识库 | 两个规划模块尚未加入 Maven | 交付 Persona 预设和 CRUD，以及知识库的解析、切分、索引和检索。 |
| 企业 IM 入站 | 已有 CLI，`gateway` 可启动。当前通用 Webhook 提供出站通知 | 补飞书、企微、钉钉入站适配器，验证收消息、路由、回复和重连。按需补专用通知适配器和管理页。 |
| 认证与治理 | 管理面目前依靠外部访问边界。已有 Profile 工具选择和应用层白名单 | 补认证、授权、SSO、RBAC、多租户与 Tool Policy。涉及执行不可信代码时，增加容器或 microVM 隔离。 |
| 审计查询 | 模型和工具调用已落库，支持 traceId 关联 | 查询 API、管理台看板与 Token 统计见第 6 节「运维面配齐」。 |
| 交互体验 | Web 当前同步返回。同一 `channel:user:profile` 复用会话 | 新对话、流式、对话页及配套体验见第 6 节。 |
| 主会话派发子会话 | 一条粘性会话既接人又干活。需求把 Agent 间任务委托放在核心阶段之外 | 见第 6.5 节。主会话保持粘性，工单派到独立子会话，审计落在子会话上。 |
| 会话并发与多副本 | 同一会话写入有进程内串行化，SQLite 首次并发建会话和 200 路本地并发已验。调度器、注册表和文件监听基于单实例 | 多副本上线前补跨实例数据库更新保护，验证任务全局只跑一次、会话不丢更新和 Agent 注册可同步。 |
| 依赖升级 | 当前锁定 Spring Boot 3.5.16 | 按项目路线单独立项迁移 Boot 4，联动 Spring AI、springdoc 和测试栈，复核依赖覆盖与抑制。 |

治理与技术债依据见 [技术债清单](../TECH_DEBT.md)、[项目路线图](../../README.md#路线图) 和 [技术方案](../TechnicalSolution.md)。

## 6. 使用面与运维面待办

> 登记于 2026-12-02。管理台（`/admin`）和 REST 已经在，缺的是给人聊天的使用面，以及接口已有、页面或查询还没有的运维项。第 6.5 节是在此之上的派发模型：主会话接人，子会话干活并单独留审计。不另起后端，不另起进程。认证、RBAC、多租户仍归上一节「认证与治理」。定时任务的 cron 定义仍只写在 `AGENT.md`，不列入本清单。

### 6.1 新对话

现状：使用面已能显式新开，规格见 [017](../../specs/017-explicit-new-session/spec.md)。粘性三段标识仍是 `channel:user:profile`，新开的会话在后面再加一段实例。定时任务和管理台固定会话仍各是一条。技术债见 [TD-002](../TECH_DEBT.md)。第 6.5 节的子会话以后复用这次的新开动作。

- [x] **定身份方案并写成 spec。** 粘性默认保留：定时任务（`scheduler`）和管理台固定会话（`admin:console:<name>`）继续一条积上下文。使用面另加实例维度，拼接仍只在 `SessionManager.sessionId` 一处。既有三元组 id 要能继续打开。
- [x] **能显式新开一条。** 同一 channel、user、profile 下可再有一条独立历史；旧的留着可查。归档后可以新开，而不是又回到被归档的那条。
- [ ] **列表分得清。** `GET /api/v1/sessions` 与 `sableos session list` 能区分同一 Agent 下的多条。会话变多后补分页和服务端搜索（现在只取最近 100 条），管理台会话页和对话页共用。
- [x] **CLI 能新开一轮。** `sableos chat --new` 新开一条，`--session <id>` 继续指定的一条。活动的粘性会话在不带这两个参数时仍被接着用。
- [x] **改测试口径。** `SessionManagerTest` 里「同一三元组永远同一条」改成「默认粘性，显式新开才是另一条」。有迁移或兼容测试证明旧 id 仍能读。

### 6.2 流式

现状：发消息是同步 `POST`，前端干等到整段回复（最长约 60 秒）。需求文档把流式放在扩展阶段，第 32 节的触发信号是「交互体验成为瓶颈」。没有 SSE / WebSocket。

- [ ] **发消息增加 SSE。** 现有同步 `POST .../messages` 保留，给不需要流式的调用方。流式事件至少包括：文本增量、工具开始、工具结果、结束、错误。
- [ ] **失败要有终止事件。** 写清和现有 60 秒执行器、超时取消、504 的关系。中途失败不能只靠整包超时，连接断开时底层允许收尾，但不把半截结果当成成功。
- [ ] **页面边生成边显示。** 管理台会话页和下面的对话页都消费同一套事件，不再等整段 JSON。

### 6.3 对话页

现状：`/admin` 的「会话」页和 Agent 详情里的固定会话能发消息，形态是运维表单：先选 profile 或贴会话 ID，回复是纯文本加 `role`。`ask_user` 在 `serve` / `gateway` 上是 `UnsupportedUserInteraction`，会直接失败，避免堵在 `System.in`。

- [ ] **在现有管理台加对话路由。** 选 Agent、看这个 Agent 下的会话、新开一轮、接着某一条聊。构建仍进 `sableos-web` 的 `static/admin/`，由 `sableos serve` 托管。
- [ ] **Markdown 渲染。** 用户消息和助手回复按 Markdown 显示，代码块和链接可用。
- [ ] **工具步骤展开。** 展示工具名、参数摘要、成功或失败、结果。不要只留一条 role 文本。
- [ ] **网页版 `ask_user`。** 模型反问时，问题出现在对话页，用户回答后回到同一次运行。不读服务器标准输入，无人值守的定时任务和 webhook 仍保持「不支持、立刻失败」。
- [ ] **沿用现有失败约定。** 空态、发送中、超长输入（32768 字符）、错误文案与 `traceId` 诊断，和现在的会话页一致。

对话页依赖 6.1 和 6.2。6.1 没落地之前，页面只能接着那条粘性会话聊。

### 6.4 运维面配齐

接口或落库已经有、管理台还不能管的项。

- [ ] **通知渠道页。** 对接已有的 `GET/POST /api/v1/notify-channels` 与 `PUT/DELETE /api/v1/notify-channels/{name}`。核心阶段类型仍是 webhook，域名仍走 `http.allowed_domains`。企业微信 / 飞书 / 钉钉专用适配器仍归上一节「企业 IM 入站」，不塞进这一页。
- [ ] **沙箱白名单页。** 对接已有的 `/api/v1/sandbox/whitelist` 列表、查看、新增、修改、删除。文件、命令、HTTP 三类都要能管，拒绝原因在页面上看得见。
- [ ] **审计查询。** `llm_calls` 与 `tool_invocations` 已写入。补按会话和 `traceId` 查询的 API，以及管理台列表。带 Token 统计。第 6.5 节落地后，要能从父会话翻到子会话的账。没有查询接口之前不做只有空壳的看板。
- [ ] **长期记忆的写入与清理。** 现在只有 `GET /api/v1/agents/{name}/memory`，页面只读。需求里的手动写入和清理要补 API，再补到 Agent 记忆页。`recall_memory` 仍是 Agent 工具，不做成第二个搜索框，除非写入 API 需要按关键词定位某一条。

### 6.5 主会话派发子会话

参照 DeepSeek 公开的 [`dsh-superagent`](https://github.com/deepseek-ai/dsh-superagent-prototype) 研究原型：人对着一条主会话，主会话把每件活开成工单，工单在自己的会话和目录里做完，再把结果说回原来的对话。这里采纳的是这个会话模型。它不是一个新模型，也不是在同一条历史里再嵌一套子 Agent。需求里写过、核心阶段明确不做的「Agent 间任务委托」，先按这个形状做：同一条 `AgentService` 上的子会话。多个业务 Agent 互相调用仍不在本项。

依赖第 6.1 节的显式新建。定时任务的 `scheduler` 会话和管理台的 `admin:console:<name>` 继续是粘性单会话，不自动变成总管。

- [ ] **工单与子会话。** 主会话仍是现有粘性三元组，只负责接话、决定是否开工、收回摘要。每张工单新建一条 `sessions` 行，记下父会话 id 和工单 id。id 拼接仍只在 `SessionManager`。子会话走现有 `AgentService.process`，可以用同一个 Profile。
- [ ] **摘要回主会话，正文留在子会话。** 主会话历史只留工单、子会话 id 和结果摘要。子会话的 `messages_json` 不抄回主会话。
- [ ] **审计落在子会话。** `llm_calls` 与 `tool_invocations` 继续按 `session_id` 记账，因此记在子会话上。补父会话到子会话的关联，供第 6.4 节从主会话翻到这些账。不另建一套审计表。
- [ ] **主会话工具收窄。** 主会话只能派工单、看进度、收摘要。文件、shell、HTTP 留在子会话。
- [ ] **并行前先拆目录。** 子会话可以并行，但有槽位上限。文件和命令类工具在每张工单有自己的工作目录、并纳入沙箱白名单之前，不允许并行。
- [ ] **问人回到主会话。** 子会话不读 `System.in`。需要人回答时，问题回到主会话。定时和 webhook 触发的子会话仍是不支持就立刻失败。
- [ ] **外层产品另立。** 本项不做 GitHub / 飞书监听、主动巡检和 Watchdog。那些仍归第 5 节的企业 IM 与后续扩展。
