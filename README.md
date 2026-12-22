<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="SableOS：Java 原生的私有 Agent OS" width="128">
</p>

<h1 align="center">SableOS</h1>

<p align="center">
  <strong>一个目录定义一个 Agent，一个 JAR 运行一群 Agent。</strong><br>
  Java 原生的自托管 Agent 运行时（Agent Harness OS）——面向可控、可审计的单机与企业私有部署。
</p>

<p align="center">
  <a href="https://github.com/wychmod/sableos/releases/tag/v0.2.0"><img src="https://img.shields.io/github/v/release/wychmod/sableos?label=Release&color=brightgreen" alt="Release"></a>
  <a href="https://github.com/wychmod/sableos/actions/workflows/ci.yml"><img src="https://github.com/wychmod/sableos/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://wychmod.github.io/sableos/"><img src="https://img.shields.io/badge/Website-wychmod.github.io%2Fsableos-blue" alt="Website"></a>
  <img src="https://img.shields.io/badge/JDK-21%2B-orange" alt="JDK 21+">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F" alt="Spring Boot 3.5">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue" alt="Apache License 2.0"></a>
</p>

<p align="center">
  <strong>简体中文</strong> | <a href="README.en.md">English</a>
</p>

<p align="center">
  <a href="https://wychmod.github.io/sableos/">官网</a> ·
  <a href="https://github.com/wychmod/sableos/releases/tag/v0.2.0">下载 v0.2.0</a> ·
  <a href="#核心特性">核心特性</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#一个-agent-长什么样">Agent 定义</a> ·
  <a href="#架构">架构</a> ·
  <a href="specs/060-single-node-release/acceptance-report.md">验收与优先级</a> ·
  <a href="#文档">文档</a> ·
  <a href="CONTRIBUTING.md">参与贡献</a>
</p>

<!-- markdownlint-enable MD033 MD041 -->

---

**当前版本：v0.2.0 单机内核（含 062 人格库与 063 本地知识库模块）**，基于 JDK 21、Spring Boot 3.5、Apache 2.0 协议。默认使用 SQLite 和本地工作区，单可执行 JAR 即可启动 CLI、REST/SSE 接口、定时调度与内嵌 Vue 3 管理台。

> **边界提示**：配置外部模型、MCP 工具或通知渠道时，相应数据会发送到所配置的外部服务，部署前请核对数据流向。多租户、SSO、分布式调度和企业 IM 入站仍在规划中，详见[路线图](#路线图)与[部署边界](#部署边界)。

## 为什么是 SableOS

在生态分层中，SableOS 守住**运行时（Agent Harness OS）**这一层：

- **LLM 开发框架**（如 Spring AI、LangChain4j）提供 SDK，仍需自行搭建运行环境、调度、审批与审计；
- **云端编排平台**（如 Dify、Coze）面向可视化流程，常绑定云端托管与专有状态；
- **SableOS** 提供可私有部署的 **Java 原生 Agent 运行时**：复用企业现有的 JDK / Spring Boot 运维体系，用文件目录定义 Agent，以单进程统一承载多个 Agent 的推理、工具执行、记忆、调度、审批和全链路审计。

> **核心公式**：`自然语言 (AGENT.md) + Memory + Tool / MCP + Skill + 定时调度 + 沙箱审计 = 一个可治理的 Agent`

## 核心特性

- **目录即 Agent**：每个 Agent 对应 `.sableos/agents/<name>/AGENT.md`（YAML frontmatter 声明模型、工具、定时任务，Markdown 正文写指令），零后端代码即可并存运行多个 Agent。
- **内置人格库（12 预设 + 自定义）**：覆盖工程、数据、产品、研究、安全、运维、支持、内容与通用办公 9 个分类，支持 CLI / REST / 管理台以 copy-in 模式预览并实例化为独立 Agent。
- **本地知识库（063）**：支持 6 类文档解析、标题感知切分、SHA-256 去重与两段式双缓冲索引，提供关键词 + 向量 RRF 混合召回；Agent 绑定知识库后可通过 `retrieve_knowledge` 工具检索，未绑定知识库默认拒绝。
- **自研可控 ReAct 引擎**：禁用 Spring AI 自动工具执行，由运行时显式控制上下文预算、迭代上限、工具调度、费用估算与检查点恢复（`--resume`）。
- **29 个内置工具 + MCP 接入**：涵盖文件读写与检索、Shell、HTTP/Web、记忆、通知、人工交互、待办与只读工单委派，并支持标准 MCP Server 扩展。
- **应用层沙箱与审批复检**：路径、命令、网络白名单校验；敏感操作可挂起等待审批，在批准后执行前进行二次目标与权限复检。
- **单 JAR 同进程托管三面**：同一进程同时提供终端 CLI（`chat` / `run` / `eval`）、REST + SSE + OpenAPI 与内嵌 Vue 3 管理台（`/admin/`）。
- **双层记忆与全链路审计**：会话历史与长期记忆（Markdown / SQLite / Mem0）分离；全部模型调用（`llm_calls`）与工具调用（`tool_invocations`）落库，支持按运行、会话或 `traceId` 回查及固定题库回归评测（`eval`）。

## 管理台预览

管理台随 fat JAR 同进程托管在 `/admin/`，支持中英切换、会话调试、工具检查、人格库管理、Hook 规则与全链路审计回查：

| 会话与流式运行 | 工具清单与入参契约 |
| --- | --- |
| ![会话页：在管理台直接与 Agent 对话并查看执行过程](website/assets/img/console-session.png) | ![工具页：列出 29 个已注册工具与入参结构](website/assets/img/console-tools.png) |

![审计页：按会话回查模型调用、工具调用与用量统计](website/assets/img/console-audit.png)

## 快速开始

### 方式一：下载 v0.2.0 发行包（无需 API Key 快速验证）

准备 JDK 21 和 Python 3.9+（Python 仅供自动验收脚本使用）。将 [Release v0.2.0](https://github.com/wychmod/sableos/releases/tag/v0.2.0) 中的 `sableos-boot-0.2.0.jar`、`verify.py` 和 `SHA256SUMS` 放在同一个空目录，按[下载校验说明](examples/quickstart/README.md)核对校验和后运行：

```bash
java -jar sableos-boot-0.2.0.jar --version
python3 verify.py sableos-boot-0.2.0.jar
```

> Windows 可将 `python3` 替换为 `py -3` 或 `python`。

脚本在临时目录启动内置 mock 模型，无需密钥，依次验证：CLI 工具调用 → 回环 Web 服务未授权返回 401 → 认证后写入记忆 → 按会话核对 SQLite 中的模型与工具审计记录。成功时最后一行以 `PASS` 开头，随后自动停服并清理临时目录。真实模型质量与外部消息投递单列验收。

### 方式二：从源码构建

在仓库根目录执行（需 Maven 3.9+ 与 JDK 21）：

```bash
mvn -B clean verify
python3 examples/quickstart/verify.py sableos-boot/target/sableos-boot-0.2.0.jar
```

### 留下工作区并接入真实模型

如需保留本地工作区、打开管理台或接入 OpenAI 兼容 / DeepSeek / Ollama 等真实模型，请按[手动部署与升级指南](examples/quickstart/README.md)操作：

- `init` 只创建 `.sableos/` 目录结构；
- `profile create` 默认生成最小骨架，加 `--persona <id> --provider <name>` 则从人格库 copy-in 实例化独立 Agent；
- 默认 Provider 列表为空，需先在配置中登记与 `AGENT.md` 同名的 Provider（省略 `--model` 时使用该 Provider 的 `default-model`），确认 Agent 加载成功后再执行 `chat --profile <name>`；
- 旧版 [v0.1.0](https://github.com/wychmod/sableos/releases/tag/v0.1.0) 不含这里的 `run`、`eval`、检查点恢复与人格库功能。

## 一个 Agent 长什么样

每个 Agent 就是一个目录（`.sableos/agents/<name>/AGENT.md`）：YAML frontmatter 定义元信息、模型、工具权限与定时计划，Markdown 正文描述任务指令。以下是来自 [业务示例](examples/lesson31/README.md) 的定时天气 Agent 片段：

```markdown
---
name: weather-daily
description: 每日北京天气和穿搭建议
identity:
  agent_name: 北京天气助手
provider:
  name: deepseek
  model: deepseek-v4.1-flash
  temperature: 0.0
tools: [http_get, notify]
schedules:
  - id: daily
    cron: "0 0 8 * * *"
    zone: Asia/Shanghai
    message: 请执行天气任务，第一步直接调用 http_get 获取北京当前天气。
---

每次接到天气任务，第一步直接调用 `http_get` 获取当日气象数据，引用温度、降水与风速给出简短穿搭建议，随后通过已注册的 `notify` 渠道推送结果。数据源或推送失败时如实报告，不编造数据。
```

公共 Skill 存放在 `.sableos/skills/<name>/`，通过 Agent 目录下 `skills/` 的受控相对软链接按需绑定，无需写进 frontmatter。

## 可以做什么

| 任务 | 入口与边界 |
| --- | --- |
| 交互与单次执行 | `chat` 本地交互；`run -a <name> -m <message> --output json2` 返回结构化终态。支持 `--skill` 点名已绑定 Skill、`--cost` 按配置估算费用、`--resume` 从符合条件的检查点恢复。 |
| 管理与集成 | `serve` 同进程提供管理台（`http://127.0.0.1:8080/admin/`，含 `/admin/hooks`、`/admin/operations`、`/admin/personas`）、REST API、运行事件 SSE 与 Swagger UI（`http://127.0.0.1:8080/swagger-ui.html`）。`gateway` 当前同样启动 Web 与调度，暂未接入企业 IM。 |
| 人格库 | 内置 12 个只读预设，自定义人格存于 `.sableos/personas/<id>/PERSONA.md`，可用 `persona list/show/create/delete`、`/api/v1/personas` 或 `/admin/personas` 管理；`profile create <agentName> --persona <id> --provider <name> [--model <model>]` 以 copy-in 写入独立 `AGENT.md`。 |
| 知识库 | `sableos kb list/create/import/search/rebuild/delete`、`/api/v1/knowledge-bases` 与 [/admin/knowledge](http://127.0.0.1:8080/admin/knowledge) 管理本地知识库。支持 6 类文档、标题感知切分、SHA-256 去重、两段式双缓冲索引、关键词 + 向量 RRF 混合召回；Agent 绑定后可通过 `retrieve_knowledge` 工具检索，未绑定知识库默认拒绝。 |
| 定时工作 | 在 `AGENT.md` 中声明 cron，正文按注册名引用通知渠道。管理台可试跑、启停和查看执行历史，示例见[天气、科技和 GitHub 日报](examples/lesson31/README.md)。 |
| 审批、委派与审计 | 工具调用受授权和白名单约束，可挂起等待审批并在执行前二次复检。同 Agent 可委派只读工单，跨 Agent 与异步委派默认关闭。支持按运行、会话或 `traceId` 回查审计。 |
| 回归评测 | `eval --suite evals/suite-001/questions.yaml --agent <name>` 可与基线对照回归，配置说明见[题库说明](evals/suite-001/README.md)。 |

## 架构

CLI、HTTP 与调度共享同一进程。加载器把 `.sableos/agents/<name>/AGENT.md` 解析为 Profile；运行时组装上下文、记忆和按 Agent 绑定的知识库检索结果，自研 ReAct 循环显式调用 Provider，工具由 `ToolExecutor` 调度（禁用 Spring AI 自动工具执行）；模型调用写入 `llm_calls`，工具调用写入 `tool_invocations`，会话历史、长期记忆和索引代独立管理。

![SableOS 单机架构](docs/images/architecture.svg)

### 已交付模块（11 个 Maven 模块）

父 POM 当前包含 11 个模块；人格库仅使用工作区文件；知识库新增 V23 五表与 SQLite FTS5 / PostgreSQL `tsvector` 索引，Flyway 双轨（SQLite / PostgreSQL）最高版本为 **V23**。

| 已交付模块 | 职责 |
| --- | --- |
| `sableos-cli`、`sableos-channel-cli`、`sableos-web` | Picocli 命令行、终端交互、REST/SSE 接口与内嵌 Vue 3 管理台 |
| `sableos-core` | Agent 与 Skill 加载、运行协调、ReAct 引擎、上下文预算、审批、委派、检查点与调度 |
| `sableos-persona` | 12 个内置只读人格预设、自定义 `PERSONA.md` CRUD 与 copy-in 实例化 |
| `sableos-knowledge` | 6 类格式解析、标题感知切分、两段式双缓冲索引、关键词 + 向量 RRF 检索与 `retrieve_knowledge` 工具 |
| `sableos-provider`、`sableos-tool`、`sableos-memory` | 显式模型映射、29 个内置工具与 MCP Client、应用层沙箱、长期记忆（Markdown / SQLite / Mem0） |
| `sableos-storage`、`sableos-boot` | JPA 与 Flyway 双轨迁移（至 V23）、依赖装配与单可执行 JAR |

### 人格库与 Agent / Skill 关系

内置 12 个只读预设：`code-reviewer`、`data-analyst`、`general-assistant`、`product-analyst`、`qa-engineer`、`research-assistant`、`security-auditor`、`software-engineer`、`sre-troubleshooter`、`support-specialist`、`system-architect`、`technical-writer`，覆盖工程、数据、产品、研究、安全、运维、支持、内容与通用办公 9 个分类。

- **Agent vs Skill**：Agent 决定任务边界、定时调度与权限，Skill 提供可复用的步骤和参考资料（通过 `skills/` 下受控相对软链接绑定）。
- **人格库（Copy-in）**：实例化后生成独立的 `.sableos/agents/<agentName>/AGENT.md`，之后修改或删除源人格不会影响既有 Agent；内置人格不可改删，路径穿越、软链越界（包括 Agent 目标目录软链）和明文凭据键会被拒绝。管理台支持先预览再创建，表单任一字段变更都会使旧预览失效。

```bash
sableos persona list --source builtin --category engineering
sableos persona list --source custom --keyword review
sableos persona show code-reviewer
sableos persona create team-reviewer --file ./PERSONA.md
sableos profile create review-bot --persona team-reviewer --provider <name>
sableos persona delete team-reviewer --yes
```

REST 提供 `GET /api/v1/personas`（支持 `source`、`category`、`keyword` 筛选）、`GET /api/v1/personas/{id}`、`POST /api/v1/personas`、`PUT /api/v1/personas/{id}`、`DELETE /api/v1/personas/{id}` 与 `POST /api/v1/personas/{id}/instantiate`（`previewOnly: true` 时仅返回生成的 `AGENT.md` 而不写盘）。

### 本地知识库

知识库把文档与索引代分开：先在 `STAGING` 代完成解析、切分和向量化，全部成功后再原子切换 `ACTIVE`，失败不会清空旧索引。默认 `sableos.embedding.enabled=false`，开箱即用以关键词检索降级运行；在配置中启用 embedding provider（`openai`、`dashscope` 或离线 `mock`）后激活语义 / 混合检索。每个 Agent 的 `knowledge_bases` 绑定是检索边界，`retrieve_knowledge` 返回稳定引用 `[kbId:docPath#chunkIndex]`，并区分空命中、未绑定与降级结果。

```bash
sableos kb list
sableos kb create --name team-docs
sableos kb import kb_xxx .sableos/knowledge/imports/guide.md
sableos kb search kb_xxx "部署步骤"
sableos kb rebuild kb_xxx
sableos kb delete kb_xxx --yes
```

导入路径必须位于默认导入根 `<workspace>/knowledge/imports/` 内（默认工作区为 `.sableos/`）；根目录外的路径会被拒绝，以防路径穿越。仅当配置中启用了 `mock` provider 时，才需要 `--embedding-provider mock`。

REST 提供知识库 CRUD、文档上传与删除、`rebuild`、`generations` 和调试检索；被 Agent 引用时删除返回 `409 KNOWLEDGE_BASE_IN_USE` 与 `boundAgents`。管理台 `/admin/knowledge` 支持 EN/ZH、容量与索引代状态、上传、重建、调试检索和引用阻止提示，并保持零 `v-html`。

![Agent 和 Skill 的关系](docs/images/docs-agent-vs-skill.svg)

> **管理台构建说明**：前端源码位于 `sableos-web/src/main/frontend/`，静态产物随仓库提交，Maven 打包时直接复用；修改前端后需在前端目录执行 `npm ci && npm run build` 并提交更新后的静态产物。

## 部署边界

- **网络与认证**：默认仅绑定 `127.0.0.1`（需显式配置 `SERVER_ADDRESS` 才对其他主机开放）。安全模式默认 `enforced` 且令牌列表为空，会话与运行等受保护入口需要凭证；管理台访问令牌保存在本机浏览器。固定控制台会话供已认证主体共享，具体运行按发起人隔离。
- **管理面与沙箱边界**：Agent 文件管理与白名单管理等接口需要部署层限制访问；白名单管理默认开启，可通过 `SABLEOS_SANDBOX_ADMIN_ENABLED=false` 关闭。跨机访问前请对整站配置认证、TLS 与访问控制。应用层路径、网络与命令规则不提供操作系统级隔离。
- **升级与数据库**：单机升级前请停服并备份工作区与数据库。PostgreSQL 提供配套 Flyway 迁移，当前离线发布验证使用 SQLite。依赖扫描的已记录例外见[抑制清单](config/dependency-check-suppressions.xml)。

## 路线图

发布门槛、待现场验证项与后续扩展均记录在[验收与优先级报告](specs/060-single-node-release/acceptance-report.md)：

| 阶段 | 状态 | 内容 |
| --- | --- | --- |
| **v0.2.0 + 062 单机内核** | 已交付 | CLI、Vue 3 管理台、REST/SSE、定时调度、双层记忆、29 内置工具 + MCP、审批复检、审计、检查点恢复、费用估算、回归评测、10 模块含人格库（Flyway V22） |
| **063 本地知识库** | 已交付 | 第 11 个 Maven 模块 `sableos-knowledge`（Flyway V23）、CLI / REST / 管理台知识库管理、两段式双缓冲索引与按 Agent 绑定的 `retrieve_knowledge` 检索 |
| **P1 · 现场验收跟进** | 进行中 | 真实模型任务、正式渠道连续两日收件、长时间负载稳定性、PostgreSQL 实例部署留证与依赖升级 |
| **P2 · 能力与多节点扩展** | 规划中 | 飞书 / 企微 / 钉钉企业 IM 入站、多租户与 SSO、分布式调度与跨节点协作（A2A） |

## 文档

| 文档 | 内容 |
| --- | --- |
| [手动部署与升级指南](examples/quickstart/README.md) | 发行包校验、保留本地工作区、打开管理台、接入真实模型与 v0.1.0 升级步骤 |
| [业务 Demo 快速开始](examples/lesson31/README.md) | 天气日报、科技日报与 GitHub 日报三个可部署 Agent 示例 |
| [回归评测题库说明](evals/suite-001/README.md) | `sableos eval` 固定评测与基线对照方法 |
| [验收与优先级报告](specs/060-single-node-release/acceptance-report.md) | P0 发布门槛、P1 待验清单与 P2 优先级规划 |
| [技术方案](docs/TechnicalSolution.md) | 架构、模块划分与接口设计（编码权威依据） |
| [需求分析与验收目标](docs/DemandAnalysis.md) | 核心需求、数据模型与里程碑定义 |
| [行业调研](docs/IndustryResearch.md) | Agent OS 行业格局、Java 生态缺位与 SableOS 定位 |
| [项目对外简介](docs/sableos.md) | SableOS 产品定位与背景介绍 |
| [AI 编程协作指南](docs/AiProgrammingGuide.md) | Spec-Kit 驱动的开发与验收流程 |
| [社区说明](docs/sable-labs.md) | sable-labs 开源社区背景 |
| [AGENTS.md](AGENTS.md) | 仓库级工程约束与 AI coding agent 必读指南 |

## 参与贡献

欢迎通过 Issue 与 Pull Request 参与讨论和共建，提交规范与流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。在本仓库工作的 AI coding agent 请先阅读 [AGENTS.md](AGENTS.md)。

## 许可证

按 [Apache License 2.0](LICENSE) 发布。
