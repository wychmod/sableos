# 062 人格库验收报告

> 2026-12-21。基线 `8bd5160`，分支 `docs/p2-specs`，实现提交 `3160374`。范围仅 `062-persona-library`（T001–T022）；未启动 063/064/065，未改 `.github/workflows/**`，未新增 Flyway 迁移（仍为 **V22**）。

## 1. 交付结果

| 范围 | 交付 |
| --- | --- |
| 模块边界 | 新增第 10 个模块 `sableos-persona`；仅依赖 `sableos-core`、JDK 与父 POM 既有 SnakeYAML。`com.sableos.core..` 未反向依赖 persona；`ArchitectureTest` 已纳入边界。 |
| 领域与存储 | 12 份内置只读预设、`PERSONA.md` YAML 编解码、边界/软链/凭据/大小校验、按 id 分条 `ReentrantLock` 与原子写入、坏文件诊断隔离、`PersonaService` 查询/CRUD/copy-in 编排。 |
| Copy-in | `PersonaInstantiator` 生成独立 `AGENT.md`，含来源注释但无运行时引用字段；显式 provider、预览零写盘、重复 Agent `409`、源人格改删后目标文件哈希不变。 |
| REST 与鉴权 | `/api/v1/personas` 列表/详情/CRUD/实例化共 6 类端点；沿用 5 字段信封与 018 `AccessAuthorizer`，读取要求认证、写入/实例化要求管理员；稳定原因码映射到 400/403/404/409/500。 |
| CLI | `persona list/show/create/delete` 与 `profile create --persona/--provider/--model`；`init` 同步创建 `personas/`。 |
| 管理台 | `/admin/personas` 列表、筛选、详情、自定义 CRUD、预览并创建 Agent、EN/ZH；零 `v-html`。`npm ci && npm run build` 已刷新入库 `static/admin/**`。 |

## 2. 实跑命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 成功，全部模块格式已应用。 |
| `mvn -B clean verify` | **BUILD SUCCESS**（3 分 32 秒）；Spotless、Checkstyle、PMD/P3C、SpotBugs、ArchUnit、Surefire、Failsafe 全部通过。 |
| `npm ci && npm run build` | 成功，`vue-tsc` 与 Vite 构建通过（148 modules）；`static/admin/**` 已刷新。`npm audit` 报 3 个 moderate，来自既有前端工具链，本批未升级。 |
| 真实 fat JAR CLI smoke | `persona list`、`show code-reviewer`、`create`、`list --source custom`、`delete --yes`、`profile create --persona software-engineer` 全部通过；落盘/删除路径与 `instantiated-from: BUILTIN:software-engineer` 已断言。 |
| 真实服务 + Playwright + Chrome | 隔离工作区、临时管理员主体；完成 12 项列表、`code-reviewer` 过滤/清除、创建 `ui-smoke-persona`、编辑、预览、创建 `ui-smoke-agent`、EN/ZH 切换、删除。零 API `>= 400`、零控制台错误。 |

## 3. 精确测试计数

口径：读取各模块 `target/{surefire,failsafe}-reports/TEST-*.xml` 的根 `tests` / `failures` / `errors` / `skipped` 属性（不汇总 `.txt`）。快照时间：2026-12-21 01:05（最终 `clean verify`）。

### Surefire

| 模块 | 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 37 | 125 | 0 | 0 | 1 |
| `sableos-channel-cli` | 8 | 57 | 0 | 0 | 0 |
| `sableos-cli` | 14 | 83 | 0 | 0 | 0 |
| `sableos-core` | 131 | 1010 | 0 | 0 | 0 |
| `sableos-memory` | 13 | 83 | 0 | 0 | 0 |
| `sableos-persona` | 6 | 43 | 0 | 0 | 0 |
| `sableos-provider` | 12 | 69 | 0 | 0 | 0 |
| `sableos-storage` | 36 | 196 | 0 | 0 | 0 |
| `sableos-tool` | 45 | 423 | 0 | 0 | 0 |
| `sableos-web` | 35 | 299 | 0 | 0 | 0 |
| **合计** | **337** | **2388** | **0** | **0** | **1** |

唯一跳过为 `ArtifactRetentionPostgresIT`（无 PostgreSQL 时 `assumeTrue`），与 062 无关。

### Failsafe

| 模块 | 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 3 | 12 | 0 | 0 | 0 |
| **合计** | **3** | **12** | **0** | **0** | **0** |

`PersonaIT`：**4/4 通过**。全仓总计 **2,400 项**（2,388 Surefire + 12 Failsafe），**0 失败、0 错误、1 跳过**。

## 4. TC-062 验收

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| TC-062-01 · 12 个内置预设加载与检索 | 通过 | `PersonaIT` 未认证 401、管理员读取 12 个 `BUILTIN`/`readonly=true`、source/category/keyword 过滤与稳定排序；`PersonaPresetCatalogTest` 覆盖缺项/非法预设快速失败。 |
| TC-062-02 · 自定义 CRUD 与只读保护 | 通过 | `PersonaIT` 创建→读取→更新→重启读回→删除；内置改删 `BUILTIN_READONLY`；普通用户写操作 403、未认证 401；5 字段信封断言。 |
| TC-062-03 · 路径穿越、软链与凭据拦截 | 通过 | `PersonaIT` 覆盖 `..`、`/etc/x`、Windows 盘符、大小写撞名、外部 symlink、`api-key` frontmatter、超 256 KiB；目录外零写入。 |
| TC-062-04 · Copy-in 预览、实例化与解耦 | 通过 | `PersonaIT` 预览零落盘、缺 provider 400、创建后可登记/运行、源修改/删除后目标 SHA-256 不变、同名再实例化 409。 |
| TC-062-05 · CLI 与管理台端到端 | 通过（带边界说明） | 真实 JAR CLI 全链路通过；Playwright + Chrome 完成列表、过滤、CRUD、预览创建、EN/ZH 与删除，零 API `>= 400`、零控制台错误。当前管理台全站只有深色主题（`tokens.css` 固定 `color-scheme: dark`，无浅色切换入口），故浅色主题未单独验证。 |

## 5. 已知边界

- **主题范围**：062 页面与现有管理台一致，仅支持深色主题；若后续全站引入浅色主题，需再补 `/admin/personas` 的浅色视觉回归。
- **前端依赖审计**：`npm ci` 报 3 个 moderate 漏洞，属于既有 Vite/Vue 工具链，不在本 feature 变更范围；未执行 `npm audit fix --force` 以免越过本批边界。
- **外部服务**：本批不涉及真实 LLM、IM 渠道、知识库或多节点同步；实例化使用已注册的 `mock` Provider 完成验收。
- **迁移**：无新增迁移，最终 Flyway 版本保持 **V22**。
