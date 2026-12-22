# 062 人格库验收报告

> 2026-12-22。基线 `109d0277ff719e10c31a8f28e8894f78d067b81f`，分支 `docs/p2-specs`。本轮完成 PR #54 的 8 项独立审查修复，修复提交为 `fix(062): address PR #54 review findings`。范围仅 `062-persona-library`；未改 `.github/workflows/**`，未新增 Flyway 迁移（最终仍为 **V22**）。

## 1. 交付结果

| 范围 | 交付 |
| --- | --- |
| 模块边界 | 新增第 10 个模块 `sableos-persona`；仅依赖 `sableos-core`、JDK 与父 POM 既有 SnakeYAML。`com.sableos.core..` 未反向依赖 persona；`ArchitectureTest` 已纳入边界。 |
| 领域与存储 | 12 份内置只读预设、`PERSONA.md` YAML 编解码、边界/软链/凭据/大小校验、按 id 分条 `ReentrantLock` 与原子写入、坏文件诊断隔离、`PersonaService` 查询/CRUD/copy-in 编排。递归 YAML 别名、深层嵌套和分段式凭据键均被拒绝。 |
| Copy-in | `PersonaInstantiator` 生成独立 `AGENT.md`，含来源注释但无运行时引用字段；provider 必须在 `sableos.providers` 登记，`model` 可省略并从 `default-model` 解析；预览零写盘、重复 Agent `409`、源人格改删后目标文件哈希不变。 |
| 工作区边界 | `AgentStore` 对 `agents/`、Agent 目录、父目录和 `AGENT.md` 全程使用 `NOFOLLOW_LINKS` 与真实路径边界检查，并在每次写入前重新校验；Agent 目录或定义文件的符号链接以 `SYMLINK_ESCAPE` 拒绝且不触碰边界外文件。 |
| REST 与鉴权 | `/api/v1/personas` 列表/详情/CRUD/实例化共 6 类端点；沿用 5 字段信封与 018 `AccessAuthorizer`，读取要求认证、写入/实例化要求管理员；稳定原因码映射到 400/403/404/409/500。 |
| CLI | `persona list/show/create/delete` 与 `profile create --persona/--provider/--model`；provider 与默认模型从真实 `sableos.providers` 配置加载；成功后退出 `0`，校验/领域失败返回非零。 |
| 管理台 | `/admin/personas` 列表、筛选、详情、自定义 CRUD、预览并创建 Agent、EN/ZH；编辑保留未暴露的 `recommended_settings` 扩展键；实例化预览与当前表单签名绑定，任何字段变更都会使旧预览失效。零 `v-html`。 |

## 2. 实跑命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 成功，全部模块格式已应用。 |
| `mvn -B clean verify` | **BUILD SUCCESS**（3 分 30 秒）；Spotless、Checkstyle、PMD/P3C、SpotBugs、ArchUnit、Surefire、Failsafe 全部通过。OWASP Dependency-Check 按仓库约定本地默认跳过，CI 独立 job 仍为权威门禁。 |
| `npm ci && npm test && npm run build` | 成功；Node 回归 **32/32** 通过，`vue-tsc` 与 Vite 构建通过（**150 modules**），`static/admin/**` 已刷新。`npm ci` 仍报 3 个 moderate，来自既有前端工具链，本批未升级。 |
| 精确测试计数 | Surefire **2,452**（0 失败、0 错误、1 跳过）；Failsafe **12**（0 失败、0 错误）。全仓 **2,464** 项，唯一跳过为无 PostgreSQL 时的 `ArtifactRetentionPostgresIT`。 |

### 真实 fat JAR CLI smoke

使用 `sableos-boot/target/sableos-boot-0.2.0.jar`、隔离工作区和仅含无凭证 `mock` / `bare` provider 的临时 YAML：

| 命令场景 | 退出码 | 结果 |
| --- | ---: | --- |
| `persona show ghost-persona` | 1 | `PERSONA_NOT_FOUND`，不再伪装成功。 |
| `profile create ghost-agent --persona code-reviewer --provider ghost-provider --model ghost-model` | 1 | `PROVIDER_REQUIRED`，`.sableos/agents/ghost-agent` 未创建。 |
| `profile create default-agent --persona general-assistant --provider mock` | 0 | 成功解析 `default-model: mock-model`，`AGENT.md` 写入 `model: mock-model`。 |
| `profile create no-default-agent --persona general-assistant --provider bare` | 1 | `PROVIDER_REQUIRED`，未创建 Agent。 |
| `profile create explicit-agent --persona general-assistant --provider mock --model explicit-model` | 0 | 显式模型优先，`AGENT.md` 写入 `model: explicit-model`。 |
| 预置 `agents/evil -> /tmp/outside` 后执行 `profile create evil ...` | 1 | `SYMLINK_ESCAPE`；外部哨兵 `AGENT.md` 内容保持 `sentinel`，未被创建或覆盖。 |

## 3. 精确测试计数

口径：读取各模块 `target/{surefire,failsafe}-reports/TEST-*.xml` 的根 `tests` / `failures` / `errors` / `skipped` 属性（不汇总 `.txt`）。快照时间：2026-12-22 17:16（最终 `clean verify`）。

### Surefire

| 模块 | 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 37 | 125 | 0 | 0 | 1 |
| `sableos-channel-cli` | 8 | 57 | 0 | 0 | 0 |
| `sableos-cli` | 14 | 88 | 0 | 0 | 0 |
| `sableos-core` | 131 | 1013 | 0 | 0 | 0 |
| `sableos-memory` | 13 | 83 | 0 | 0 | 0 |
| `sableos-persona` | 6 | 98 | 0 | 0 | 0 |
| `sableos-provider` | 12 | 70 | 0 | 0 | 0 |
| `sableos-storage` | 36 | 196 | 0 | 0 | 0 |
| `sableos-tool` | 45 | 423 | 0 | 0 | 0 |
| `sableos-web` | 35 | 299 | 0 | 0 | 0 |
| **合计** | **337** | **2452** | **0** | **0** | **1** |

唯一跳过为 `ArtifactRetentionPostgresIT`（无 PostgreSQL 时 `assumeTrue`），与 062 无关。

### Failsafe

| 模块 | 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 3 | 12 | 0 | 0 | 0 |
| **合计** | **3** | **12** | **0** | **0** | **0** |

`PersonaIT`：**4/4 通过**。全仓总计 **2,464 项**（2,452 Surefire + 12 Failsafe），**0 失败、0 错误、1 跳过**。

## 4. PR #54 审查修复与回归证据

| 编号 | 修复 | 回归证据 |
| --- | --- | --- |
| P0-1 | Agent 工作区边界改为 `NOFOLLOW_LINKS` + 最近存在祖先/真实路径校验，写入前再次校验；`exists` 不再把目录软链视为不存在；`PersonaService` 映射为 `SYMLINK_ESCAPE` / `PATH_OUTSIDE_BOUNDARY`。 | `AgentStoreTest` 覆盖 Agent 目录、`agents/` 根、`AGENT.md` 三种软链且外部哨兵不变；`PersonaServiceTest` 覆盖 `agents/evil -> /tmp/outside`，断言 `SYMLINK_ESCAPE` 与外部零写入；fat JAR 同样验证。 |
| P1-1 | 收紧 SnakeYAML `LoaderOptions`；凭据遍历改为迭代式身份集合环检测，值与集合复制加深度上限；捕获 `StackOverflowError` 并转成 `INVALID_PERSONA_DEFINITION`；`PersonaStore.list` 继续隔离残余坏文件。 | `PersonaMarkdownCodecTest` 直接拒绝递归别名；`PersonaStoreTest` 放置坏文件后仍返回合法人格并产出诊断；57 条 codec 用例全绿。 |
| P1-2 | 新增 `CliProviders`，从系统属性/环境变量、工作区与当前目录 YAML/properties、classpath `application.yaml` 绑定真实 `sableos.providers`；`profile create` 用真实 provider 名与默认模型在写盘前校验。 | `PersonaCommandTest` 断言 `ghost-provider` 非零退出、零目录；fat JAR 复验；配置 provider 的默认模型与显式模型路径均成功。 |
| P1-3 | `ProvidersProperties.Provider` 新增可选 `default-model`；`PersonaInstantiator` 在省略 model 时只使用该默认值，显式值优先，无默认值则 `PROVIDER_REQUIRED`。 | `ProvidersPropertiesTest`、`PersonaInstantiatorTest`、`PersonaCommandTest` 覆盖默认模型、显式优先、无默认及未知 provider；fat JAR 三项均复验。 |
| P1-4 | 凭据键按 `_`/`-`/`.`/空格与 camelCase 分段，并对无分隔符的全小写拼接键做凭据后缀拒绝；覆盖 token/secret/password/credential/API key/private key/passphrase 等组合，同时保留 `max_tokens`、`token_limit`、`token_budget`、`max_output_tokens`、`tokenizer` 等合法键；含其他凭据段时不再被 token 计数例外放过。 | `PersonaMarkdownCodecTest` 参数化覆盖 auth/refresh/bearer/access/id/session/API/CSRF/OAuth token、`authtoken` 等拼接形式、API/private key、密码/secret/passphrase、`secret_max_tokens` 等拒绝项，以及 LLM token 计数与运行参数放行项。 |
| P1-5 | 管理台编辑保留原始 `recommendedSettings` 克隆，只覆盖/清空 UI 托管字段；新增 `max_history_turns` 输入；`top_p` 和任意扩展键原样保留。 | `scripts/persona-settings.test.mjs` 断言编辑无关字段保留 `max_history_turns`、`top_p` 与自定义对象键，显式清空只删除对应字段；EN/ZH 文案补齐。 |
| P2-1 | `PersonaCommand` / `ProfileCommand` 子命令改为 `Callable<Integer>`；所有校验/领域错误返回 `CommandLine.ExitCode.SOFTWARE`，成功返回 `0`；`SableOsCli.main` 以 Picocli 退出码结束进程。 | `PersonaCommandTest` 通过 `CommandLine.execute(...)` 断言 persona 不存在、内置只读、provider 未登记、缺默认模型等均非零；fat JAR 进程级退出码复验。 |
| P2-2 | 实例化预览绑定规范化表单签名；任何 persona、Agent 名、provider、model、tools、description 变化都会清空预览并使创建按钮不可用，预览/创建响应还做签名竞态复核。 | `scripts/persona-instantiation.test.mjs` 覆盖 Agent 名、provider/model、tools、description 变化后旧预览不匹配；页面仅在 `previewFresh` 时允许创建，并提交与预览一致的有效载荷。 |

## 5. TC-062 验收

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| TC-062-01 · 12 个内置预设加载与检索 | 通过 | `PersonaIT` 未认证 401、管理员读取 12 个 `BUILTIN`/`readonly=true`、source/category/keyword 过滤与稳定排序；`PersonaPresetCatalogTest` 覆盖缺项/非法预设快速失败。 |
| TC-062-02 · 自定义 CRUD 与只读保护 | 通过 | `PersonaIT` 创建→读取→更新→重启读回→删除；内置改删 `BUILTIN_READONLY`；普通用户写操作 403、未认证 401；5 字段信封断言。 |
| TC-062-03 · 路径穿越、软链与凭据拦截 | 通过 | `PersonaIT` 覆盖 `..`、`/etc/x`、Windows 盘符、大小写撞名、外部 symlink、`api-key` frontmatter、超 256 KiB；`AgentStoreTest` / `PersonaServiceTest` 增加 Agent 目标软链零写入；codec/store 测试增加递归 YAML 与凭据分段变体。 |
| TC-062-04 · Copy-in 预览、实例化与解耦 | 通过 | `PersonaIT` 预览零落盘、缺 provider 400、创建后可登记/运行、源修改/删除后目标 SHA-256 不变、同名再实例化 409；CLI 测试与 fat JAR 覆盖默认模型、显式模型、未知 provider、无默认模型和软链拒绝。 |
| TC-062-05 · CLI 与管理台端到端 | 通过（本轮范围说明） | fat JAR CLI 全链路与进程退出码已复验；前端本轮重跑 32 条 Node 逻辑回归、`vue-tsc` 和 Vite 构建。2026-12-21 的 Playwright/Chrome 浏览器走查记录保留，但本轮未重复执行浏览器自动化。当前管理台全站只有深色主题（`tokens.css` 固定 `color-scheme: dark`，无浅色切换入口），浅色主题未单独验证。 |

## 6. 已知边界

- **主题范围**：062 页面与现有管理台一致，仅支持深色主题；若后续全站引入浅色主题，需再补 `/admin/personas` 的浅色视觉回归。
- **浏览器回归**：本轮修复由前端逻辑单测、类型检查与静态构建覆盖；未重复运行 Playwright，浏览器证据沿用上一轮记录。
- **前端依赖审计**：`npm ci` 报 3 个 moderate 漏洞，属于既有 Vite/Vue 工具链，不在本 feature 变更范围；未执行 `npm audit fix --force` 以免越过本批边界。
- **外部服务**：本批不涉及真实 LLM、IM 渠道、知识库或多节点同步；实例化 smoke 使用已登记、无凭证的 `mock` Provider。
- **迁移**：无新增迁移，最终 Flyway 版本保持 **V22**。
