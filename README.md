<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="SableOS：Java 原生的私有 Agent OS" width="128">
</p>

<!-- markdownlint-enable MD033 MD041 -->

# SableOS

**一个目录定义一个 Agent，一个 JAR 运行多个 Agent。** SableOS 是用 Java 实现的单机 Agent 运行时。给 Agent 指定模型、指令和可用工具后，就能从终端、Web 或定时任务发起工作，在管理台检查会话、审批和调用记录。

[官网](https://wychmod.github.io/sableos/) · [下载 v0.2.0](https://github.com/wychmod/sableos/releases/tag/v0.2.0) · [快速开始](#快速开始) · [架构](#架构) · [验收与优先级](specs/060-single-node-release/acceptance-report.md) · [贡献](CONTRIBUTING.md)

**v0.2.0 单机内核**，JDK 21、Spring Boot 3.x、Apache 2.0。默认使用 SQLite 和本地工作区。外部模型、MCP 工具和通知会把相应数据发送到配置的服务，部署前请核对数据流向。多租户、SSO、分布式调度和企业 IM 入站仍在规划中。

## 快速开始

准备 JDK 21 和 Python 3.9+。Python 仅供自动验收使用。把 [Release](https://github.com/wychmod/sableos/releases/tag/v0.2.0) 中的 `sableos-boot-0.2.0.jar`、`verify.py` 和 `SHA256SUMS` 放在同一个空目录，按[下载校验说明](examples/quickstart/README.md)核对两个文件，然后运行下列命令。Windows 可将 `python3` 换为 `py -3` 或 `python`。

```bash
java -jar sableos-boot-0.2.0.jar --version
python3 verify.py sableos-boot-0.2.0.jar
```

脚本在临时目录运行内置 mock 模型，无需密钥。它检查一次 CLI 工具调用，启动回环 Web 服务，验证未授权请求返回 401、认证后能写入记忆，按会话核对 SQLite 模型与工具审计。成功时最后一行以 `PASS` 开头，随后关闭服务并清理临时工作区。真实模型质量和消息投递单列验收。

从源码构建时在仓库根目录执行，需 Maven 3.9 和 JDK 21。

```bash
mvn -B clean verify
python3 examples/quickstart/verify.py sableos-boot/target/sableos-boot-0.2.0.jar
```

想留下自己的工作区、打开管理台或换成真实模型，请按[手动部署与升级指南](examples/quickstart/README.md)操作。`init` 只创建目录，`profile create` 只生成骨架。默认 Provider 列表为空，需先登记与 `AGENT.md` 同名的 Provider，确认 Agent 加载成功后再用 `chat --profile <name>`。旧版 [v0.1.0](https://github.com/wychmod/sableos/releases/tag/v0.1.0) 不含这里的 `run`、`eval` 和检查点功能。

## 可以做什么

| 任务 | 入口与边界 |
| --- | --- |
| 交互与单次执行 | `chat` 交互，`run -a <name> -m <message> --output json2` 返回结构化终态。`--skill` 点名已绑定的 Skill，`--cost` 按配置估算费用，`--resume` 从符合条件的检查点恢复。 |
| 管理与集成 | `serve` 同时提供 [/admin/](http://127.0.0.1:8080/admin/)（含 Hook 规则 `/admin/hooks` 与运行详情 `/admin/operations`）、REST、运行事件 SSE 和 [Swagger UI](http://127.0.0.1:8080/swagger-ui.html)。`gateway` 当前同样启动 Web 和调度，未接入企业 IM。 |
| 定时工作 | 在 `AGENT.md` 中声明 cron，按注册名引用通知渠道。管理台可试跑、启停和查看历史。见[天气、科技和 GitHub 日报](examples/lesson31/README.md)。 |
| 审批、委派与审计 | 工具调用受授权和白名单约束，可挂起等待审批并在执行前复检。同 Agent 可委派只读工单，跨 Agent 与异步委派默认关闭。按运行、会话或 traceId 回查审计。 |
| 回归评测 | `eval --suite evals/suite-001/questions.yaml --agent <name>` 可与基线对照。须另外配置可读测试数据的 Agent 和工作区权限，见[题库说明](evals/suite-001/README.md)。 |

![管理台的实际审计查询画面，来自本地 mock 工作区](website/assets/img/console-audit.png)

## 架构

CLI、HTTP 与调度共享同一进程。加载器把 `.sableos/agents/<name>/AGENT.md` 解析为 Profile。运行时组装上下文和记忆，自研 ReAct 循环显式调用 Provider，工具由 ToolExecutor 调度，禁用 Spring AI 自动执行工具。模型调用写入 `llm_calls`，工具调用写入 `tool_invocations`。会话历史和长期记忆独立管理。

![SableOS 单机架构](docs/images/architecture.svg)

| 已交付模块 | 职责 |
| --- | --- |
| `cli`、`channel-cli`、`web` | Picocli 命令、终端交互、HTTP 接口与 Vue 管理台 |
| `core` | Agent 与 Skill 加载、运行协调、ReAct、上下文、审批、委派、检查点和调度 |
| `provider`、`tool`、`memory` | 显式模型映射、内置和 MCP 工具、应用层沙箱、长期记忆（Markdown / SQLite / Mem0） |
| `storage`、`boot` | JPA 和 Flyway 双轨迁移至 V22、依赖装配与可执行 JAR |

Agent 决定任务和权限，Skill 提供可复用的步骤和参考资料。公共 Skill 放在 `.sableos/skills/<name>/`，通过 Agent 的 `skills/` 下的受控相对软链接绑定。

![Agent 和 Skill 的关系](docs/images/docs-agent-vs-skill.svg)

更多细节见[技术方案](docs/TechnicalSolution.md)和[需求与验收目标](docs/DemandAnalysis.md)。管理台源码位于 `sableos-web/src/main/frontend/`，改动后需在该目录执行 `npm ci` 和 `npm run build` 并提交静态产物。Maven 打包时直接使用这些文件。

## 部署边界

- 默认绑定 `127.0.0.1`（需显式配置 `SERVER_ADDRESS` 才对其他主机开放）。默认 `enforced` 且令牌列表为空。会话和运行等受保护入口需要凭证，管理台的访问令牌保存在本机浏览器。固定控制台会话供已认证主体共享，运行归发起人。
- Agent 文件管理与白名单管理等接口需要部署层限制访问。白名单管理默认开启，可用 `SABLEOS_SANDBOX_ADMIN_ENABLED=false` 关闭。跨机访问前对整站加认证、TLS 和访问控制。应用层路径、网络、命令规则不能提供操作系统级隔离。
- 单机升级前停服并备份工作区和数据库。PostgreSQL 有配套迁移，当前的离线发布验证使用 SQLite。依赖扫描的已记录例外见[抑制清单](config/dependency-check-suppressions.xml)。

## 路线图

[P0 发布门槛、P1 待验与 P2 扩展](specs/060-single-node-release/acceptance-report.md)分开记录。真实收件、模型现场验证、性能与依赖升级优先跟进。人格库、知识库、飞书、企微、钉钉五个模块尚未建立。设计背景见[项目简介](docs/sableos.md)、[行业调研](docs/IndustryResearch.md)和[社区说明](docs/sable-labs.md)。

按 [Apache License 2.0](LICENSE) 发布。
