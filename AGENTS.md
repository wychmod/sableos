# SableOS 项目指南

> **本文件（`AGENTS.md`）是仓库内 AI coding agent 的唯一权威指南**，Claude Code、Codex、Cursor 等一律读这一份。`CLAUDE.md` 只是指向本文件的入口，不含任何项目内容 —— 两边冲突时以本文件为准，且只需维护本文件。
>
> v0.2.0 单机运行时有 9 个模块，双轨迁移到 V22。当前验收和优先级见 [060 发布清单](specs/060-single-node-release/acceptance-report.md)。历史批次包括第 16–31 节课件（`001`–`016`）、017–034 批次与 035–048 增量批次；017–034 的串行顺序、前置与迁移号看 `specs/ROADMAP-018-034.md`，**17/17 已于 2026-12-07 全部完成开发验收**（Flyway **V8–V20**）。035–048 全部**无新增迁移**（最高仍为 **V20**），**8/8 已于 2026-12-11 完成开发验收**（`mvn -B verify` **1896 Surefire + 8 Failsafe** 全绿，见 §10-B）。050–059 增量批次于 2026-12-13 交付：054 用 **V21**（`work_orders` 续派）、057 用 **V22**（`run_checkpoints`），其余无新增迁移（最高 **V22**）。批次内的验收口径按序号记在 §10-B 索引：022（V11）、023（V12）、024（V13）、025（V14）、026（无迁移）、027（V15）、028（V16）、029（V17）、030（V18）、031（无迁移）、032（V19）、033（无迁移）、034（V20）。人格库、知识库和三个 IM 渠道模块仍是目标，还没有建库。动手前先读本文档，再读对应源文档；不确定某个文件该放哪，先看第 3 章。

## 1. 项目是什么

SableOS 是一个**企业能完全掌控的、Java 原生的、私有可审计的 Agent OS（Agent Harness OS）**。核心阶段交付的是 Agent OS 的**运行时内核**，由五大核心能力构成：

1. **对接 LLM**：Provider 抽象，多 Provider 并存
2. **ReAct 循环**：自实现循环引擎，完全可控
3. **Memory 记忆**：会话记忆 + 长期记忆的分层体系
4. **Plugin Tool**：三档扩展方式接入工具
5. **Web Service**：REST API 对外集成

运行审计、审批复检、工具治理与管理台已经交付。多租户、SSO、完整 RBAC 和多节点协作仍在规划中。

> 行业定位与竞品空白见 `docs/IndustryResearch.md`；为什么在 Java 生态做这件事、社区背景见 `docs/sable-labs.md`。

## 2. 仓库现状

> v0.1.0 时，下面时间线里的 9 个模块已经是可运行的运行时。人格库、知识库和三个 IM 渠道仍然没有模块目录。第 16–31 节课件的规格与验收在 `specs/001-lesson16-provider/` ~ `specs/016-lesson31-demos/`，017–034 批次在 `specs/017-*` ~ `specs/034-*`（017 只有计划产物；022、029、032、033 无 `tasks.md` 但有 `acceptance-report.md`；018–021、023–028、030、031、034 的 `tasks.md` 与 `acceptance-report.md` 均已出，026 的 `tasks.md` 是「实现先于 tasks」的追溯性补录），串行进度见 `specs/ROADMAP-018-034.md`。

- 仓库当前包含：`docs/`（六份正式文档 + `TECH_DEBT.md` + `requirements/` + `reports/`，见第 3、4 章）、`design/` 设计留档、`website/` 线上站点、`examples/`（`lesson31` 业务 Agent 示例）、`README.md`、`CONTRIBUTING.md`、`LICENSE`（Apache 2.0）、`AGENTS.md`（本文件）、`CLAUDE.md`（指向本文件的入口），以及 **Maven 多模块工程**（2026-09-27 按 9 个模块初始化）：parent POM + core / provider / memory / tool / channel-cli / web / storage / cli / boot。`mvn clean package` 可通过，`sableos-boot` 产出可执行 fat JAR；管理台源码在 `sableos-web/src/main/frontend/`，`sableos-web/src/main/resources/static/admin/**` 是入库构建产物。
- **工程地基已于 2026-10-12 落地**（按 `sableos-init` skill 执行，提交链 `b37e5f4`→`1ac85d3` + `24dd3b8`）：依赖版本锁定、结构化日志、Actuator/Prometheus、虚拟线程、统一响应信封 + `GlobalExceptionHandler` + OpenAPI、四层质量门槛（见 5.3）、`ci.yml` 与本地钩子。
- **链路标识（traceId）已于 2026-10-14 落地**（提交链 `a206f1a`→`91505fc`→`2b3a691`）：`com.sableos.core.trace` 内核（W3C `traceparent` 解析 + 快照式跨线程传播）、web 侧 `TraceFilter`、boot 侧唯一 `TaskDecorator`、信封第 5 字段 `traceId`。审计表的 `trace_id` 列已随按节迁移落地（`db/migration/{sqlite,postgresql}/V1__llm_calls.sql`、`V2__tool_invocations.sql`；第三表 `sessions` 归 18 节）。
- 骨架按《技术方案》第 13 章第一周的 9 模块口径落地；第 10 章的 14 模块清单（多 persona / knowledge / 三渠道模块）在实施到对应能力时再补模块。各模块依赖按实施节奏补齐：storage 的 JPA / SQLite / Flyway 已就位，provider 的 Spring AI Alibaba 等随 US1 加入。
- `git` 仓库已初始化（main 分支）；**Spec-Kit 工作区已于 2026-10-05 就地初始化**（集成键 `qodercli`，配套 CLI `specify-cli` 1.0.13 锁版本），宪章 **v1.0.1**；技能装在 `.qoder/skills/` 与 `.claude/skills/`（同一套 `speckit-*` + `sableos-init` + `sableos-lesson-dev`）。Spec-Kit 产物按**一个 feature 一个目录**组织：第 16–31 节课件是 `specs/001-lesson16-provider/` ~ `specs/016-lesson31-demos/`，017 起按 PRD 编号（`specs/017-explicit-new-session/` ~ `specs/034-temporary-artifact-retention/`），每节含 spec / plan / research / data-model / contracts / quickstart / tasks.md（022、029、032、033 无 `tasks.md` 但有 `acceptance-report.md`；026 的 `tasks.md` 是「实现先于 tasks」的追溯性补录）；早期「三合一」试跑的 `specs/001-runtime-core/`（工程地基与链路标识的任务口径曾登记于此）已随 `17e2cfc` 移除，其事实状态见第 10 章。
- 文档在 2026-09-21 做过一次纯格式整理（统一标题层级、表格分隔符、引用块、列表空行），**内容与整理前逐字一致**，以当前版本为准。

## 3. 目录分工

> 三块对外资源是**源 → 文档副本 → 线上产物**的单向关系：同一个文件只在一处维护，不要两处各存一份。拿不准某个文件该放哪，按本表判断。

| 目录 | 放什么 | 不放什么 | 是否上线 |
| --- | --- | --- | --- |
| `website/` | **线上站点本体**：`index.html` + `assets/{css,js,img,fonts}`，Pages 的唯一入口 | 设计草稿、生成脚本、评审台 | ✅ 发布 |
| `design/` | **设计过程留档**：`assets/`（标识源文件、`make-*.py` 生成器、`logo-concepts/` 备选概念）、`preview/`（评审台 `index.html`、`audit.json` 校验原始数据）、`README.md` | 站点代码、`docs/` 文档正文 | ❌ |
| `docs/` | **文档语料**：六份正式 `.md` + `TECH_DEBT.md`（技术债台账）+ `requirements/`（需求/设计稿，非 Spec-Kit 产物）+ `reports/`（本地生成物，见第 9 章）+ `images/`（文档内嵌图，见第 4 章） | 站点代码、设计源文件 | ❌ |
| `sableos-*`（9 个） | Maven 模块，各自只有 `pom.xml` + `src`；模块职责见第 7 章 | 文档、设计资产、生成脚本 | ❌ |
| `sableos-web/src/main/frontend/` | **管理台源码**（Vue + Vite）；改完必须手工 `npm ci && npm run build`，产物写入 `sableos-web/src/main/resources/static/admin/**`（入库构建产物，`mvn package` 不重建） | 构建产物、设计资产 | ❌（产物随 jar 发布） |
| `examples/` | 业务 Agent 示例（`lesson31/`：Agent、skills、配置样例与 `prepare.py`） | 站点代码、模块代码 | ❌ |
| `.github/workflows/` | CI：`pages.yml`（发布 `website/` 到 Pages + 站点健全性校验）、`ci.yml`（`mvn verify` 质量门禁 + 独立 depcheck 聚合） | 业务代码 | — |
| `.specify/` | **Spec-Kit 工作区**：`memory/constitution.md`（宪章）、`templates/`、`scripts/bash/`、内置 SDD 工作流与集成配置 | 应用代码、设计资产 | ❌ |
| `.qoder/skills/` | Spec-Kit 生成的 `speckit-*` 技能（Qoder IDE 1.24+ 扫描此目录，以 `/speckit-<command>` 调用） | IDE 本地状态（`.qoder/` 下除 `skills/` 之外的一切已在 `.gitignore` 排除） | ❌ |
| `.claude/skills/` | 与 `.qoder/skills/` 同一套技能（`speckit-*` + `sableos-init` + `sableos-lesson-dev`），Claude Code 侧入口 | IDE 本地状态 | ❌ |

顶层文件：`pom.xml` 是聚合 POM，`README.md` 对外，`CONTRIBUTING.md` 是对外协作约定，`LICENSE` 为 Apache 2.0，`AGENTS.md`（本文件）是对内的唯一权威指南，`CLAUDE.md` 只做指向；工程门槛配套：`.editorconfig`、`.githooks/`（git 原生钩子）、`.pre-commit-config.yaml`（框架版，二选一）、`config/dependency-check-suppressions.xml`（漏洞抑制，无 notes 不许抑制）。

**三处都可能出现"图"，用途不同，不要混：**

| 位置 | 是什么 | 谁引用 |
| --- | --- | --- |
| `design/assets/` | 标识**源文件**（SVG 母版）与生成器 | 维护者改标识时重跑脚本 |
| `docs/images/` | 文档内嵌用**副本** | `docs/*.md` 里的图片引用 |
| `website/assets/img` | 线上页面用**产物**（`favicon.svg`、`og-cover.png`、`logo-512.png` 等） | `website/index.html` |

生成方向单向，不要反向改：

```text
design/assets/make-fonts.py   ->  website/assets/fonts/*.woff2
design/assets/*.svg           ->  docs/images/*.svg     （文档内嵌副本）
design/assets/*.svg           ->  website/assets/img/*  （线上产物）
```

两条硬规则：

- **改 `website/**` 会触发线上部署**（`pages.yml` 的 `paths` 含 `website/**`），所以设计草稿、过程文件、`make-*.py` 一律不要放进去。
- **`website/` 必须保持零外部请求**（字体图标自托管、不引 CDN），工作流里的健全性校验会拦截外部 CDN 引用与缺失资源。

设计主张、资产清单、评审台用法、部署与 `github-pages` 环境坑见 `design/README.md`。

## 4. 文档地图与阅读顺序

写代码前按下列顺序读；只改文档时，先确认要改的是哪一份。

| 文档 | 回答的问题 |
| --- | --- |
| `docs/IndustryResearch.md` | Agent OS 是什么、业界做到了什么、SableOS 的定位 |
| `docs/DemandAnalysis.md` | 做什么：需求、数据模型、里程碑、验收标准 |
| `docs/TechnicalSolution.md` | 怎么做：架构、模块、接口，**编码时的权威依据** |
| `docs/AiProgrammingGuide.md` | 怎么开发：Spec-Kit 流程、AI coding 协作方式 |
| `docs/sableos.md` | 项目对外简介（叙事向） |
| `docs/sable-labs.md` | 社区背景（叙事向） |
| `docs/TECH_DEBT.md` | 有意暂缓的实现问题台账（TD-001~TD-004）：每条带验收判据与自检命令，动相关实现前先查 |
| `docs/requirements/` | 需求与设计稿（白名单管理接口、工具能力补强），不是 Spec-Kit 产物，进实施时作为 `specify` 的输入 |

> 文档之间若出现修订不同步，**以《技术方案》为准**——《AI 编程指南》自己也声明"以最新技术方案为准"。

## 5. 硬约束（必须遵守）

### 5.1 关键技术决策（非协商）

| # | 约束 | 说明 |
| --- | --- | --- |
| 1 | JDK 21 + Spring Boot 3.x 单体应用 | Maven 多模块，单二进制部署；虚拟线程处理高并发 |
| 2 | 五大核心能力优先 | 核心阶段只交付运行时内核，治理层放扩展阶段 |
| 3 | **自实现 ReAct loop** | 不依赖 Spring AI 的 Agent 抽象 |
| 4 | **Spring AI 只用一半** | 只用 Provider 抽象、协议转换、`@Tool` schema 生成；**禁用自动 tool 执行**，tool 调度完全由 `ReActLoop` + `ToolExecutor` 控制 |
| 5 | Plugin Tool 三档接入 | 主推 SKILL.md + MCP 零代码方式 |
| 6 | SQLite + Spring Data JPA + `MEMORY.md` 文件 | 审计表 `tool_invocations` 和 `llm_calls` **核心阶段就落库**，不是只放日志；表结构唯一权威是 Flyway 双轨目录 `db/migration/{vendor}/`（SQLite 默认档），禁止 `ddl-auto` 改结构 |
| 7 | Sandbox 接口先行 | `Sandbox` 抽象 + `WhitelistSandbox`（应用层 Path/Pattern 白名单）；**不用 `SecurityManager`**（JDK 17 起废弃、JDK 21 已不可用） |
| 8 | Provider 显式映射 | 维护 provider name 到 `ChatModel` 的显式映射，**不用类型扫描** |

### 5.2 AI agent 最容易被写错的点

| 问题 | 正确做法 |
| --- | --- |
| 用了非 JDK 21 特性 | 强制要求 JDK 21 |
| 改了 ReAct 实现方式（依赖 Spring AI 自动执行） | 自实现，tool 被调两次时立刻查这里 |
| 启用了 Spring AI 自动 tool 执行 | 必须禁用，见 5.1 表第 4 条 |
| 把 Tool 又拆成多模块 | 应该合并为一个 `sableos-tool` 模块 |
| Provider 用类型扫描 | 必须用显式 provider name 映射 |
| `AgentLoader`/`AGENT.md` 当成 Tool | Agent 目录归 `ContextLoader`，在 core 模块里 |
| 审计表没落库 | `tool_invocations` 和 `llm_calls` day one 写入 |
| 在 `synchronized` 里做阻塞调用（JDBC / LLM / 文件 / MCP） | JDK 21 会把虚拟线程**钉住**在载体线程上，高并发直接失效；这类锁改用 `ReentrantLock`（JDK 24 才修复该问题，本项目锁定 JDK 21） |
| 指望子线程继承 MDC / 用 `InheritableThreadLocal` 兜底 traceId | logback 1.5.x 的 MDC 是普通 `ThreadLocal`，虚拟线程子任务必为空；跨线程一律 `TraceContext.snapshot()` 显式传播（提交时捕获、运行时安装、finally **恢复**目标线程原状态） |
| 再注册第二个 `TaskDecorator` bean | `SimpleAsyncTaskExecutorBuilder` 用 `getIfUnique()`，多于一个即**静默失效**（`@Async` 全链路丢 traceId 且无任何报错）；全容器只允许 `ObservabilityConfig` 那一个 |
| 用 `UUID.randomUUID()` 生成 traceId | 它走共享静态 `SecureRandom`，高并发虚拟线程下是竞争点；用 `TraceIds`（`ThreadLocalRandom` 生成 32/16 位 hex） |

### 5.3 工程质量门槛（已接入 `mvn verify`，2026-10-12 起生效）

| 关卡 | 工具 | 拦截方式 |
| --- | --- | --- |
| 格式 | Spotless + google-java-format | 绑 `validate`，格式违规即挂；本地先跑 `mvn spotless:apply` 自动修 |
| 编码规约 | 阿里 P3C（8 个 `ali-*` ruleset，挂 PMD 6.55） | `mvn verify` 拦截 |
| 兜底风格 | Checkstyle（`google_checks`，只拦 error，含测试代码） | 绑 `validate` |
| 安全 | SpotBugs（effort Max / threshold Low）+ Find Security Bugs | 有 BugInstance 即失败（含测试代码） |
| 依赖 CVE | OWASP Dependency-Check（`failBuildOnCVSS=8`） | 本地默认 `-Dowasp.skip=true` 跳过；CI 独立 job 用 `-Dowasp.skip=false` 强制跑（本地实测受限，见下方结论） |

- 提交前钩子在 `.githooks/`：启用一次 `git config core.hooksPath .githooks`（或改用 pre-commit 框架读 `.pre-commit-config.yaml`，二选一）；紧急跳过 `SKIP_SABLEOS_HOOKS=1 git commit ...`。**仓库默认不启用钩子（`core.hooksPath` 未设置）**，新环境先启用再开发。
- 写 Java 的节奏：改完 → `mvn spotless:apply` → `mvn -q -B verify` 全绿再提交；CI 任一关卡不过即红、禁止合并。
- **报测试数一律读 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性，不要汇总 `.txt`**：surefire 对含 `@Nested` 的类只把嵌套用例写进外层类的 `.xml`，外层 `.txt` 摘要写 `Tests run: 0`，嵌套部分不另生成 `.txt`。2026-12-08 实测差 58 项（`WhitelistRulesTest` 42 + `Mem0MemoryStoreTest` 7 + `ThreeBackendCompatibilityTest` 9），按 `.txt` 汇总得 1596、按 `.xml` 得 1654，前者是错的。Maven 自己打印的 `Results: Tests run: N` 行与 `.xml` 口径一致，也可直接引用。**当前基线（050–059 批次合并后，2026-12-14）：Surefire 2316 + Failsafe 8，0 失败、skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`）。**
- 两个已踩过的坑（勿回退）：`GlobalExceptionHandler` 的 CRLF 净化必须保持 `String.replaceAll("[\r\n]", "_")` 形态（findsecbugs 只认这种写法，换 `Pattern/Matcher` 会挂 SpotBugs）；升级 `org.webjars:swagger-ui` 时必须同步 `application.yaml` 的 `springdoc.swagger-ui.version`（值是 `@swagger-ui.version@`，构建期从父 POM 过滤注入；不同步会因 springdoc 探测失败回落内置版本，导致 `/swagger-ui/**` 404）。
- depcheck 本地可行性实测（2026-10-12）：NVD 镜像经 IPv6 可连通、数据可下载，但全量首更新出现文件传输中途截断（如 `nvdcve-2012.json.gz` 仅收 2.97/4 MB）与连接停滞（进程 10+ 分钟零进展），且单个辅助文件（`.meta` / RetireJS）下载失败即整体 `UpdateException`；强制 IPv4 反而完全超时。结论：**本地依赖 CVE 首跑不可靠，以 CI 独立 job 为权威门禁**；确需本地跑时，先在有稳定网络的环境预热 Maven 本地仓库的 `dependency-check-data` 目录后再执行。
- **Boot 3.5 线已 EOL（OSS 支持止于 2026-06-30，3.5.16 为终版），BOM 不再出安全补丁，依赖 CVE 修复只能手动覆盖**：可修构件走父 POM 属性覆盖（先例：`tomcat.version=10.1.61`、`jackson3.version=3.1.7`；覆盖前到 Maven Central 核验目标版本存在且跨过全部已知 CVE 修复线，Boot 3.5 的 Tomcat 10.1.x / Jackson 3.0.x 均有后续线内补丁可跟）。spring-framework 6.2.x 的 6 条 CVSS≥8 CVE（2026-08~09 披露）在 OSS 线**无修复版**（修复仅存在于 6.2.20 商业版与 Boot 4 的 7.0.9），已按规范写入抑制（`config/dependency-check-suppressions.xml`）。2026-10-14 决策：短期留在 3.5.16，Boot 4.x 迁移另排期（见第 10 章）。
- 响应信封是 **5 字段契约**（`code` / `message` / `data` / `timestamp` / `traceId`）：增删字段必须同步 `sableos-web/src/main/java/com/sableos/web/common/ApiResponse.java`、`ApiResponseTest` 与本条口径（本契约的活锚点即本条与代码/测试；原 `specs/001-runtime-core/contracts/http-api.md` 已随 `17e2cfc` 移除），否则 `/speckit-analyze` 报漂移；`traceId` 为 null 时也要输出（信封形状恒定，**不加** `@JsonInclude(NON_NULL)`）。任何**用户可控字符串**（含入站 `traceparent` / `X-Trace-Id` 头）入日志前一律先 `replaceAll("[\r\n]", "_")` 净化（同 CRLF 那条，勿改 `Pattern/Matcher` 形态）。
- MDC 输出的 5 个键（`traceId` / `spanId` / `sessionId` / `profileName` / `channel`）在 prod 档走 `LogstashEncoder` 的 `includeMdcKeyName` **白名单**——漏列即该字段在 JSON 里静默消失而 dev 档正常，是最难查的一类故障；新增 MDC 键必须同步补白名单（勿改用 `includeMdc=true`，白名单能防敏感值混入，见 A-03）。
- **勿「顺手修掉」`TraceIds` 上的 SpotBugs 抑制**：它用 `ThreadLocalRandom` 生成 trace-id/span-id，并对 findsecbugs 的 `PREDICTABLE_RANDOM` 做了**方法级定点抑制**（带 `justification`）。改成 `SecureRandom` 会引入更严重的问题——其 `nextBytes` 在 `synchronized` 内做阻塞 IO，在 JDK 21 会钉住载体线程，而这是每请求热路径；且 trace-id 非安全凭证（入站本就接受客户端提供的头）。撤销条件与完整理由见该抑制标注处的 `justification`（`sableos-core/src/main/java/com/sableos/core/trace/TraceIds.java`，原 `specs/001-runtime-core/research.md` D-14 已随 `17e2cfc` 移除）。`spotbugs-annotations` 以 `provided` 进父 POM 的 `dependencyManagement`，**只允许**用于确证误报的方法级定点抑制且必须写理由。
- 同类勿改：`TracedExecutorService` **继承 `AbstractExecutorService`** 而非 `implements ExecutorService`——后者会触发阿里 P3C `ServiceOrDaoClassShouldEndWithImplRule` 误报（它把 JDK 接口当成项目 Service 接口），且继承后 `submit`/`invokeAll`/`invokeAny` 都经由被包装的 `execute`，一处即覆盖全部提交入口。

## 6. 核心领域概念

- **一个目录 = 一个 Agent**：`.sableos/agents/<name>/AGENT.md`，frontmatter 是运行配置（派生为底座认识的 `Profile`），正文是任务指令；可选 `skills/` 软连接、`scripts/`、`REFERENCE.md`。
- **Skill 绑定用相对软连接，不写 frontmatter**（项目约定，见本节与 `.sableos/`；宪法 v1.0.1 尚未收录该条，若拟升格为宪章条款须由项目方另行修订，AI agent 无权自改宪章）：公共 Skill 存 `.sableos/skills/<name>/`，Agent 在自身 `skills/<name>` 下建受控相对软连接选择可见集合，**软连接集合是唯一绑定真相源**；删除被引用的 Skill 默认拒绝并返回引用 Agent。
- **通知渠道按全局注册名引用**：渠道存 SQLite 全局注册表，`AGENT.md` 正文按名引用，frontmatter **不含** `notify_channels` 字段。
- **核心阶段 `schedules` 只写在 `AGENT.md` frontmatter**：跟着进程启动注册，改 cron 需重启；API 增删改 cron 定义属扩展阶段。

## 7. 模块与范围

SableOS 的目标清单以《技术方案》第 10 章为准，共 14 个模块。v0.2.0 已交付其中 9 个（`core`、`provider`、`memory`、`tool`、`channel-cli`、`web`、`storage`、`cli`、`boot`）。下表里的 `persona`、`knowledge` 和三个渠道模块还没有对应目录：

| 模块名 | 职责 |
| --- | --- |
| `sableos-core` | 核心抽象与接口：`SableTool`、`Session`、`Profile`/`Persona`、`ContextLoader`、`AgentLoader`、`ReActLoop`、`PromptBuilder`、`ToolExecutor`、`AgentService`、`AgentScheduler`、`AgentLifecycleService` |
| `sableos-persona` | 人格库（025）：12 个内置预设 + `.sableos/personas/` 自定义人格 CRUD，只做 copy-in 模板复制 |
| `sableos-provider` | 核心能力一：`ProviderService`、Function Calling 适配、Provider 配置 |
| `sableos-memory` | 核心能力三：`MemoryService`、`LongTermMemory`、`MemoryTools` |
| `sableos-knowledge` | 知识库（014）：解析/切分/向量化流水线、双路召回 + RRF、`ChunkStore`、`KnowledgeTools` |
| `sableos-tool` | 核心能力四：内置 Tool、`McpClientService`、`ToolRegistry`、`Sandbox` + `WhitelistSandbox`、`NotifyChannelAdapter`（三合一模块） |
| `sableos-channel-cli` | CLI Channel：`CliChannel`、`sableos chat` |
| `sableos-channel-feishu` | 飞书入站渠道（017）：长连接收事件、出站过沙箱、自动重连 |
| `sableos-channel-wecom` | 企微入站渠道（对称飞书） |
| `sableos-channel-dingtalk` | 钉钉入站渠道（对称飞书/企微） |
| `sableos-web` | 核心能力五：REST、SSE、管理台、OpenAPI 文档 |
| `sableos-storage` | 持久化层：SQLite、`SessionRepository`、`ToolInvocationRepository`、`LlmCallRepository` |
| `sableos-cli` | 命令行入口：Picocli、14 个叶命令（`run` / `eval` / `chat` / `serve` / `gateway` / `init` / `status` / `profile list·create·show·delete` / `provider list` / `tool list` / `session list`，以 `SableOsCli` 的 `subcommands` 为准，**没有 `agent import`**）、`ConfigLoader` |
| `sableos-boot` | Spring Boot 启动模块：主类、自动配置、依赖聚合 |

范围与边界约定：扩展阶段加新 Channel 或新 Tool 实现**只加新模块不改 core**；入站渠道契约与共享编排（`InboundChannelAdapter`、`InboundMessageService`、`ChannelConfigLoader` 等）在 `sableos-core/channel/`，知识库契约在 `sableos-core/knowledge/`（依赖倒置）。

## 8. 开发流程（Spec-Kit 驱动）

主体开发**不直接写代码**，按 Spec-Kit 流程走：

1. 准备阶段：`specify init` 初始化工作区，产出 `constitution.md`（宪章）与首个 feature 的 `spec.md` / `plan.md`。工作区已于 2026-10-05 就地初始化（集成键 `qodercli`，`specify-cli` 锁 1.0.13，技能以 `/speckit-<command>` 调用），宪章 **v1.0.1**；此后演进为**逐节课件一个 feature**（`specs/001-lesson16-provider/` → `specs/002-lesson17-react/` → …），每节走 specify → clarify → plan → checklist → tasks（固定软停点）→ analyze → implement；工程地基由 `sableos-init` skill 先行落地。
2. 实施阶段：按依赖顺序实施 5 个 user story（US-5 Web Service 因依赖前四个能力排最后，但重要性很高）。
3. **每个 user story 结束后必跑 `/speckit.analyze`**：检查 constitution + spec + plan + tasks + 代码是否一致，发现漂移立刻修正，不能省。
4. **每个 user story 完成后打 git commit**，方便随时回退到稳定状态。
5. **不允许 AI agent 自己修改 constitution**；发现 AI 生成代码偏离宪章时，让它重读 constitution 纠正。
6. 跨 task 上下文丢失时，回去读 `spec.md` + `plan.md` + 最近的代码，别凭印象接着写。
7. **顺延项（`【顺延·XX 节后】`）在后续章节被回收时，必须回到原 section 的 `tasks.md` 补勾并写明回收落点**，例如：

   ```markdown
   - [x] T009 [US3] 【顺延·24 节后】实现 `NotifyTools`（…）
     - **回收记录（2026-11-01 复核）**：已由 [005 T027](../005-lesson20-tool/tasks.md) 落地；`enforce` 在 `NotifyTools.java:100`、`send` 在 `:101`。
   ```

   并在原 spec 的 `acceptance-report.md` 里注明“第二批 harness 已回收”及其实跑结果。

   > **为什么必须做**：`tasks.md` 的勾选状态是复查时判断“这节到底做完没有”的唯一依据。顺延项不补勾，后续复查会把已完成的工作误判为未完成（`004` 的 T009/T010、`011` 全节、`014` 全节都实际踩过这个坑）；补勾而不写回收落点，则下次复核又要重新追一遍来源。

## 9. 改 `docs/` 时的格式约定

六份文档已统一到同一套 Markdown 风格，改动时保持：

- 章节标题用阿拉伯数字（`## 1.`、`### 3.2`），不用 `## 一、`。
- 标题、列表、表格、围栏代码块前后留空行。
- 表格分隔行统一为带空格的 `| --- | --- |`，不用紧凑写法。
- 文档内不用水平分割线（`---`）做视觉切分；分卷分隔符（`# 第 X 部分`）除外。
- 整段导语用引用块（`>`），不要裸段落。
- 强调型小节用 `####` 标题，不要用加粗行当标题。

提交前跑一遍 lint（只允许行内长与多 H1 两类豁免）：

```bash
npx -y markdownlint-cli --disable MD013 MD025 -- *.md
```

> **豁免**：`docs/study/`（课件走读 / 学习笔记）与 `docs/reports/`（本地改动分析等生成物）不受本节约束、不跑上面的 lint，且已在 `.gitignore` 中（只留本地、不入库）。`docs/` 根目录的六份正式文档仍按本节执行。
>
> **未纳入 lint 的入库文档**：`docs/TECH_DEBT.md` 与 `docs/requirements/` 已在库但目前**不适用**本节格式约定（前者用了 `---` 分割线，后者是需求/设计稿）；要纳入须先整改再改本条。另外 `/docs/reports/` 虽在 `.gitignore`，`SableOS-阶段一待办与-PRD-核查.md` 已被 track，忽略规则对它不生效。

## 10. 已知待办与文档漂移

> 三层：**A. 未完成项**；**B. 已落地索引**（细节在 `specs/`）；**C. 硬约定**——踩坑才写下的护栏，**改动前必读，别因为"像历史记录"就删**。

### A. 未完成项及回收记录

优先级以 [060 发布清单](specs/060-single-node-release/acceptance-report.md) 为准。以下保留历史问题及回收依据。

| 事项 | 状态与口径 |
| --- | --- |
| 架构/流程图 | `docs/*.md` 的 12 处引用（`TechnicalSolution.md` 11 + `sableos.md` 1）已全部可解析。**2026-12-08 修正**：此前记录「`architecture.svg` / `docs-agent-vs-skill.svg` / `logo-horizontal-dark.svg` 三个无引用」是**误判**——前两个被根目录 `README.md` 引用（`:81`、`:64`），只查了 `docs/` 没查根 README；已保留。`logo-horizontal-dark.svg` 的 `docs/images/` 副本确实无引用（源文件与预览在 `design/assets/`），已删除。 |
| 文档修订不同步 | 目标 14 模块、v0.2.0 已交付 9 个。`AiProgrammingGuide.md` 里「第一周骨架 9 个模块」是历史口径，不是第 10 章的目标数。CLI 子命令以代码为准（14 个叶命令，见第 7 章）。三个业务 Agent 以第 31 节为准。长期记忆三档（Markdown / SQLite / Mem0）都有实现；Mem0 的外部服务联通仍是可选验收。**2026-12-10 修正**：`029` / `030` / `031` 的 `spec.md` 曾写 `Status: Draft`，但它们各有 2026-12-06 的验收报告、§10-B 也已登记为已交付——**三处文档自相矛盾**，现已统一为 `Implemented` 并删掉重复的「完成状态」行；`016-lesson31-demos` 缺 `Status` 字段，已补。**判据**：`spec.md` 的 `Status` 与「有无 `acceptance-report.md`」必须一致，扫描命令见本节说明。 |
| 022 审批取消留痕缺口 | **2026-12-10 已修（原 2026-12-08 登记的三处）**。① `ToolExecutor.executeApproved`：取消 / 超时改为先 `closeInteraction(PRE_EXEC, NONE, "RUN_CANCELLED")` + `auditedFailure`，再由 `throwIfCancellationSignal` 还原 `RunCancelledException` / `RunTimedOutException`——审计与交互行都留痕，且运行终态仍归 `AgentService` 判（不能改成返回失败结果，那会让 ReAct 走失败分支、终态错）。② `onRunCancelled` 在原有 PENDING CAS 之后再扫 `findApprovedPreExecByRunId`，把已批准未执行的请求收成 `NONE / RUN_CANCELLED`。③ `reconcileOnStartup` 新增 `reconcileExpiredApprovedPreExec`，按 `expiresAt` 收口过期仍未执行的批准请求为 `APPROVAL_EXPIRED_BEFORE_EXEC`（**未过期的行不碰**，留给正常执行路径），单批上限 200。三处都用带前置条件的条件更新，赢不到即视为已被并发处理，不重试。用例：`ToolExecutorApprovalTest` 的取消 / 超时两条已从「不钉现状」改为断言 close + 审计；`DispatchingReconciliationTest` 新增 3 条（取消收口、过期收口、未过期不动）。 |
| 022 验收留证缺口 | **2026-12-08 已收口**：TC-022-02 / 03 由 [040](specs/040-approval-recheck-evidence/spec.md) 补齐——`ToolExecutorApprovalTest` 2 → 15 条，覆盖挂起目标五字段与载荷往返、授权撤销、漂移三态与重审、沙箱拒绝、`[DENIED:CANCELLED]` / `[DENIED:TIMED_OUT]`，每条断言零执行 + 至少一条失败审计。TC-022-06 由 `InteractionRestartReconciliationIT` 覆盖（未打 integration tag）。报告正文的 `DefaultInteractionServiceImplTest` 是笔误，实际类名为 `DefaultInteractionServiceTest`。 |
| 管理台运维面缺口 | **2026-12-10 复核：已全部收口，本条仅留作历史记录。** 通知渠道、沙箱白名单、记忆条目、审计查询四页均已落地（`NotifyChannelsPage.vue` / `SandboxWhitelistPage.vue` / `MemoryPage.vue` / `AuditPage.vue`，路由共 12 条）；按会话与按 `traceId` 的审计 API 已有（`AuditQueryApiController:87` / `:142`）；会话搜索分页与助手消息 Markdown 渲染（零依赖、无 `v-html`）均已接入。原缺口登记见 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.1 / §6.3 / §6.4。 |
| Boot 4.x 迁移 | 3.5.16 是 Boot 3.5 OSS 线终版，Spring Framework 6.2.19 的 6 条 CVSS≥8 CVE 在 OSS 线**无修复版**，过渡期以抑制放行（5.3 节，**抑制移除条件 = 迁移落地**）。须联动 Spring AI 1.1.x→2.x、springdoc 2.8→3.x、JUnit 6，单独排 Spec-Kit 任务，**勿在业务 task 里顺手升级**。 |

### B. 已落地索引

| 节 | feature | 一句话 |
| --- | --- | --- |
| 工程地基 | `sableos-init` skill | 依赖锁定、结构化日志、Actuator/Prometheus、虚拟线程、信封 + `GlobalExceptionHandler` + OpenAPI、四层门槛（5.3）、`ci.yml`；`b37e5f4`→`1ac85d3` + `24dd3b8` |
| 链路标识 | — | `com.sableos.core.trace` 内核、`TraceFilter`、boot 唯一 `TaskDecorator`、信封第 5 字段；`a206f1a`→`91505fc`→`2b3a691` |
| 16–20 | `001-lesson16-provider` ~ `005-lesson20-tool` | Provider 抽象、自实现 ReAct、CLI、通知抽象、Plugin Tool 子系统 |
| 22 / 24 | `006-memory-service-backends` / `007-lesson24-sandbox` | 长期记忆多后端；Sandbox 三类校验 |
| 25 / 26 | `009-lesson25-scheduler` / `010-lesson26-web-service` | 定时调度（内存 cron）；Web Service 门面 |
| 27 / 28 | `011-lesson27-human-trigger-flow` / `012-lesson28-scheduler-subsystem` | 人推链路串联与对账 harness；定时子系统 + 通知渠道注册表（V6/V7） |
| 29 / 30 | `013-lesson29-pluggable-agent` / `014-lesson30-dynamic-agent` | 插件化 Agent；动态管理 Agent（三条录入路径殊途同归） |
| 018 流式输出 | `018-live-run-events` | 运行模型 + SSE 事件 + 最小认证 + 审计 runId 关联；Flyway **V8** |
| 019 上下文预算 | `019-context-budget` | 预算驱动上下文组装 + 工具结果引用回查 + 版本化会话摘要；Flyway **V9** |
| 020 消息与能力 | `020-provider-message-capabilities` | 原生多角色消息与工具配对 + 能力注册表前置门禁 + 缓存三态用量与 `FinishReason`；Flyway **V10** |
| 021 工具治理 | `021-tool-discovery-concurrency` | 执行期授权交集 + 按需发现与会话隔离 + 只读有界并行与写屏障；**无新增迁移**（复用 V8） |
| 022 Web 提问与审批 | `022-web-interaction-approval` | 提问挂起 / 答复恢复原运行 / 批准后执行前复检 / 拒绝·超时·重复决策幂等 / 重启对账；Flyway **V11**（`run_interactions` 表 + `runs.waiting_request_id` / `runs.suspended_state_json`）；已出 `acceptance-report.md`（无 `tasks.md`） |
| 023 受控子 Agent 委派 | `023-controlled-agent-delegation` | 同 Agent 只读同步工单（depth=1）、独立子会话 / 子运行、三方权限交集 + 只读硬过滤、父子预算共享、022 父会话交互路由、审计按子 `runId` 对账；Flyway **V12**（`work_orders`）；**跨 Agent / 异步默认关闭；并行写入开启时每张含写工具的工单绑定 025 任务工作区，拿不到即 `WRITE_REQUIRES_TASK_WORKSPACE` 拒绝**（2026-12-08 修正：该门禁此前只有定义、无读取分支）；**2026-12-05 验收**（`mvn -B clean verify` 977 项全绿） |
| 026 CLI 与会话体验 | `026-cli-interactive-experience` | 会话搜索分页 + 交互选择继续、CLI 运行进度渲染、终端问答与快捷命令授权；**无新增迁移**；代码随 PR #31 并入 `main`，**2026-12-05 验收**（补齐 8 组缺失自动化用例后 `mvn -B clean verify` 927 项全绿，验收报告与追溯性 `tasks.md` 已出） |
| 024 任务清单与团队协作 | `024-persistent-team-tasks` | 会话清单持久化（`todo_write` 契约零变化，跨重启恢复、归档按权回看）+ 共享团队任务（稳定 `taskId`、DAG 前置依赖与判环、任务级 `version` 乐观 CAS、`team_task_audit` 幂等键唯一索引、018 身份 + 范围角色对象授权、023 工单 / 018 子运行对账视图）；Flyway **V13**（`session_todos` / `team_tasks` / `team_task_dependencies` / `team_task_audit`）；**2026-12-05 验收**（`mvn -B clean verify` 1046 项全绿） |
| 025 文件编辑保护、预览与回退 | `025-safe-file-changes` | 受保护提交器（双层锁 + `NOFOLLOW_LINKS` 实路径重解析 + 边界二次校验 + `FileVersion` 与 022 审批三元组锁内复核 + 写前快照 + 平台受保护落盘）、版本校验模式决策（新建 / 无人值守覆盖 / 显式版本检查 / 交互先读后写）、按运行预览与回退（冲突保留、快照过期、幂等、逆序、双审计）、任务隔离工作区（普通目录 + 条件式 Git worktree、活动引用与未提交改动清理拦截）；Flyway **V14**（`file_change_records` + `task_workspaces`，含活动根部分唯一索引与 `(run_id, change_seq)` 唯一索引）；**2026-12-05 验收**（评审整改后 `mvn -B clean verify` 1125 项全绿） |
| 027 自动记忆候选与按需召回 | `027-memory-candidates-recall` | 终态后有界异步提取（门闩隔离、PREFLIGHT / 非 COMPLETED 硬排除、独立 `llm_calls` 审计回填）、人工审核与两阶段确认（`PENDING → WRITING(PRE_SUBMIT → SUBMITTING) → APPROVED`，去重与安全重试）、`PENDING_RECONCILIATION` 探针三态对账与启动收敛、按需召回（相关 × 时效 × 来源打分、CORE 永不截断 + 过期标 `[已过期·待复核]`、ARCHIVAL 过期 / 作废排除、Agent 隔离）、三档后端元信息（Markdown 行尾 `<!-- sableos:mem {...} -->` / SQLite V15 列 / Mem0 `metadata`）与授权作废；Flyway **V15**（`memory_entries` 扩 7 列 + `correlation_id` 部分唯一索引；`memory_candidates` 表）；**2026-12-05 验收**（评审整改后 `mvn -B clean verify` 1197 项全绿） |
| 028 Skill 分发与远端 MCP | `028-skill-distribution-remote-mcp` | Skill 包导入（zip / JSON / multipart）与静态校验（路径穿越、zip bomb、POSIX 软链、体积与文件数上限、frontmatter 与名字一致性）、单 `ACTIVE` 版本与 `(name, version)` 唯一、引用中删除保护（409 + `boundAgents`）、按需披露 `load_skill_body`（`ContextLoader.readBoundSkillBody` 强校验软链归属与越界、零脚本执行）、远端 MCP（Streamable HTTP + stdio 共存、凭据只存 `env:` / `config:` 引用、分服务状态快照、失联摘除工具、双道沙箱门 + `Redirect.NEVER`）；Flyway **V16**（`skill_packages` + `mcp_server_configs`）；**2026-12-05 验收**（评审整改后 `mvn -B clean verify` 1267 项全绿） |
| 031 Agent 配置和依赖诊断 | `031-agent-config-diagnostics` | 只读诊断 `GET /api/v1/agents/{name}/diagnostics`：先认证 → 名称校验 → `requireAgentAdmin` → 读 Profile，403 与目标存在与否无关；磁盘定义四重实路径校验并对照 `MATCHES_REGISTERED` / `PENDING_RELOAD` / `MISSING` / `INVALID` / `UNKNOWN`；Provider 复用显式清单投影、工具复用 021 范围、Skill 与运行提示词共用逐绑定解析、MCP 复用 028 同一快照（5 分钟 `stale`）；报告字段白名单 + `SensitiveDataSanitizer` + 逻辑路径；默认零模型调用 / 零 MCP 重连 / 零工具执行 / 零审计；管理台独立诊断路由挂载时跳过 `/info` 探测；**2026-12-06 验收**（`mvn -B clean verify -Dowasp.skip=true` 1285 项全绿 + `AgentDiagnosticsIT` 4 项） |
| 029 生命周期 Hook | `029-runtime-lifecycle-hooks` | 三节点（`PRE_TOOL` / `POST_TOOL` / `RUN_END`）× 三动作（`RULE_VALIDATE` / `AUDIT_LOG` / `NOTIFY_CHANNEL`）：`ToolExecutor` 6 步管道（021 授权 → 022 审批 → PRE_TOOL 仅收窄 → 实时复检 → 执行审计 → POST_TOOL）、`RunCoordinator` 唯一终态后触发一次 `RUN_END`、后置单 Hook 虚拟线程硬超时隔离与兄弟不互相拖累、`UNIQUE (hook_id, event_id)` 原子去重、`HookContextProjector` 白名单 + 脱敏 + CRLF、`NOTIFY_CHANNEL` 先过 `Sandbox.enforce(HTTP_REQUEST)` 再发送、PREFLIGHT 记 `SIMULATED` / `SKIPPED` 零外发；Flyway **V17**（`hook_rules` + `hook_executions`）；**2026-12-06 验收**（评审整改后 `mvn -B clean verify` 1341 项全绿 + IT 4 项） |
| 030 Agent 上线前试跑 | `030-agent-preflight-run` | 受权试跑入口 `POST/GET /api/v1/agents/{name}/preflights`：配置快照 `cfg_` + `preflight:` 受保护会话 + 018 `RunMode.PREFLIGHT`；`DefaultPreflightPolicy` 读取白名单、写入 / 未知副作用 `SKIPPED`、`notify` 仅投递预配置测试别名（同源 / 不可达 / 不确定分类，零正式外发）；报告严格按 `runId` 汇合 V18 + 018 + 工具 / Hook 审计；管理台 `AgentsPage.vue` 试跑 / 轮询 / 取消；Flyway **V18**（`preflight_runs`，非级联外键）；**2026-12-06 验收**（`mvn -B clean verify` Surefire 1372 + Failsafe 4 项全绿，PostgreSQL 14 实库回放 V1–V18） |
| 032 模型故障按原因恢复 | `032-provider-failure-recovery` | `com.sableos.core.recovery`：`FailureCategory` / `RecoveryReasonCode` / `RecoveryAction` / `ProviderErrorClassifier` SPI / `ProviderRecoveryCoordinator` / `ContinuationDeltaDeduplicator`；按限流（`Retry-After` / RFC 1123 / Go 风格重置提示、超预算即 `WAITING → ABORTED(WAIT_EXCEEDS_BUDGET)`）、上下文超长（压缩后重试、无进展拒绝重发）、输出截断（保留已有文本、去重续写）、残缺工具调用（直接中止、零执行、不续写）分流；每次物理尝试 append-only 落 `llm_calls.attempt_index` / `recovery_action`，已执行副作用不重放；`sableos.provider.recovery.*` 默认 `enabled=false`；Flyway **V19**（`llm_calls.failure_category` / `recovery_action`，可空）；**2026-12-07 验收**（Surefire 1422 + Failsafe 8 全绿） |
| 033 CLI 非交互单次执行 | `033-cli-single-run` | `sableos run` + `com.sableos.core.run` 的 `SingleRunService`：阶段 A 零 Spring 校验、阶段 B 运行时拒绝，两者均不落库；`--output text/json/jsonl`（JSON 固定 12 字段、JSONL 行级 flush 且 `RUN_TERMINAL` 唯一）；stdout 与日志分流（`SABLEOS_LOG_TARGET`）、`registerShutdownHook(false)`、SIGINT/SIGTERM 有界收尾；无人值守时 `ask_user` / 审批工具快速失败并先落失败审计，绝不进入 `WAITING_INPUT`；`TraceContext.CHANNEL_CLI_RUN="cli-run"`；**无新增迁移**；**2026-12-07 验收**（Surefire 1460 + Failsafe 8 全绿 + fat JAR 无 TTY 子进程集成 8 项） |
| 034 临时产物保留与清理 | `034-temporary-artifact-retention` | `com.sableos.core.artifact`：`ArtifactRetentionPolicy`（`effectiveExpiresAt = max(publishedAt + TTL, retainUntil)`）、`ArtifactCursor`（Base64 `v1\|CATEGORY\|epochSecond\|nano\|artifactId`）、`DefaultTemporaryArtifactRegistry`、`DefaultArtifactCleanupServiceImpl`（预览 / 受理 / 异步执行 / 启动对账）；`GET/POST /api/v1/artifacts/cleanup/*` + `Idempotency-Key`；`ManagedArtifactStorage` 四重核实 + 沙箱；登记行 `version` 条件更新保证「保护引用 / 延长保留 / 删除资格」互斥；019 结果缓存、025 回退快照、030 试跑报告均已接登记；Flyway **V20**（四表）；**2026-12-07 验收**（Surefire 1490 + Failsafe 8 全绿） |
| 018–034 串行待办 | `specs/ROADMAP-018-034.md` | 17 项的执行顺序、前置、迁移号（V8–V20）与勾选进度；**17/17 已于 2026-12-07 完成开发验收**，各带 `acceptance-report.md`（022、029、032、033 无 `tasks.md`）；全量门禁 1490 Surefire + 8 Failsafe 全绿 |
| 阶段一待办复核 | `docs/reports/SableOS-阶段一待办与-PRD-核查.md` | 2026-12-07 按 `main@b39e353` 逐条回代码复核：第 6、7 章扩展项已随 018–034 勾选，未完成项（三个运维页、审计按会话 / `traceId` 查询、管理台会话搜索与 Markdown、Persona / 知识库 / IM、发布留证、022 三项用例留证）保留未勾并写清缺口 |
| 运行收尾与计划进度（2026-12-08） | `specs/035-*` / `specs/036-*` | 035：`RunStopReason`（`NATURAL` / `MAX_ITERATIONS` / `REPEATED_FAILURE`）随 `ReActOutcome.Finished` 传递并写入 `terminalReason`；`RunSummary` 五项计数按 `runId` 聚合，新增 `ToolExecutionMode.NOT_EXECUTED` 让 `REAL` 等价于「真正进入 `execute()`」；`RepeatedFailureState` 按 `toolName` + 022 `paramsHash` + 失败类别计连续次数，默认关闭、只对只读工具。036：`SessionTodoPanel` 展示会话清单、`read_todos` 零参只读工具、`profile create` 骨架与 `plan-with-todos` Skill 约定可验收的计划步骤。 |
| 工具契约与搜索（2026-12-08） | `specs/037-*` / `specs/038-*` | 037：三个写类工具描述写清使用场景；`ToolArgumentValidator` 按注册 schema 前置校验（`REAL` 口径收紧——`edit_file` 省略 `newString` / `write_file` 传 `content:null` 不再走宽松兜底）；`grep` 改逐行读取；`sableos.tools.search.exclude` 目录排除（相对路径段、`preVisitDirectory` + `SKIP_SUBTREE`）。038：`edit_file` 失败给候选行号与三条互斥指引（**重叠出现仍算多处**，勿改回非重叠扫描）、成功回执报告替换位置与行数变化。 |
| 命令结果与超时（2026-12-08） | `specs/039-shell-command-results/` | `shell` 返回固定键 JSON（`exitCode` / `stdout` / `stderr` / `terminationStatus` / 两路截断标记）；成败只看退出码，非零退出抛**不可重试** `ToolFailureException` 且消息**同时带两路输出**（此前 stdout 被整体丢弃）；每路「头部 + 环形尾部」有界保留、超限**继续排空**；`System.nanoTime` 单一 deadline 覆盖 `waitFor`、两路 `future.get` 与超时清理（此前 `stdout.get()` 无界等待）。新增 `sableos.tools.shell.timeout`（默认 30s）/ `stdout-max-bytes` / `stderr-max-bytes`（默认各 64 KiB），非法值启动期快速失败。`ShellToolsTest` 4 → 17 条。 |
| 022 审批复检留证（2026-12-08） | `specs/040-approval-recheck-evidence/` | 纯测试补齐、零生产改动：`ToolExecutorApprovalTest` 2 → 15 条，钉住 TC-022-02（挂起时 `ResolvedTarget` 五字段逐项相等 + 载荷往返）与 TC-022-03（授权撤销 `AUTHORIZATION_REVOKED`、漂移三态与重审 `TARGET_DRIFT`、沙箱 `SANDBOX_DENIED`、`[DENIED:CANCELLED]` / `[DENIED:TIMED_OUT]`），每条断言 `tool.execute()` 零调用 + 至少一条失败审计 + 零派发。**未打 `@Tag("integration")`**，随默认构建执行。同批发现的三处生产缺口（取消分支不留审计、`onRunCancelled` 管不到 `APPROVED`、`APPROVED + PRE_EXEC` 无对账方）见 §10-A，已于 2026-12-10 修复。 |
| 运维面与工具扩展（2026-12-08） | `integrate/orchestration-2` | ① **审计按会话 / traceId 查询**：`GET /api/v1/sessions/{id}/audit` 与 `GET /api/v1/audit/traces/{traceId}`，双列表独立 `id DESC` 游标、SQL 侧分页（`Pageable`）、三态用量汇总（缓存字段 `null` 与 `0` 严格区分、不相加回 prompt/total），复用 018 `AccessAuthorizer`；② **管理台四个新页**：审计查询（`/audit`，双模式 + 双游标 + 三态用量）、通知渠道、沙箱白名单、记忆结构化条目（新增 `GET /api/v1/agents/{name}/memory/entries`），会话页接 `/sessions/search` 的 Agent 筛选 + 关键词 + 游标翻页；③ **业务 `@Tool` Bean 自动发现**：`sableos.tools.bean-scan.enabled` 默认 `false`、`base-packages` 默认空，`ToolBeanScanner` 实现 `SmartInitializingSingleton` 保证晚于内置工具登记，同名冲突拒绝启动；④ **023 并行写入门禁转真**（见上）；⑤ **助手消息 Markdown 渲染**：自实现零依赖 token 模型（**禁用 `v-html`**，模板逐 token 渲染），链接只放行 `http(s)` / `mailto` / 相对地址，用户消息保持纯文本，流式半围栏线性降级；⑥ 022 补 `InteractionRestartReconciliationIT`（两个独立 Spring 上下文共享同一 SQLite 证明 TC-022-06 重启对账；**故意不打 `@Tag("integration")`**，否则默认构建会把它排除，回归永远不跑）；⑦ 补管理台 `favicon.svg`；⑧ 修掉 `TaskWorkspaceApiControllerTest` 在 Windows 上 `Path.of("/tmp/…")` 归一化成 `\tmp\…` 的既有断言缺陷（断言强度未削弱） |
| 运行进度与审批留证（2026-12-11） | `specs/041-*` / `specs/042-*` | 041：新增非终态 `RunEventType.MODEL_REQUESTED`（`ReActLoop` 在 `buildWithBudget` 之后、真正调用前发布；032 恢复路径每次物理尝试前各一次）→ CLI 详细视图与管理台 `RunProgressPanel` 显示阶段文案；`TOOL_FINISHED.truncated` 在两端标「预览已截断」；Web 在「刷新成功且历史存在正文等价的助手消息」后才收起 `liveText`。042：`FileApprovalTargetDriftTest` 用真实文件补 TC-022-03；`InteractionProperties.toPolicy()` + `ApprovalRequiredToolsBindingTest` 证明配置清单是**覆盖**不是叠加；`ApprovalPreview` 复用 025 diff（先脱敏再截断、**指纹按原始 diff 算**、等于绑定串 `#diffSha256`），经 `run_interactions.prompt_payload_json` 下发、**零新增迁移**，`InteractionDrawer` 逐行渲染无 `v-html` |
| Shell 授权与实时输出（2026-12-11） | `specs/043-*` / `specs/045-*` | 043：`ToolPreExecutionGuard`（core 端口）+ `ShellArgumentGuard`，判定前移到 `execute()` 之前，`WhitelistSandbox` 与 `ShellTools` 各做一次兜底；危险选项优先、`--` 终止符、无条目即不收紧；配置 `sableos.tools.shell.arguments.*`，零迁移；`ShellProcessLauncher` 让「策略拒绝时 `start()` 零次」可断言，拒绝落 `DENIED` 且无 `exitCode`。045：新增 `RunEventType.TOOL_OUTPUT`，`StreamingOutputPump` 在保留裁剪**之前**按行切分，脱敏集中在 `RunEventToolOutputPublisher`；发布上限与 039 保留上限是两个独立的界；无换行尾段收尾时各发一次且早于 `TOOL_FINISHED` |
| 上下文与审计收口（2026-12-11） | `specs/044-*` / `specs/046-*` / `specs/047-*` / `specs/048-*` | 044：`read_file` 结果带**按 `toolCallId` 绑定**的版本元信息，`PromptBuilder` 只核验本次要发的结果、同路径一次组装只读一次盘；说明只加在**模型可见副本**，会话与审计原文不动，未变更时 prompt 逐字节一致。046：`sableos.context.rules.max-file-bytes`（默认 1 MiB）超限即 `ContextRuleFileTooLargeException` + 零模型调用（运行 `terminalReason=CONTEXT_RULE_FILE_TOO_LARGE`、Web 400）；`sableos.context.bootstrap.defaults` 先默认后 Agent、按规范化相对路径去重。047：摘要请求按**摘要模型窗口**组包（删除 200K 硬截断），`coveredMessageCount` 回传，覆盖边界与指纹只对应**实际送入**区间；新增只读 `GET /api/v1/runs/{runId}/context-diagnostics`（默认关闭、进程内有界、零迁移）。048：`ToolAuditArgumentMinimizer` 在 `JpaToolInvocationAuditor.save` 唯一写库口按**可枚举白名单**最小化 `tool_invocations.input_json`（未登记工具只留键名，fail-closed），`paramsHash` 按原文算以与 022 同值；读取侧判定收紧为 `minimized` + `paramsHash` + `operation` **三键齐全**，防历史行伪造标记回显原文 |
| Skill 包内资料与单轮点名（2026-12-13） | `specs/050-*` / `specs/051-*` | 050：`ContextLoader.readBoundSkillResource` 七步校验（名称→软链→绑定越界→相对路径静态校验→归一化前缀→`toRealPath` 二次前缀+普通文件→上限+二进制），全部在开文件前抛出；新增 `load_skill_resource`（只读可并行）；`sableos.skills.resource.max-bytes`（默认 256 KiB）。051：`chat` / `run` 新增 `--skill`（可重复/逗号分隔，去重后上限 8）；语法校验在阶段 A，绑定校验在会话创建与受理之前，失败**零模型调用、零会话/运行/审计行**；只追加本轮**模型可见**提示，`messages_json` 与 `tool_invocations` 一字不动 |
| 委派回传与子会话续派（2026-12-13） | `specs/052-*` / `specs/054-*` | 052：`DelegationTaskTemplate` 向 `taskPrompt` **追加**结论/依据/未验证项三段（不改原文、不入 `task_input_json`、不参与 `request_fingerprint`）；`DelegationResultSummary` 先脱敏再判结构、缺段显式标注、超限保留结论+未验证项并把依据折叠为子会话引用；开关 `sableos.delegation.evidence-contract-enabled` 默认 true。054：Flyway **V21** 去掉 `work_orders.child_session_id` 唯一约束、新增 `source_work_order_id`；续派 8 类 fail-closed 校验后复用来源子会话、新 `workOrderId`/`childRunId`，授权取本轮交集，`AgentService` 会话锁串行；只读端点 `GET /api/v1/sessions/{sessionId}/delegations/continuations` |
| 终端排版与运行结果（2026-12-13） | `specs/053-*` / `specs/055-*` / `specs/056-*` | 053：`MarkdownBlockRenderer`（正文/围栏/表格三态）+ `TerminalDisplayWidth`（East Asian Width，宽字符按 2 列）；围栏内逐字节保留，`RunEventRenderer` 按块缓冲、工具事件与终态前 flush 未闭合块、换 `runId` 清空；顺带修掉前导 4+ 空格行整行消失的既有缺陷。055：`com.sableos.core.cost`，配置 `sableos.pricing.entries[]`，BigDecimal 计价，普通输入 = `prompt − cacheRead`（验收样例精确 **0.0021**），明确零不要求价格、缺用量/缺价记原因、多币种分行不合并；`--cost` 只写 stderr，stdout 旧契约不变。056：`SingleRunOutcome` 六值由既有 `RunStatus`+`terminalReason` 推导（不改状态机），显式 `--output json2\|jsonl2`（旧 13 字段原样 + `outcome`）与 `--exit-on-partial` → 退出码 **3**（不占用 `INPUT_ERROR=2`）；**前提修正**：023 同步工单下「主 Agent 声称完成但子任务仍在排队」不可达，改用 024 `session_todos` 未完成项表达（`subtasks=NOT_APPLICABLE`） |
| 断点续执行与固定评测集（2026-12-13） | `specs/057-*` / `specs/059-*` | 057：Flyway **V22** `run_checkpoints`，四类写入点（`TASK_START`/`PRE_TOOL`/`POST_TOOL_RESULT`/`TERMINAL`），取消时把在外副作用标 `UNKNOWN`，恢复用**新 runId** 继承已确认进度与剩余预算，`sableos run --resume` + 两个只读端点；启动对账标 `RECOVERABLE=UNKNOWN` 不删快照。059：版本化题库 `evals/suite-001/questions.yaml`（`suite-001@2`，6 题），逐题独立 eval 会话 + 025 普通目录工作区，`ToolGrant` 收窄 + `EvalToolGuard` 二级拒绝并记 `violations`，判定按 `runId` 读审计（`fileReadRequired` 防「猜中无证据」），`sableos eval --suite --baseline` 的 `ERROR`/`FAILED` 分列 |
| 单机 P1 可靠性与运维（2026-12-20） | `specs/061-single-node-reliability/` | 见 [验收报告](specs/061-single-node-reliability/acceptance-report.md) 与 [Boot 4 迁移清单](specs/061-single-node-reliability/boot4-migration-checklist.md)：SQLite 发行配置写锁竞争/重试、PostgreSQL 16 V22 + CI service、4 小时长稳与 100 并发创建 P99 895.81 → 145.43 ms、默认绑定 `127.0.0.1`、管理台 `/admin/hooks` 与 `/admin/operations`、修复 `SuspendedRunState.snapshot(null)` 恢复误拒缺陷、`vite` 6.4.6 修复严重 CVE、`mvn -B clean verify` 2,335 Surefire + 8 Failsafe 全绿（外部渠道与真实模型单列未完成） |
| 白名单管理 | `008-sandbox-whitelist-admin` | 白名单从"启动绑定、只读"改为"库为事实源 + 运行期 CRUD" |
| Spec-Kit | — | 2026-10-05 就地初始化，键 `qodercli`（技能在 `.qoder/skills/` 与 `.claude/skills/`，以 `/speckit-<command>` 调用），CLI 锁 1.0.13，宪章 **v1.0.1**；早期 `specs/001-runtime-core/` 随 `17e2cfc` 移除 |

### C. 硬约定

- **运行与流式（018）**：① **单终态靠条件 CAS**——`runs.status` 只在 `ACCEPTED`/`RUNNING`/`WAITING_INPUT` 时更新，重复取消/并发完成都不得写第二条终态事件；② **截止时间在 `accept` 就固定**（默认 60 秒），排队与断线都计入，断线只摘订阅、不取消运行；③ **`RuntimeContextSnapshot` 是唯一跨线程传播口**（Trace/Profile/ToolExecution/Principal/Run/TaskWorkspace 六份，025 起多一份任务工作区），仍是容器唯一 `TaskDecorator`，禁 `InheritableThreadLocal`；④ **AgentService 的失败兜底必须包住整段 `process`**——异常若在进入 `runLocked` 之前抛出（如 Agent 已注销），旧写法会让运行挂在 `ACCEPTED` 等 60 秒看门狗收成 `TIMED_OUT`，终态与原因都是错的；⑤ **`GlobalExceptionHandler.error()` 必须显式 `.contentType(APPLICATION_JSON)`**——SSE 端点客户端只发 `Accept: text/event-stream` 时，交给 MVC 协商会抛 `HttpMediaTypeNotAcceptableException` → 500 空体，握手前的 400/401/403/404 全丢（只加 `produces` 不够，实测仍 500）；⑥ **固定控制台会话 `admin:console:<agent>` 是认证共享资源**——属主写哨兵 `console`（`SessionOwners.CONSOLE`），任一已认证主体可读/可发起运行；**不能** `bindOwnerIfAbsent(principal.id())`，否则第一个用户独占、其余 403；`ensureSharedOwner` 会覆盖早期已绑错的真实属主，运行级仍按真实发起人隔离；⑦ **`RunEventBus` 的空订阅列表必须删除**（`compute` 里空表返回 `null`），否则按 runId 的 map 会随运行次数无界增长；⑧ **`sableos.security.mode=enforced` + 空 `tokens` = 全入口 401**，这是有意的失败快；无认证本地工作区要显式 `unauthenticated-local`；Agent CRUD / 文件读写与沙箱白名单**不在 018 认证范围**，仍靠回环绑定或认证反代兜底；⑨ 事件序号在同一运行内单调递增，`TEXT_DELTA` 只发真实增量（mock / DashScope 整段交付 `streaming=false`），`RUN_TERMINAL` 唯一且不发历史回放；⑩ `run_id` 用 `RunIds` 的 `ThreadLocalRandom`（非凭证），`llm_calls.attempt_index` 首版恒 1（重试恢复留给 032）。
- **上下文预算与大结果（019）**：① **必需段永不裁剪，超限即零调用失败**——系统指令 / 核心记忆 / 工具定义 / 当前任务 / 结构余量 + 预留输出超过模型窗口时，`PromptBuilder.buildWithBudget` 直接抛 `BudgetExceededException`（`ERROR_CODE = CONTEXT_BUDGET_EXCEEDED`），`ReActLoop` 不吞、018 运行落唯一 `FAILED`，`GlobalExceptionHandler` 映射 400；不得为了"能发出去"截断核心记忆或当前任务；② **历史按 `HistoryUnit` 整组进退**——`ASSISTANT(toolCalls)` 与其连续 `TOOL` 结果是一组，当前轮整组保留，较早历史从新到旧整组装入，装不下整组跳过，**禁止拆散工具配对**；③ **受控片段只改模型输入，不改原文**——超预算工具结果替换为 `ToolResultRefSnippetFormatter` 片段 + `ToolResultRef`，`session.messages()`、`sessions.messages_json`、`tool_invocations.result_json` 始终是完整原文；引用回查必须按 `(session_id, ref_id)` 联合查询，跨会话一律 404、无权 403、未认证 401，且缓存失效时回退原文（`FALLBACK_RAW_RECORD`），双源都不可用才报 `EXPIRED` / `UNAVAILABLE`；④ **摘要是"锚定"的**——`session_summaries` 的 `covered_until_index` 必须对齐完整 `HistoryUnit` 边界，并用 `covered_digest`（`[0, coveredUntilIndex)` 的 SHA-256）与 `history_version` 三重校验；任一不符即标 `INVALIDATED` 并退回无摘要路径；单会话至多一条 `ACTIVE`（`saveActive` 同事务置旧摘要 `SUPERSEDED`），`recordFailure` **绝不**碰既有 `ACTIVE`；⑤ **摘要只进上下文，不进长期记忆**——`ProviderBackedSessionSummarizer` 只走 `ProviderService.chat`（自动落 `llm_calls` 带 `run_id`），禁止注入任何记忆写入路径；摘要失败只记录 `FAILED` 并沿用旧 `ACTIVE` + 有界裁剪，绝不改写原文、绝不中断用户对话；⑥ **预算策略启动期 fail-fast**——`sableos.context.*` 由 `ContextBudgetProperties` 绑定并校验范围，`models` 折成不可变 Map；未知模型走 `defaultWindowTokens` + 额外保守倍率，已知模型按显式声明 / EMA 校准（clamp 在 [0.85, 3.00]），校准只在本进程内存、重启回落启发式属有意取舍。
- **结构化消息与模型能力（020）**：① **`ProviderRequest.content` 只给估算与兼容回退，wire 只发 `messages`**——`hasStructuredMessages()` 为真时 `SpringAiMessageMapper` 按四角色翻译，连续 `TOOL_RESULT` 合并为一条 `ToolResponseMessage`；`content` 必须与 `messages` 同源生成（019 的估算口径依赖它），不得手写两套；② **旧会话只读降级，绝不伪造配对**——`PromptBuilder` 遇到缺 `toolCallId`、数量不符、ID 重复或空白时，把整组翻译为兼容文本（保留全部事实与原文），`sessions.messages_json` 永不重写；新落盘的工具结果必须带 `call.id()`，`ReActLoop` 是唯一回填点；③ **能力门禁在调用上游之前**——`ConfiguredModelCapabilityRegistry` 按「显式配置 > 内置基线 > 保守兜底」三层解析，带工具或原生工具消息而模型不支持时直接抛 `ModelCapabilityViolationException`（上游调用 0 次、Web 400 五字段），不得先发请求再补救；`supportsStreamingText=false` 时 `chatStream` 退回同步整段交付；④ **缓存用量是三态分解列，不参与求和**——`prompt/completion/total` 保持上游原口径，`cache_read_tokens` / `cache_write_tokens` 严格区分 `null`（缺失）/ `0`（明确零）/ 正数，OpenAI 的 `cached_tokens` 已含在 `prompt_tokens` 内、DashScope 的 `cache_creation_input_tokens` 同理，任何地方都不得再相加；⑤ **`finish_reason` 统一归一**——`FinishReasonNormalizer` 大小写不敏感映射方言，未知值按有无工具调用兜底（`TOOL_CALLS` / `UNKNOWN`），失败路径审计固定 `ERROR` 且原异常优先；⑥ **`Provider` 增加第二构造器后必须 `@ConstructorBinding`**——否则 Spring Boot 配置绑定会报 `sableos.providers[0].name ... left unbound`；`models` 构造时折成 `LinkedHashMap` 副本。
- **工具治理（021）**：① **执行权 = Profile 声明 ∩ RunGrant 直调 ∩ 注册表可用**——`ToolExecutor` 每次正式执行前实时求值，固定判定顺序（存在性 → 声明 → 直调 → 撤权 → 可用性），拒绝时工具 `execute()` 零调用、落 `execution_mode=DENIED` 与 `[DENIED:<reason>]`；`delegatableTools` 只服务 023 委派、**绝不**并入直调；② **发现只影响可见性，不赋执行权**——`SessionToolDiscoveryState` 按 `sessionId` 隔离、容量上限 256，已发现后被撤权 / 下线的工具下一轮即从可见列表消失且执行被拒；`tool_discovery` 严格 opt-in，未声明的 Profile 工具顺序与可见性完全不变；③ **只有连续且已验证的只读调用可并行**——`ToolBatchPlan` 把 `[read, read, write, unknown]` 切成并行批 + 串行屏障，孤立的只读退化为串行；未知 / MCP 默认 `DEFAULT_UNKNOWN` 保守串行；`ToolExecutionAttributes` 构造器拒绝「写工具标可并行」；④ **取消 / 截止零偷跑**——派发侧 `Semaphore.tryAcquire(25ms)` 轮询 + 三道 `gate.isHalted()` 检查，未启动的排队调用 `execute()` 与 `TOOL_STARTED` 均为 0，在途项按真实结果落 `REAL`；`haltedEarly` 后 `ReActLoop` 不再发起下一轮模型；⑤ **结果严格按原请求下标回填**——`DispatchOutcome` 预分配下标，`Session.appendToolResult(toolCallId, ...)` 保持 020 精确配对；事件按真实完成顺序；⑥ **并行上下文显式传播**——派发前 `RuntimeContextSnapshot.capture()`、工作线程 `openInCurrentThread()`，无 `InheritableThreadLocal`、无第二个 `TaskDecorator`；⑦ **`ToolRegistry.registerAnnotated` 反射读 `@ToolAttributes`**——新增内置工具必须声明属性，`ToolAttributesClassificationTest` 全量核验；`discover_tools` 无涉外目标，按纪律进 `ToolSandboxWiringTest.EXEMPTIONS`；⑧ **装配环用 `@Lazy` 打破**——`ToolRegistry` 注册 `discover_tools` 需授权服务、授权服务需目录，构造期环靠 `@Lazy ToolCatalog` 解决，勿把授权服务改成静态单例。
- **文件保护与任务工作区（025）**：① **校验与落盘必须在同一个临界区**——进程内按实路径哈希分条的 256 条 `ReentrantLock` + 跨进程 `FileChannel.lock()` 锁文件，锁内**重探保护级别**（锁外探测会被「探测后、取锁前把软链改指向网络盘」绕过）、重解析 `NOFOLLOW_LINKS` 实路径、重跑 `PathBoundaryChecker`、重算 `FileVersion` 与 022 审批三元组（`file:<realPath>@<preHash>#<diffSha>`）后才落盘；任何「先校验、后写」的两段式写法都会被并发或软链重指击穿，`CommitStageHook` 的两道门闩是唯一允许的观察口；条带键与跨进程锁键**都必须取实路径**（同实文件经不同请求路径进来要落同一条带，否则同 JVM 抢同一把 `FileChannel` 锁会抛 `OverlappingFileLockException`）；② **实路径解析只在快照构造与校验入口各一次**——`FilePaths.resolveRealPath` 复刻 24 节 `WhitelistPolicy` 语义，macOS `/var→/private/var` 与 Windows 8.3 短名都靠它收敛，两侧任一不解析就误判越界；③ **版本校验模式只由 `FileChangePolicy.resolveMode` 决定**——目标不存在 → `MUST_NOT_EXIST`；命中 `version-checked-generated-paths` → `REQUIRE_VERSION_MATCH`（优先于无人值守覆盖）；命中 `unattended-overwrite-paths` → `UNATTENDED_OVERWRITE`；交互且要求先读 → `REQUIRE_VERSION_MATCH`；其余无人值守入口 → `UNATTENDED_OVERWRITE`，不得在 `FileTools` 里另写一套；④ **不受保护文件系统 fail-closed**——`DefaultFilesystemProtectionProbe` 判 `UNPROTECTED` 时直接 `UnprotectedFilesystemException`(409)、零写入，`unprotected-paths` 只按前缀匹配自身与子路径；⑤ **哈希口径单点且必须流式**——`FilePaths.sha256(Path)`（64 KiB 缓冲）是提交器版本判据与 022 审批绑定串的**唯一**哈希实现；整读再摘要会把大文件 `read_file` 从「不 OOM」退化成 OOM，且两侧口径不一致会让大文件审批必然失败；既有目标超过 `FileChangePolicy.maxTargetBytes()`（32 MiB）一律拒绝（提交器 400、解析器 `UNRESOLVABLE`）；⑥ **回退只动「归属确认 + 当前版本仍等于写后版本」的记录**——冲突文件保留并把实盘哈希记进 `rollback_actual_hash`，快照缺失标 `SNAPSHOT_EXPIRED`，**快照内容必须与 `preVersion.sha256()` 一致**（否则标 `SNAPSHOT_MISMATCH`，恢复错版本比不恢复更糟）；`ROLLBACK_*` 记录**永不可再回退**（自动与显式 `changeIds` 都拒，否则会撤销上一次恢复），回退本身也经提交器落一条 `ROLLBACK_RESTORE`；⑦ **Shell 改动只提示不自动恢复**——`UncoveredChangeDetector` 按 `tool_invocations` 点名非文件提交器工具，永远不进回退目标；⑧ **任务工作区边界是交集不是替代**——`SandboxPathBoundaryChecker` 对「请求路径」与「实路径」各 `Sandbox.enforce` 一次再与活动任务根求交集，零放大沙箱边界；`TaskWorkspaceContext` / `ApprovalBindingContext` 都是普通 `ThreadLocal` 并纳入 `RuntimeContextSnapshot`；**生产绑定点在 `ToolExecutor.withAgentContext`**（按 `RunContext.runId()` 查 `findActiveByRunId`），没有这一绑定 FR-006 的目录隔离在生产上不成立；⑨ **清理先查引用再查改动**——活动引用（`force=true` 也拒）优先于未提交改动 / 未合入提交；生产 `WorkspaceReferenceChecker` **不排除属主运行**（运行还在 `ACCEPTED`/`RUNNING`/`WAITING_INPUT` 时谁都不能删它的目录，终态后才放行）；`git status` / `rev-list` 读不到状态必须抛（fail-closed），不得把「读不到」当「干净」；⑩ **Git worktree 源仓库必须白名单 + `baseRef` 必须过格式校验**——`git worktree add` 会以该仓库为 cwd 并触发它的 `post-checkout` 钩子，任意路径等于主机 RCE，故 `allowed-repo-roots` 空列表即全部拒绝；`baseRef` 是独立 argv token，必须挡住以 `-` 开头的 git 选项注入；⑪ **序号唯一靠索引 + 独立事务重试**——`(run_id, change_seq)` 唯一索引兜住同 run 并发提交的重复序号，撞上后必须换 `REQUIRES_NEW` 事务重新取号（同事务里 EntityManager 已 rollback-only，再 flush 只会再撞）；回退结论用带状态前置条件的 `update`（只改仍 `ACTIVE` / `NOT_APPLICABLE` 的行），并发回退不得改写已定结论；⑫ **有界是默认要求**——会话桶按访问序淘汰（`DEFAULT_MAX_SESSIONS`），快照目录按保留期清理（`pruneExpired`），否则进程与磁盘都会无界增长；⑬ **`ToolConfiguration` 的 025 三个参数禁止加 `@Lazy`**——`FileChangePolicy` 是 `final` 类，延迟注入要 CGLIB 代理会直接启动失败（`Cannot subclass final class`），且它们与 `ToolRegistry` 本无构造期环；⑭ **净化助手必须用字面量**——findsecbugs 的 `CRLF_INJECTION_LOGS` 只认 `value.replaceAll("[\r\n]", "_")` 字面量写法，把正则抽成常量会被判违规；⑮ **死配置即误导**——`sableos.filechange.enabled` 必须是真开关（关闭时 `FileTools` 退回直写），审批工具名单单点归 022 的 `sableos.interaction.approval-required-tools`，不要在 025 再留一份没人读的同名配置。
- **Sandbox（24 / 008）**：① 只做 **file / shell / http 三类**校验，**不新增 SMTP 动作类型**、不写 `checkSmtpEndpoint`（`smtp.allowed_endpoints` 仅预留不读取）；② `HTTP_DOMAIN` **只接受 ASCII**，非 ASCII → 400 提示 punycode——JDK 21 `URI.getHost()` 对非 ASCII 返回 `null`（全角点 `．` 同），会被判"缺少主机名"，且 IDN 有同形字（西里尔 `а` vs 拉丁 `a`）假放行风险；要支持须 `getRawAuthority()` 回退 + `IDN.toASCII` 归一，**需回归 24 节冻结的 `checkHttpUrl` 现有 29 例**；③ **装配根在 `sableos-cli`**（`SableOsRuntime` + `SandboxWhitelistBootstrap`）不在 boot——18 节起 cli 是唯一声明 `@EnableJpaRepositories`/`@EntityScan` 处；依赖边 `cli→tool`，`storage` 以 **test scope** 引 `tool`（仅用 `WhitelistRules`）不成环；④ **播种判据 = 独立标记表 `sandbox_whitelist_seed`**（行存在即已导入），**不是条目表判空**，否则删光条目后重启会把 `application.yaml` 再插一遍；⑤ **`WhitelistSandbox` 不标 `@Component`**：初始策略必须"先导入/从库恢复再构造"，组件扫描表达不了该顺序且会尝试无参实例化失败，由 `SableOsRuntime` 的 `@Bean` 显式创建并以 `Sandbox` 接口暴露**同一实例**；⑥ **FILE_PATH 入库** = `normalize()` + 分隔符统一 `/`（盘符大小写不归一）；**根在运行时取真实路径**——`WhitelistPolicy` 构造器统一走 `resolveRealPath`，与 `checkFilePath` 对**待查路径**的解析共用同一函数，两侧任一不解析就误判越界（Windows 8.3 短名 `RUNNER~1`、macOS `/var→/private/var` 各挂过一次），解析只在快照构造时不在校验热路径；⑦ 只写操作日志（`logChange`），**不建白名单审计表**；Controller 测试用 `MockMvcBuilders.standaloneSetup`（web 无 `@SpringBootApplication`，切片定位不到配置类），"开关关闭返回 404"因为 `@ConditionalOnProperty` 是装配层行为，放 boot 集成测试。
- **定时任务（25 / 28）**：① **`sableos-core` compile 依赖 `spring-context`**（仅 `TaskScheduler` / `CronTrigger`），core 不再是"零 Spring"模块；② **执行权键 = `(profileName, scheduleId)`**，**不是裸 `scheduleId`**——两个 Agent 各声明 `id: daily` 是两条独立任务，不得互相跳过（FR-004）；③ 同一 Agent 的多条 schedules **共享 `scheduler:scheduler:<profile>` 会话**，`runOnce` 在任务锁内再按会话加**阻塞锁**串行化，否则各取历史快照、`save` 整列覆盖 `messages_json`（lost update），锁是进程内的、多实例竞争归扩展阶段；④ **注册用 `ServeCommand.startScheduler(context)` 显式调用，不用 `@PostConstruct`**——三种模式共用装配根，自注册会让 `chat` 也跑定时；⑤ 表（Flyway 双轨 **V6**）`scheduled_tasks`（`schedule_id` 自增 PK、`profile_name`+`schedule_key` 唯一、`cron`、`zone`、`enabled`、`retired`、统计列）与 `task_executions`，**定义仍只来自 `AGENT.md`**，管理端只管状态/历史/启停/立即执行；⑥ **v2 主路径 + v1 兼容**——`/api/v2/schedules` 四端点 + `/api/v2/agents/{profileName}/schedules/{key}/run`，v1 按任务键兼容、多 Agent 撞 key → **409**，管理台只调 v2；`reconcile(profileName, key, ...)` 复用 `schedule_id`，删配置或改 key → 旧行 `retired=true`（不参与调度/列表但保留历史，再现则复活）；⑦ 通知渠道（**V7**）`notify_channels` 核心阶段只接受 `webhook`，`NotifyTools` 每次从 `NotifyChannelStore` 解析（缺省/空白/`default` 取首个）、**改渠道无需重启**、发前仍 `Sandbox.enforce`，契约在 core、JPA 在 storage、Bean 在 `SableOsRuntime`；⑧ **稳定性支柱（勿降级为"依赖对端自觉超时"）**——`AgentScheduler` 单次执行与 Web 入口同受 **60 秒**上限（`CALL_TIMEOUT`，`Future#get` 截断，超时取消并写 `success=false` + 可读原因），共享 `RestClient` 显式 connect 10s / read 30s，`ReActLoop` 每轮与 `ToolExecutor` 每次调用各打一条主线日志。
- **Web 门面（26）**：① **`sableos-web` compile 依赖 `sableos-tool`**（`GET /tools` 列 `ToolRegistry.all()`），记忆查询走 core 的 `MemoryProvider`，**不新增 web→memory/provider 边**；② core 的 `ProviderHealthProbe` / `ProviderStatus` / `ProviderFailureException`，provider 的 `HttpProviderHealthProbe`（`HEAD`，2s/3s，**不调模型不耗 token**）由 `ProviderConfiguration` 装配，失败 → `ProviderFailureException` → **503 通用话术不回显原始 message**；③ **`SessionManager.archive(String): boolean`** 置 `status=archived` + 首次写 `archived_at`、行保留，归档后仍可查、重复幂等，**`session_id` 拼接仍只在 `SessionManager.sessionId` 一处**；④ **60 秒执行器**——容器已有 `agentTaskScheduler`（也是 `Executor`）→ Boot **不会创建 `applicationTaskExecutor`**，故 `ApiConfiguration` 显式声明仅服务 Agent 调用的虚拟线程执行器并复用容器唯一 `TraceTaskDecorator`，超时取消 → 504、底层允许后台收尾，虚拟线程与 8080 端口既有 `application.yaml` 已配置未改动；⑤ **课件"排除 `OpenAiAutoConfiguration`"在本仓库不适用**——classpath 只有 `spring-ai-openai` raw jar 无 starter/autoconfig，排除不存在的自动配置类会让 `serve` 启动失败。
- **人推链路与管理台（27）**：① **`GET /api/v1/sessions` 是第 11 个核心端点**——`listRecent(int)` / `listRecent(int, status)`（`findByStatus` + `PageRequest` **在 SQL 侧**过滤与截断，不是先取 100 再内存筛），`SessionSummaryView` 只带元数据 + `messageCount` **不带正文**，四处口径已统一为 11（TechnicalSolution §7.2、README 能力表与端点表、`frontend/README.md`）；② **管理台构建链不在 Maven 里**——`static/admin/**` 是**入库的构建产物**，`mvn package` **不会重建前端**，**改完前端源码必须手工 `npm ci && npm run build`** 否则 jar 里仍是旧页面（步骤见 README「构建管理台与启动」）；③ **`mock` 是显式映射表里的第三类 provider**（`ProvidersProperties.TYPE_MOCK`）——无 api-key/base-url 直接构造 `MockChatModel`，健康探针直接判可达不回落 DashScope 默认地址；`MockChatModel` 无实例状态，prompt 出现 `Tool[save_memory]:` 即回最终答复否则发一次 `save_memory`，**只有模型是假的、其余链路全真**；④ **工作区根支持 `sableos.root` 覆盖**——`workspace.root: ${sableos.root:.sableos}`，三个 Configuration 的 `.sableos` 硬编码已改为读 `workspace.root`，轻命令按 `sableos.root` → `WORKSPACE_ROOT` → `.sableos` 解析，**默认值不变**；⑤ **`excludedGroups` 是项目属性（默认 `integration`）**——原硬编码让 `-DexcludedGroups=` 无法覆盖，现在 `mvn test -DexcludedGroups= -Dgroups=integration -Dtest=<IT>` 可用。
- **Agent 加载与插件化（29）**：① **未注册工具只告警不丢弃**——派生后逐个比对记 WARN 仍完成登记（MCP 工具可能晚于 Agent 注册，丢弃会造成"工具到齐了但 Agent 没了"），装配层从 `ToolRegistry` 取名单**只传 `Set<String>`**、core 不 import tool 类型（`ArchitectureTest` 红线）；② **`deriveProfile(Path)` 是运行时唯一派生入口**——启动扫描与 30 节的 API/文件监听都走它，异常类型与消息才可能一致，字符串重载只给纯文本；③ **`ProfileRegistry.remove(String): boolean`** 命中并移除返回 true，**`get` 保持返回 `null`**（改 `Optional` 会破全部调用方）；④ **`scheduledTasks` 句柄表键为 `long scheduleId`**（本仓库 `schedule_id` 是自增 `long`，**不用课件写法的 `String`**），重复登记 `reconcile` 复用同一 id、旧句柄 `cancel(false)`（**不中断正在执行那次，只阻止后续触发**），退役时同步清理句柄表否则 `hasScheduledTask` 误报；⑤ **`skills/` 只接受软连接**——放普通 `.md` 会让 `ContextLoader` 抛「Skill 绑定越界（目标不在 Skill 根目录内）」导致**整个 Agent 跑不起来**（课件 §1.3 示例是笔误，按技术方案 §11.1），示例夹具**不含** `skills/`（git 存不了空目录，`core.symlinks=false` 的机器会把软连接还原成普通文件），由测试在复制后的临时根建链、真实工作区按 quickstart §4 用 `mklink /D` 或 `ln -s`。
- **动态管理 Agent（30）**：① **`register(Path)` 是唯一登记入口，`delete` 顺序不能反**——`unregisterProfile` → `registry.remove` → `agentStore.archive`，先停定时避免窗口期 cron 触发已注销 Agent，归档放最后保证前两步失败时磁盘仍完整（harness 用 `InOrder` 钉死）；② **`unregisterProfile` 按 Agent 名筛句柄表**，不能按 `profile.schedules()` 反查（旧配置有、新配置已删的那条在 `schedules()` 里查不到），`cancel(false)` 不中断正在执行那次，**不动** `taskLocks`/`sessionLocks`（重注册复用同一把锁）；③ **`WatchService` 不递归，必须两层 watch**——根盯子目录增删、每个 Agent 子目录各盯 `AGENT.md`（大小写不敏感），监听循环跑在**单守护线程**，`ContextClosedEvent` 里 `stop()` 关服务，否则 `take()` 不醒、停机要等满超时；④ **per-agent 记忆靠 `ToolExecutionContext`**——`ThreadLocal<String> agentName` **非 `InheritableThreadLocal`**（§5.2），`ToolExecutor` 执行前后置入/清除，`MemoryServiceImpl` 读路径置入并**复原原值**（不是清空，否则抹掉外层上下文），有合法上下文落 `agents/<name>/MEMORY.md` 否则回退 `memory/<profile>/MEMORY.md`，`LongTermMemoryStore` 签名不变，**全局 `GET /api/v1/memory` 已移除**改 `GET /api/v1/agents/{name}/memory`；⑤ **一句话生成走 `ProviderService.chat` + 临时 Profile**（`agent-author` / `agent-author:<name>`）天然落 `llm_calls`，`sableos.author.model` **留空则 503**（不向端点发空模型名），生成**不落盘不注册**、走与写盘同一套 `AgentLoader.parse`（**草稿能过 = 写盘能过**），产出路径拒绝对路径 / `..` / `skills/` 前缀；⑥ **工作区文件接口只放行 `agents/` 与 `archive/`**——边界单点在 `AgentStore.resolveWithin` 不另写一套，`message` 固定话术不含用户输入，写 `AGENT.md` **不裸写盘**走 `saveFiles`（校验 + 重注册），因为 macOS 的 `WatchService` 不监听子目录内变更、裸写会变成"保存了但没生效"；⑦ **Windows 路径坑**——`Path.of("/etc/passwd").isAbsolute()` 返回 `false`（缺盘符），只靠它会让前导斜杠路径绕过校验，`AgentStore` 另做 `looksAbsolute`（前导 `/` 与盘符）；⑧ **`AGENT.md` 文件名口径单点在 `AgentDefinitionFile`**（`matches` / `matchesPath` / `locate` / `existsIn`）——监听侧、读取侧（`AgentLoader`/`AgentStore`/`ContextLoader`）、web 侧、CLI **全部走它**，**不得再各自写 `dir.resolve("AGENT.md")` 或 `equalsIgnoreCase`**；吃过亏：只改监听侧、读取侧仍精确匹配 → Linux 上"监听命中 → 派生抛缺少 AGENT.md"而 Windows/macOS 因文件系统不敏感复现不了；写入侧目录里已有变体时 `writeAll` **按变体写**，否则一次保存会留下两份定义；**`AGENTS.md` 与 `CLAUDE.md` 不是定义文件**，永远不该被命中。

- **Skill 分发与远端 MCP（028）**：① **绑定唯一事实源仍是受控相对软链接**——`SkillBindingScanner` 只读扫描 `.sableos/agents/*/skills/*`，V16 **不建绑定表**；`ContextLoader.readBoundSkillBody` 必须校验「解析后目标落在 `skills/` 根内 + 该 Agent 确实有这条软链」，未绑定 / 断链 / 非法名一律抛 `SkillNotBoundException`，绝不回退到任意路径读；② **导入全程零脚本执行**——`SkillStagingValidator` 只用 `java.io` / `java.util.zip` / SnakeYAML；脚本只登记路径与字节，绝不 `chmod +x`、绝不调 `ProcessBuilder`/脚本引擎；③ **防 Zip Slip / Zip Bomb / 软链逃逸**——逐条目校验相对路径（拒绝绝对路径、`..`、盘符、NUL），按**实际读到**的字节计数（不信任 `ZipEntry.getSize()`），压缩体本身也设上限（先撑爆内存的路径要挡在解压前）；JDK `ZipEntry` 不暴露外部属性，符号链接靠自解析 zip 中央目录判断（偏移 4 高字节 host OS = 3、偏移 38 外部属性高 16 位 `0xA000`）；④ **单 `ACTIVE` 靠「分段锁 + 条件 UPDATE」+ 库级部分唯一索引**——`uq_skill_packages_single_active` 是最终屏障，`markSuperseded`/`markRemoved` 都是带 `status = 'ACTIVE'` 前置条件的 UPDATE；⑤ **引用中删除必须 409 并列出 `boundAgents`**，目录与既有版本零变更；⑥ **凭据零入库零回显**——配置表只存 `credentialRef`（仅 `env:` / `config:` 前缀，其余 400 拒绝明文密钥）与 `credentialStatus`，`McpFailureSummarizer` + `SensitiveDataSanitizer` 净化失败摘要，`McpToolAdapter` 对异常与输出脱敏；⑦ **失联只影响自己**——`connectAll` / `refreshAll` 逐服务捕获异常，单台失败只标 `UNREACHABLE`（`loadedToolCount=0` + `failureSummary` 非空），不抛、不阻断启动与其他服务；`markServerUnavailable` 后 `find` 仍非 null（区分 UNAVAILABLE 与 UNKNOWN），`toolsFor`/`findAll` 不再返回、`isAvailable=false` 由 021 授权层判 `TOOL_UNAVAILABLE`，远端调用 0 次；⑧ **双道沙箱门 + `Redirect.NEVER`**——管理端点保存 URL 时 `sandbox.enforce(HTTP_REQUEST)`，连接前 `McpClientService` 再过一次；`HttpClient.Redirect.NEVER`，`url` 含 `userInfo` 直接 400；⑨ **存储 Bean 挂在装配根**——`SkillPackageStore` / `McpServerConfigStore` 由 `SableOsRuntime` 显式 `@Bean`（storage 只提供实现类，不标 `@Component`），与白名单 / 会话 / 审计适配器同一先例；漏接线会让 boot 全部 `@SpringBootTest` 起不来；⑩ **MCP 工具执行属性保守**——远端工具沿用 `DEFAULT_UNKNOWN`（串行），不把不可控远端标只读并行；`load_skill_body` 只读可并行，路径由 `ContextLoader` 强校验，故进 `ToolSandboxWiringTest.EXEMPTIONS`。
- **记忆候选与按需召回（027）**：① **确认前正式写入为零**——`PENDING` / `REJECTED` / `EXPIRED` 三态对任何长期记忆后端的调用次数恒为 0，提取只写 `memory_candidates`；② **两阶段提交**——`PENDING → WRITING(PRE_SUBMIT)` 条件 CAS 占锁，发往后端前独立提交 `SUBMITTING`，成功 `APPROVED(CONFIRMED)`；**提交前确证不可达**回退 `PENDING(FAILED_RETRYABLE)` 并抛 503；**提交后失联**转 `PENDING_RECONCILIATION(AMBIGUOUS)` 且绝不盲目追加；③ **探针铁律**——`MemoryReconciliationProbe` 只有在**完整无截断**地证明不存在时才返回 `NOT_FOUND`；网络失败、禁用回查、Mem0 触及 `MAX_PAGES` 一律 `INDETERMINATE`，保持待对账；④ **`correlation_id` 确定性**——`sha256(candidateId + ":" + profileName + ":" + scope)`，严禁随机；SQLite 侧另有部分唯一索引兜底；⑤ **CORE 永不截断、过期标 `[已过期·待复核]`**——三档后端 `renderCore` 与 `MemoryServiceImpl` 同一口径；已作废核心不注入；⑥ **ARCHIVAL 过期 / 作废 / 跨 Agent 一律不注入**——按需召回按「相关性 × 时效」打分后按条数 / 字符上限截断；⑦ **默认双层关闭**——`sableos.memory.extraction.enabled=false` + `AGENT.md` `memory_extraction.enabled`，`RunMode.PREFLIGHT` 与「非 `COMPLETED`」由内核硬排除，不受配置放开；⑧ **提取异步有界隔离**——`MemoryExtractionExecutor` 虚拟线程 + `Semaphore` + 有界队列，队列满非阻塞丢弃；**不注册第二个 `TaskDecorator`**，用 `RuntimeContextSnapshot` 显式传播；`AgentService.notifyMemoryExtraction` 吞掉一切 `Throwable`；⑨ **Markdown 后端**——行尾 `<!-- sableos:mem {...} -->` 承载元信息，渲染进提示词时剥离；条纹 `ReentrantLock` + 同目录临时文件原子替换；旧无标签行按稳定 `md_<hash>` 派生条目 ID，100% 兼容；**元信息 JSON 解析失败时绝不剥离注释**（否则静默吞掉正文），正文入库前把 `<!--` / `-->` 转义为实体；⑩ **Agent 上下文必须贯穿「写入 / 探针 / 作废」三条路径**——`MarkdownMemoryStore` 按 `ToolExecutionContext.agentName()` 决定落 `agents/<name>/MEMORY.md` 还是全局 `memory/<profile>/MEMORY.md`，确认服务直调 `memoryStore` 时必须 `withAgent(profileName)` 包裹，否则「确认写入成功但提示词读不到」或「探针误判 NOT_FOUND 后盲目追加」；⑪ **对账 / 探针默认值必须用包装类型**——`MemoryReconciliationProperties` 用 `Boolean` + 紧凑构造器缺省 true（record 原始 `boolean` 在零配置部署下绑定 false，曾导致启动对账与 Mem0 探针静默全关）；⑫ **`Profile` 构造函数兼容**——第 13 组件 `memoryExtraction`，保留 10 / 11 / 12 参重载，`AgentLoaderMemoryExtractionTest` 钉死；⑬ **重启对账不代管理员写**——`reconcileUnfinishedOnStartup` 对 `NOT_FOUND` 只记 `RESTART_SAFE_RETRY_REQUIRES_ADMIN`，真实重试须管理员显式批准（缺操作者授权时零写入）。

### D. harness 索引

`AgentStoreTest` / `AgentDefinitionFileTest` / `AgentLifecycleServiceTest` / `WorkspaceWatcherTest` / `GenerateTest` / `AgentSchedulerRegisterTest` / `MarkdownMemoryStoreTest` / `ToolExecutorTest` / `WorkspaceApiControllerTest` / `AgentApiControllerTest` / `MockProviderFlowTest` / `MockAgentE2ETest` / `ScheduledTaskE2ETest` / `MultiAgentIsolationTest` 随 `mvn clean verify` 跑，**无 key**；020 的 `StructuredToolRoundTripTest`（本地 `HttpServer` 协议桩）、`ModelCapabilityRegistryTest`、`FinishReasonNormalizerTest`、`UsageAndMessageContractTest`、`StructuredMessageMapperTest`、`PromptBuilderStructuredMessageTest`、`LegacySessionDeserializationTest`、`LlmCallCacheUsageMigrationTest` 同样无 key；021 的 `ToolAuthorizationServiceTest`、`ToolAuthorizationEndToEndTest`、`ToolInvocationAuthorizationAuditTest`、`DiscoveryToolsTest`、`ToolAttributesClassificationTest`、`MemoryToolsAttributesTest`、`AgentLoaderToolDiscoveryTest`、`ParallelToolDispatcherTest`、`ParallelDispatcherWiringTest` 同样无 key；023 的 `DefaultDelegationServiceTest`、`DelegationPolicyTest`、`DelegationQuotaManagerTest`、`RunCoordinatorChildBudgetTest`、`AgentLoaderDelegationTest`、`JpaWorkOrderStoreTest`、`JpaSessionManagerChildSessionTest`、`DelegationToolsTest`、`WorkOrderApiControllerTest` 同样无 key；022 / 026 的 `DefaultInteractionServiceTest`、`DispatchingReconciliationTest`、`RunCoordinatorWaitingTest`、`ToolExecutorApprovalTest`、`InteractionToolsTest`、`ConsoleUserInteractionArbiterTest`、`InteractionContractFixTest`、`UserInteractionWiringTest`、`SessionCursorCodecTest`、`JpaSessionSearchTest`、`JpaSessionSearchPrecisionTest`、`SessionSearchApiTest`、`SessionApiControllerTest`、`CliChannelTest`、`SequentialTerminalInputArbiterTest`、`ShortcutCommandRegistryTest`、`WorkspacePathCompleterTest`、`CliInteractiveSessionSelectTest`、`CliRunEventRenderingAndInputTest`、`CliCompletionAndShortcutAuthzTest`、`ChatCommandTest`、`SessionListCommandTest`、`AgentServiceRunTest` 同样无 key；024 的 `TeamTaskDagValidatorTest`、`DefaultTeamTaskServiceImplTest`、`JpaSessionTodoStoreTest`（两个独立 Spring 上下文模拟重启）、`JpaTeamTaskStoreTest`（真 SQLite WAL 并发）、`TeamTaskToolsTest`、`SessionTodoApiControllerTest`、`TeamTaskApiControllerTest`、`PersistentTeamTasksIntegrationTest`（整机 + 真端口 + Bearer 身份）同样无 key；025 的 `ProtectedFileCommitterConcurrencyTest`（两道门闩竞态）、`FileRollbackServiceTest`、`FileChangePolicyTest`、`TaskWorkspaceServiceTest`（Git worktree 用例需本机 `git`，不可用时 `assumeTrue` 跳过）、`ToolExecutorTaskWorkspaceTest`（生产侧工作区绑定）、`FileToolsProtectionTest`、`FileChangeMigrationAndStoreTest`（两个独立 Spring 上下文模拟重启）、`FileChangeApiControllerTest`、`TaskWorkspaceApiControllerTest`、`SafeFileChangesIntegrationTest`（整机 + 真端口 + Bearer 身份）同样无 key；027 的 `MemoryCorrelationIdsTest`、`AgentLoaderMemoryExtractionTest`、`JpaMemoryCandidateStoreTest`（真 SQLite + 真 Flyway V15）、`LlmMemoryExtractorTest`（门闩隔离主运行终态）、`MemoryConfirmationServiceTest`（两阶段 / 去重 / 对账 / 重启恢复）、`MemoryRecallScoringTest`、`ThreeBackendCompatibilityTest`、`MemoryAdminApiControllerTest` 同样无 key；028 的 `SkillStagingValidatorTest`（路径穿越 / zip bomb / 软链 / 体积与文件数 / frontmatter）、`SkillBindingScannerTest`、`DefaultSkillDistributionServiceImplTest`、`JpaSkillPackageStoreTest` / `JpaMcpServerConfigStoreTest`（真 SQLite + 真 Flyway V16）、`ProgressiveDisclosureTest`（新增按需读取隔离）、`RemoteMcpStreamableHttpIntegrationTest`（本地 Streamable HTTP 桩）、`McpRevocationAndDisconnectTest`、`SkillAdminApiControllerTest`、`McpServerAdminApiControllerTest` 同样无 key。标 `@Tag("integration")`（需 key 或手动跑）的有 `HumanTriggerFlowIT` / `SchedulerFlowIT` / `RestartRecoveryIT` / `ProviderSmokeIT` / `OpenAiStreamingIT` / `RunEventsIT` / `RunDeadlineIT` / `RunSecurityIT` / `RunAuditReconciliationIT` / `RunRestartIT` / `LegacySessionRegressionIT` / `ContextBudgetIntegrationTest`；**`WebSmokeIT` 没有 `@Tag`**，随默认构建一起跑。
