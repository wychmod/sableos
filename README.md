<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="SableOS：Java 原生的私有 Agent OS" width="128">
</p>

<!-- markdownlint-enable MD033 MD041 -->

# SableOS

![状态](https://img.shields.io/badge/%E7%8A%B6%E6%80%81-%E9%98%B6%E6%AE%B5%E4%B8%80%E8%BF%90%E8%A1%8C%E6%97%B6%E5%86%85%E6%A0%B8-brightgreen.svg)
![JDK](https://img.shields.io/badge/JDK-21%2B-orange.svg)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x-6DB33F.svg)
![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)

> 一个目录定义一个 Agent，一个底座运行一群 Agent。

**项目状态：阶段一（单机运行时内核）已实现，并已收到 050–059。** 仓库包含设计文档（`docs/`）与 9 个 Maven 模块。在五大核心能力之上，当前 `main` 已包含 Skill 包内资料、单次运行与结构化结果、断点续执行、费用估算、固定评测、同 Agent 受控委派，以及审批、Hook、沙箱白名单和 Vue 管理台。人格库、知识库、飞书、企微、钉钉五个模块还没有建库。`mvn clean verify` 全绿。后续阶段见[路线图](#路线图)。

## 什么是 SableOS

SableOS 是一个**企业能完全掌控的、Java 原生的、私有可审计的 Agent OS（Agent Harness OS）**。它装在企业自己的 K8s、服务器或物理机上，作为统一底座运行各类业务 Agent——运维助手、客服助手、HR 助手、销售助手、知识管理助手——它们共享一套渠道接入、模型路由、记忆系统、工具调用与安全审计能力。业务方不写 Agent 后端代码，只需配置 Agent、编写 Tool；数据完全留在企业自己的基础设施，不锁任何云生态。

Agent harness（运行骨架）是套在模型外面、把模型变成能干活的 Agent 的那层脚手架：驱动 reason → act → observe 循环，提供工具与执行机制，组装每次调用前的上下文，积累记忆，约束沙箱，记录审计——裸模型只会生成文本，harness 才让它可靠、安全地"做事"。

SableOS 的北极星公式：

> 自然语言(md) + Memory + Tool + MCP(Connector) + Skill + 知识库 + Notify = 一个 Agent

在生态分层里，SableOS 守住"运行时"这一层：框架（如 Spring AI、LangChain4j）给你代码、要你自己搭运行环境；编排平台（如 Dify、Coze）给你流程、跑在运行时之上；SableOS 给的是运行时本身——一个让 Agent 能常驻、可治理、可审计地跑起来的底座，并原生对接 MCP、A2A 等开放协议。项目的长期目标是走进 Apache 基金会，成为 Apache 顶级项目。

## 为什么需要 SableOS

企业把 Agent 用起来，大多卡在四道门槛上：

- 定义一个 Agent 要写代码，最懂业务的人反而做不了
- 云平台要把数据拿走，合规过不去
- 执行是黑盒——没有审计、没有白名单、没有审批，企业不敢上生产
- 跑一个容易、跑一群难，缺一层管理"一群 Agent 的操作系统"

SableOS 一次拆掉这四道门槛：自然语言定义、私有部署、全链路审计加沙箱、为一整队 Agent 准备的生命周期与治理。更深一层的判断是：**让 Agent 在生产环境可靠工作，瓶颈通常不在模型本身，而在 Agent 的运行环境**——上下文是否正确、工具是否受控、调用是否可隔离可审计，这些都不是"模型更强"能解决的。

而业界已验证的两个开源 Agent OS——Node.js 的 OpenClaw（偏个人与小团队）、Python 的 Hermes Agent（偏工程健壮）——都不是 Java。Java 恰恰是大量企业后端的事实标准：Spring Boot 与 Nacos、Sentinel、SkyWalking、Prometheus 等运维体系可以直接复用；Tool 能直接调企业现有 Java 服务，不用写跨语言胶水；严监管行业的私有部署与合规审计也能走现有流程。SableOS 把已被验证的设计哲学（目录形态的 Agent 定义、MCP 工具、单二进制部署）在 Java 生态重新实现，补上"Agent OS"这一层的缺位：让 Java 生态的企业装一个 Agent 底座，像装一个 Spring Boot 应用一样自然。

## 核心特性

- **一个目录 = 一个 Agent**：一个包含 `AGENT.md` 的目录定义一个 Agent，不用写代码，多个 Agent 在同一实例并存
- **Java 原生**：基于 JDK 21 与 Spring Boot 3.x，单可执行 JAR 部署，复用企业现有的 Java 运维工具链
- **私有可控**：装在企业自己的 K8s、虚拟机或物理机上，数据不出域，不锁任何云
- **安全隔离**：工具调用经文件、命令、网络白名单校验，强制沙箱隔离，凭证走企业密钥体系不落地，全链路可审计——安全从第一天就在架构里
- **自实现 ReAct**：核心推理循环自己实现，不套外部 Agent 框架，机制完全可控
- **对接开放标准**：工具用 MCP、Agent 协作用 A2A、Agent 目录借 Anthropic Agent Skills 的形态，与生态协同而不另立协议
- **三档工具扩展**：零代码 Agent 目录加复用 MCP、轻代码自写 MCP server、重代码原生 Java 方法，按门槛自由选择
- **跨对话记忆**：会话加长期两层记忆，长期记忆后端可插拔（Markdown / SQLite / Mem0），让 Agent 记得住偏好与关键事实
- **无状态可扩展**：运行实例无状态、状态外置，从架构起为分布式演进留好路

## Agent 与 Skill：差一个层级

Agent 目录借了 Anthropic Agent Skills 的形态，但**Agent 与 Skill 不是同一个东西的两种叫法，而是差了一个层级：Claude 的 Skill 是"库"，SableOS 的 Agent 是"服务"。**

- **库**：被调用才活，活在调用者的进程里，共享调用者的内存、权限、生命周期。换掉一个库，宿主还是宿主。
- **服务**：自己启动，自带配置、自带日志、自带定时器、自带崩溃边界。停掉一个服务，别的照跑。

![Claude 的多个 Skill 嵌套在唯一执行者之内；SableOS 的多个 Agent 并列于共享底座之上](docs/images/docs-agent-vs-skill.svg)

Claude 生态里真正的对标物不是 Skill 而是 Subagent。**SableOS Agent ≈ Claude Subagent + 自己的定时器 + 自己的通知对象 + 自己的审计账 + 多厂商模型。**

| 差异 | Claude Skill | SableOS Agent |
| --- | --- | --- |
| 谁让它跑 | 模型判断"相关"才加载，没有独立的一次运行 | cron / HTTP / CLI 硬触发，一次触发就是一次可追踪的 run |
| 上下文 | 与宿主同一份上下文，叠几个就互相挤占 | 独立 session 与 memory，一个崩了不传染别的 |
| 复用 | 天生为跨项目复用与分发设计 | 每个 Agent 独立自足；同 Agent 只读委派已可用，跨 Agent 与异步默认关闭 |
| frontmatter | `name` + `description`，给"路由"用 | 另加 `schedules`、`tools`、`provider`，给"运维"用（通知渠道走全局注册表，正文按名引用，不进 frontmatter） |

一句话：**Skill 回答"我能做什么"，Agent 回答"我是谁、什么时候该干活、干完通知谁、出了事找谁"。** 前者是能力问题，后者是责任问题——这也是它叫 Agent OS 而不是叫 Skill 的原因。

## 架构

技术栈一句话：**JDK 21 + Spring Boot 3.x + Spring AI Alibaba + 自实现 ReAct loop + SQLite + Picocli**。一次消息的处理链路分四层：

![SableOS 架构：接入层 → 引擎层 → 能力层 → 基础层](docs/images/architecture.svg)

上图是当前单机运行时。知识库不在能力层里，因为 `sableos-knowledge` 还没有建库。断点续执行和受控委派画在引擎层，费用估算画在 Provider 上。

五个核心能力构成运行时内核：

| 核心能力 | 说明 |
| --- | --- |
| 对接 LLM | Provider 抽象统一对接主流大模型与本地推理（Ollama、vLLM 等）；多 Provider 通过显式映射并存，运行时切换无锁定 |
| ReAct 循环 | 自实现的推理引擎：LLM 决定调不调工具、调哪个，执行后回填结果继续推理，直到给出最终响应或达到最大迭代次数（默认 10） |
| Memory 记忆 | 统一门面提供会话记忆与长期记忆。有 Agent 上下文时，Markdown 落在 `.sableos/agents/<name>/MEMORY.md`；没有上下文时回退 `.sableos/memory/<profile>/MEMORY.md`。后端可插拔（Markdown / SQLite / 自托管 Mem0） |
| Tool 体系 | 28 个内置工具：文件与检索（`read_file`、`write_file`、`edit_file`、`multi_edit`、`list_dir`、`grep`、`glob`）、执行与网络（`shell`、`http_get`、`http_post`、`web_fetch`、`web_search`）、记忆与通知（`save_memory`、`recall_memory`、`notify`）、交互与治理（`ask_user`、`discover_tools`、`read_tool_result`、`load_skill_body`、`load_skill_resource`）、协作（`todo_write`、`read_todos`、`team_task_create`、`team_task_claim`、`team_task_update`、`team_task_list`、`delegate_task`、`query_work_order`）。另有 Plugin Tool 三档与 MCP Client。文件、Shell、HTTP 与通知类调用经 `Sandbox` 白名单校验，全部调用落 `tool_invocations` 审计 |
| Web Service | 能力经 REST 与 SSE 对外暴露。下面列出的是核心会话端点、第 30 节 Agent 管理端点和第 18 节运行入口；检查点、费用、委派等后续入口以 Swagger UI 为准。`/admin` 管理台与接口同进程托管 |

> 引擎与能力之间、能力与外部之间都通过抽象接口解耦：扩展阶段加新 Channel、新 Provider、新 Tool 只需在边缘扩展，不动核心引擎。

### 工程结构

目标结构是 14 个模块（以[《技术方案》第 10 章](docs/TechnicalSolution.md)为准）。v0.1.0 的 parent POM 已交付下面 9 个；人格库、知识库、飞书、企微、钉钉五个模块还没有建库。

| 模块 | 职责 |
| --- | --- |
| `sableos-core` | 核心抽象与接口：`ReActLoop`、`PromptBuilder`、`ToolExecutor`、`AgentService`、`AgentScheduler`，以及运行、检查点、委派、费用与评测契约 |
| `sableos-persona` | 人格库：内置人格预设加 `.sableos/personas/` 自定义人格 CRUD |
| `sableos-provider` | 核心能力一：Provider 服务、Function Calling 适配、provider name 到 `ChatModel` 的显式映射 |
| `sableos-memory` | 核心能力三：记忆统一门面、长期记忆、`save_memory` / `recall_memory` 工具 |
| `sableos-knowledge` | 知识库：解析 / 切分 / 向量化流水线，双路召回加 RRF 融合检索 |
| `sableos-tool` | 核心能力四：内置 Tool、MCP Client、`ToolRegistry`、`Sandbox` 与通知适配器（三合一模块） |
| `sableos-channel-cli` | CLI Channel：`sableos chat`，终端按块渲染 Markdown |
| `sableos-channel-feishu` | 飞书入站渠道：长连接收事件、出站过沙箱、自动重连 |
| `sableos-channel-wecom` | 企微入站渠道（对称飞书） |
| `sableos-channel-dingtalk` | 钉钉入站渠道（对称飞书 / 企微） |
| `sableos-web` | 核心能力五：REST、SSE 与 OpenAPI；管理台与接口同进程 |
| `sableos-storage` | 持久化层：SQLite 默认、PostgreSQL 可选；会话、审计与运行检查点 |
| `sableos-cli` | 命令行入口：Picocli。常驻 `chat` / `serve` / `gateway`，另有 `run` 与 `eval` |
| `sableos-boot` | Spring Boot 启动模块：主类、自动配置、依赖聚合 |

模块之间通过接口解耦：扩展阶段加新 Channel 或新 Tool 实现只加新模块，不改 core。

## 快速开始

> 技术细节见[《技术方案》](docs/TechnicalSolution.md)。验证构建环境可执行 `mvn clean package`，再运行 `java -jar sableos-boot/target/sableos-boot-0.1.0-SNAPSHOT.jar --version`。

环境要求：

- JDK 21 或更高（Spring Boot 3.x 要求）
- Maven
- 一个 LLM Provider：云端 API，或本地 Ollama / vLLM 等 OpenAI 兼容服务
- 生产部署面向 Linux 主流发行版（Ubuntu 22.04+、CentOS 8+、Debian 11+ 等）

```bash
# 1. 构建：产出可执行 fat JAR
mvn clean package

# 2. 初始化工作区：创建 .sableos/ 目录结构
sableos init

# 3. 生成一个 Agent 目录（.sableos/agents/weather-bot/AGENT.md）
sableos profile create weather-bot

# 4. 交互对话
sableos chat

# 5. 启动 Web Service：REST API 与 Swagger UI，默认端口 8080
sableos serve
```

一个最小 `AGENT.md` 长这样：frontmatter 是这个 Agent 的运行配置（派生成 `Profile`），正文写任务指令。

```yaml
name: weather-bot
description: 每天早上播报天气并给出穿搭建议

identity:
  agent_name: 天气助手
  prompt: 你是天气播报助手，关注用户所在城市的天气变化

provider:
  name: deepseek
  model: deepseek-chat
  temperature: 0.7

tools:
  - http_get
  - notify

settings:
  max_iterations: 10
  max_history_turns: 20
```

Skill 绑定通过 Agent 目录下 `skills/` 的相对软连接表达，不写进 frontmatter；内容每次现读、不缓存，修改后下一轮立即生效。定义方式的完整说明见[《技术方案》第 11 章](docs/TechnicalSolution.md)。

常驻的三种运行模式，加上单次执行和固定评测：

| 命令 | 模式 | 说明 |
| --- | --- | --- |
| `sableos chat` | 交互对话 | 本地 CLI。`--new` 新开一条，`--session <id>` 继续指定会话，`--skill` 只点名本轮已绑定的 Skill |
| `sableos serve` | Web Service | 启动 REST API 服务，定时任务随之常驻调度 |
| `sableos gateway` | 守护进程 | 同时挂载多个渠道 |
| `sableos run` | 单次执行 | 非交互跑完一次。`-a` / `-m`，`--output text\|json\|jsonl\|json2\|jsonl2`，`--resume <runId>` 从检查点续跑，`--cost` 把费用估算写到 stderr |
| `sableos eval` | 固定评测 | `sableos eval --suite evals/suite-001/questions.yaml`，`--baseline` 对照上一次报告 |

## 运行时现状

阶段一仍是单机内核。下面这些已经在当前 `main` 上，不必再等后续阶段。

| 能力 | 现在怎么用 |
| --- | --- |
| Skill 包内资料 | `load_skill_resource` 只读已绑定 Skill 包内的参考文件。`chat` / `run` 的 `--skill` 只追加本轮模型可见提示，不改会话原文 |
| 断点续执行 | `sableos run --resume <runId>` 用新的 runId 继承已确认进度。只读查询：`GET /api/v1/runs/{runId}/checkpoints/latest`、`GET /api/v1/runs/{runId}/resume-verification`、`GET /api/v1/sessions/{sessionId}/resumable-runs` |
| 费用估算 | 按 `llm_calls` 用量和 `sableos.pricing.entries` 计价。`sableos run --cost` 只写 stderr；`GET /api/v1/runs/{runId}/cost` 读同一笔账 |
| 结构化结果 | `--output json2` 或 `jsonl2` 在原有字段上增加 `outcome`，区分正常完成、部分完成和提前停止。`--exit-on-partial` 让部分完成返回退出码 3 |
| 固定评测 | `evals/suite-001/questions.yaml` 三道固定题。逐题独立会话，工具权限收窄，报告可与 `--baseline` 对照 |
| 受控委派 | 同 Agent 的只读工单可以续派，回传结论、依据和未验证项。跨 Agent 与异步默认关闭。续派记录：`GET /api/v1/sessions/{sessionId}/delegations/continuations` |
| 终端排版 | 交互输出按正文、代码围栏和表格分块。围栏内保留原文，宽字符按两列计算 |
| 治理与运维面 | 审批、Hook、沙箱白名单、按会话或 `traceId` 查审计，都在同一个进程的 API 和管理台里。多租户和 SSO 仍不在本阶段 |

## REST API

`sableos serve` 默认在 `8080` 暴露 `/api/v1`。下面先列核心阶段的 11 个端点；检查点、费用和委派见[运行时现状](#运行时现状)。完整清单以 Swagger UI 为准。

| 资源 | 端点 | 说明 |
| --- | --- | --- |
| 会话管理 | `POST /api/v1/sessions` | 创建会话。默认接着活动的粘性会话；`newConversation: true` 另开一条 |
| 会话管理 | `POST /api/v1/sessions/{id}/messages` | 发消息 |
| 会话管理 | `GET /api/v1/sessions` | 列出会话（最近 100 条摘要，可选 `?status=active`） |
| 会话管理 | `GET /api/v1/sessions/{id}` | 查历史 |
| 会话管理 | `DELETE /api/v1/sessions/{id}` | 归档会话 |
| Agent 调用 | `POST /api/v1/agents/{name}/invoke` | 无状态调用 |
| 信息查询 | `GET /api/v1/profiles`、`GET /api/v1/tools` | Profile / 工具清单 |
| 记忆查询 | `GET /api/v1/agents/{name}/memory` | 该 Agent 的专属记忆（第 30 节；原全局 `GET /api/v1/memory` 已移除） |
| 系统状态 | `GET /api/v1/health`、`GET /api/v1/info` | 健康检查 / 运行信息 |

第 30 节补齐 Agent 管理面（14 个端点，含创建/查询/更新/删除、一句话生成、固定会话、记忆查询与工作区文件读写）：

| 资源 | 端点 | 说明 |
| --- | --- | --- |
| Agent 管理 | `POST /api/v1/agents` | 创建（name + description，按模板脚手架出完整目录，失败回滚） |
| Agent 管理 | `GET /api/v1/agents`、`GET /api/v1/agents/{name}` | 列表 / 详情（含该目录文件树） |
| Agent 管理 | `PUT /api/v1/agents/{name}`、`DELETE /api/v1/agents/{name}` | 覆写 AGENT.md / 删除（注销定时 → 移出索引 → 归档） |
| Agent 生成 | `POST /api/v1/agents/{name}/generate-files` | 一句话生成文件草稿（不落盘；需 `sableos.author.model`，未配置返回 503） |
| Agent 文件 | `POST /api/v1/agents/{name}/files` | 保存一组文件、写入即生效 |
| 固定会话 | `GET /api/v1/agents/{name}/session`、`POST /api/v1/agents/{name}/session/messages` | 管理台与该 Agent 的固定会话 |
| 工作区 | `GET /api/v1/workspace/tree`、`GET/POST /api/v1/workspace/file` | 目录树 / 读 / 写（只放行 `agents/` 与 `archive/`，越界 400） |

第 18 节补齐运行与流式入口（6 个，不计入核心端点计数）：

| 资源 | 端点 | 说明 |
| --- | --- | --- |
| 流式运行 | `POST /api/v1/sessions/{id}/runs/stream`、`POST /api/v1/agents/{name}/session/runs/stream` | `text/event-stream`，逐条交付 `RUN_ACCEPTED` / `TEXT_DELTA` / `TOOL_STARTED` / `TOOL_FINISHED` / `RUN_TERMINAL` |
| 运行查询 | `GET /api/v1/runs/{runId}`、`GET /api/v1/runs/{runId}/events` | 状态查询 / 附着实时事件（已终态只补一条终态）；断线不取消运行 |
| 运行审计 | `GET /api/v1/runs/{runId}/audit` | 按 `runId` 读模型与工具审计，历史空关联标 `runAssociationAvailable=false` |
| 取消 | `POST /api/v1/runs/{runId}/cancel` | 幂等；重复取消返回当前终态，不产生第二条终态事件 |

### 认证与默认安全模式

第 18 节把运行与受保护会话接入最小可信身份。`sableos.security.mode` 默认 `enforced`，此时：

- **必须**配置至少一个 `sableos.security.tokens[*]`（`id` + `token` + 可选 `type` / `roles` / `allowed-agents`），否则**没有任何调用方能通过认证**：`POST /api/v1/sessions`、`POST /api/v1/sessions/{id}/messages`、`/runs/**` 与 Agent 固定会话全部 401，管理台的「会话」页也无法发送消息。
- 无认证本地工作区请显式设 `sableos.security.mode=unauthenticated-local`；此时未受保护会话沿用旧行为，新运行入口仍要求凭证。
- 契约中的 Bearer Token 走常量时间比对；可选 HMAC 网关头（`X-Sableos-*`，±300 秒）与 mTLS，均不信任请求体 `userId`、`X-User-Id` 或来源 IP。
- 固定控制台会话 `admin:console:<agent>` 是**认证共享资源**：属主写哨兵 `console`，任一已认证主体可读、可发起运行；运行仍按真实发起人隔离（B 不能查询或取消 A 发起的运行）。
- **范围边界**：018 只把会话、运行与 Agent 固定会话接入认证。第 30 节的 Agent CRUD / 文件读写 / 生成草稿，以及 `008` 的沙箱白名单管理面**仍沿用「部署侧兜底」**（回环绑定或认证反向代理），不随 `enforced` 自动受保护——生产部署必须按 README 的绑定建议处理，不能只依赖 `sableos.security.mode`。

除上述核心端点外，第 28 节另有两组管理面（不计入核心端点计数）：

| 资源 | 端点 | 说明 |
| --- | --- | --- |
| 定时任务（v2，管理台唯一调用） | `GET /api/v2/schedules` | 列出活动任务（下次触发 / 上次结果 / 次数 / 启停） |
| 定时任务（v2） | `GET /api/v2/schedules/{scheduleId}/executions` | 某任务的执行历史 |
| 定时任务（v2） | `POST /api/v2/schedules/{scheduleId}/run` | 立即执行一次（无视启用状态） |
| 定时任务（v2） | `PUT /api/v2/schedules/{scheduleId}` | 启用 / 停用 |
| 定时任务（v2） | `POST /api/v2/agents/{profileName}/schedules/{key}/run` | 按 Agent + 任务键精确定位后立即执行 |
| 定时任务（v1 兼容） | `GET/POST/PUT /api/v1/schedules...` | 按任务键定位；多个 Agent 撞 key 时返回 409 |
| 通知渠道 | `GET/POST /api/v1/notify-channels`、`PUT/DELETE /api/v1/notify-channels/{name}` | 全局渠道注册表 CRUD（核心阶段只支持 webhook） |

定时任务的定义仍只写在 `AGENT.md` frontmatter 的 `schedules` 里；上述端点只管理运行状态、执行历史与启停，不管理 cron 定义。通知渠道在 `AGENT.md` 正文按名引用，不进入 frontmatter。

管理台由同一个进程托管在 `/admin`，Swagger UI 入口是 `/swagger-ui.html`（302 到 `/swagger-ui/index.html`）。端口取 `server.port`（默认 `8080`），环境变量 `SERVER_PORT` 可覆盖。

### 构建管理台与启动

管理台（Vue 3 + Vite）与 REST 接口是**同一个进程的两张脸**：`sableos serve` 起的那个 Spring 同时对外提供 `/api/v1/**` 和 `/admin/**`，不用起第二个进程。前端构建产物落在 `sableos-web/src/main/resources/static/admin/`，随 fat JAR 发布。

```bash
# 1. 构建管理台前端（产物写入 sableos-web/src/main/resources/static/admin/）
cd sableos-web/src/main/frontend && npm ci && npm run build && cd -

# 2. 打整包（fat JAR 里已含管理台静态资源）
mvn clean package -DskipTests

# 3. 启动：REST + 管理台 + Swagger UI 同一个 jar
java -jar sableos-boot/target/sableos-boot-*.jar serve

# 4. 验收三面
curl localhost:8080/api/v1/health   # REST 通
# 浏览器打开 http://localhost:8080/admin   管理台
# 浏览器打开 http://localhost:8080/swagger-ui.html   接口文档（或 /swagger-ui/index.html）
```

两条必须知道的约束：

- **构建产物入库，构建链不在 Maven 里**：`static/admin/**` 是提交进仓库的构建结果，`sableos-web/pom.xml` 没有绑定 frontend 插件，`mvn package` 不会重新构建前端。**改完前端源码必须重跑第 1 步**，否则 jar 里仍是旧页面。
- 开发调试可用 `cd sableos-web/src/main/frontend && npm run dev`（Vite 代理 `/api` 到 8080），但**发布形态是"一个 jar 托管一切"**，以第 1~3 步为准。`/admin/**` 未命中路径回落到 `index.html`，前端路由刷新子页面不会 404，`/api/v1/**` 不受影响。

### 无 key 全链路自测（mock provider）

不想消耗 API key 也能验证「想 → 查 → 答 → 记账」完整链路：

1. 在 `sableos-boot/src/main/resources/application.yaml` 的 `sableos.providers` 下启用 `- name: mock` / `type: mock`；
2. 新建 `.sableos/agents/mock-agent/AGENT.md`，声明 `provider.name: mock`、`tools: [save_memory]`；
3. `mvn clean package -DskipTests` 后运行 `java -jar sableos-boot/target/sableos-boot-*.jar serve`；
4. 用下面的命令走一遍（PowerShell / Git Bash 均可；含中文的 JSON 建议写成 UTF-8 文件后 `--data-binary @file`，避免终端编码把请求体打歪）：

```bash
B=http://localhost:8080/api/v1
curl -s -X POST $B/sessions -H 'Content-Type: application/json' -d '{"profile":"mock-agent"}'
curl -s -X POST $B/sessions/web:anonymous:mock-agent/messages \
  -H 'Content-Type: application/json' -d '{"content":"记住：我喜欢美式咖啡"}'
curl -s $B/sessions                          # 列表里出现这条会话，messageCount=4
curl -s $B/agents/mock-agent/memory          # 查得到「美式咖啡」
```

再从管理台 `/admin` 的「会话」页核对同一条会话。

mock 只替换「模型」这一环；ReAct、工具执行、长期记忆、会话与审计全部走真实实现。

### 定时任务与通知渠道（第 28 节）

定时任务在 `AGENT.md` frontmatter 里声明，`serve` / `gateway` 启动后登记进 SQLite；管理台「定时任务」页与 v2 端点只管理运行状态：

```bash
B=http://localhost:8080
curl -s $B/api/v2/schedules | jq
curl -s -X POST $B/api/v2/schedules/1/run | jq
curl -s -X PUT $B/api/v2/schedules/1 \
  -H 'Content-Type: application/json' -d '{"enabled":false}' | jq
curl -s $B/api/v2/schedules/1/executions | jq
```

通知渠道先登记再使用（webhook 域名必须在 `http.allowed_domains` 内）：

```bash
curl -s -X POST $B/api/v1/notify-channels \
  -H 'Content-Type: application/json' \
  -d '{"name":"team-webhook","type":"webhook","url":"https://example.com/hooks/team"}'
```

`notify` 工具每次执行现查注册表，改渠道地址不需要改 Agent、不需要重启进程。`kill` 进程后重新 `serve`，会话、记忆、任务状态与执行历史、审计记录都应原样恢复。

## 文档

第 31 节提供天气、科技日报和 GitHub 日报三个可部署的 Agent。配置、启动和验收见 [业务 Demo 快速开始](examples/lesson31/README.md)。

| 文档 | 内容 |
| --- | --- |
| [docs/IndustryResearch.md](docs/IndustryResearch.md) | Agent OS 行业格局、Java 生态缺位与 SableOS 定位 |
| [docs/DemandAnalysis.md](docs/DemandAnalysis.md) | 需求、数据模型、里程碑与验收标准 |
| [docs/TechnicalSolution.md](docs/TechnicalSolution.md) | 架构、模块与接口，编码时的权威依据 |
| [docs/AiProgrammingGuide.md](docs/AiProgrammingGuide.md) | Spec-Kit 开发流程与 AI coding 协作方式 |
| [docs/sableos.md](docs/sableos.md) | 项目对外简介 |
| [docs/sable-labs.md](docs/sable-labs.md) | 社区背景 |

> 文档之间若出现修订不同步，以[《技术方案》](docs/TechnicalSolution.md)为准。

## 生态与标准

- [Model Context Protocol（MCP）](https://modelcontextprotocol.io/)：LLM 与外部工具、数据源连接的开放协议，工具生态的事实标准
- [Agent Skills](https://agentskills.io/)：Skill 的开放目录格式，SableOS 的 Agent 目录借其形态
- [Spring AI](https://spring.io/projects/spring-ai) / [Spring AI Alibaba](https://java2ai.com/)：LLM Provider 抽象与主流模型 connector，SableOS 的底层 LLM 调用层
- A2A（Agent2Agent）：面向 Agent 互操作的开放协议，用于跨节点 Agent 协作（路线图阶段三）

## 路线图

- **阶段一（当前）单机运行时内核**：五大核心能力，加上审批与沙箱、管理台、单次运行、断点续执行、费用估算和固定评测。配置即 Agent、多 Agent 并存、REST API、MCP 都已可用
- **阶段二（规划）底座分布式**：节点无状态化、状态外置、多副本部署，支撑更大规模与高可用
- **阶段三（愿景）跨节点 Agent 协作**：引入 Agent 通信底座、对接 A2A，让多节点上的 Agent 跨节点发现、委托、可靠异步协同
- **仍留在后续阶段**：多租户、SSO、人格库、知识库、飞书 / 企微 / 钉钉。审计查询、工具治理、管理台和 Actuator / Prometheus 已经在单机内核里

## 设计原则

- **底座优先于 Agent**：最重要的交付不是某个强大的 Agent，而是让任意 Agent 都能可靠运行的环境
- **配置即 Agent**：一个 Agent 由一份配置定义，而不是由代码写出
- **自实现核心，可控优先**：核心推理循环自己实现，底层模型协议适配复用成熟库，不重复造轮子
- **对接开放标准**：工具用 MCP、协作用 A2A、技能用开放格式，与生态协同
- **无状态实例，状态外置**：从单机平滑走向分布式的前提
- **安全是地基不是补丁**：工具来源受控、最小权限、强制沙箱、凭证不落地、全链路可审计
- **分阶段克制**：当前只做运行时内核的最小完备集，每次架构升级都用真实使用数据证明其必要性

## 参与贡献

SableOS 由 [sable-labs](docs/sable-labs.md) 社区发起——一个 AI coding 驱动的 AI 探索社区：用 AI 写代码、做设计、推进工程，把想法变成能跑的东西并开源出来。欢迎围绕 Agent 方向发起或加入项目。

当前处于阶段一（单机运行时内核）实现完成状态。贡献方式见 [CONTRIBUTING.md](CONTRIBUTING.md)。欢迎通过 Issue / PR 参与讨论与共建：

- 对设计文档提出问题与修正；文档之间出现修订不同步时，以[《技术方案》](docs/TechnicalSolution.md)为准
- 开发流程按 Spec-Kit 驱动（准备阶段产出宪章、spec、plan，按 user story 实施，每个 user story 结束后做一致性检查），见[《AI 编程指南》](docs/AiProgrammingGuide.md)
- 在本仓库工作的 AI coding agent 请先阅读 [AGENTS.md](AGENTS.md)（项目指南唯一维护处；[CLAUDE.md](CLAUDE.md) 只是指向它的入口）

## 许可证

[Apache License 2.0](LICENSE)。
