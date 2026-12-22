# 功能规格 — 人格库（`sableos-persona`）

**Feature**: `062-persona-library`

**Created**: 2026-12-20

**Status**: Implemented

**模块**: `sableos-persona`（parent POM 第 10 个模块）

**Flyway 迁移**: 无（文件系统即唯一事实源）

**Input**: [TechnicalSolution.md §10](../../docs/TechnicalSolution.md)、[constitution.md 原则 I / V / VIII](../../.specify/memory/constitution.md)、[ROADMAP-062-065](../ROADMAP-062-065.md)。

---

## 背景与目标

当前在 SableOS 中新建一个业务 Agent 需要维护者手工编写 `.sableos/agents/<name>/AGENT.md` 的 frontmatter 与任务指令正文。企业团队沉淀的常用角色（代码审查员、运维排障助手、产品分析、技术写作等）缺乏统一、可检索、可复用的模板入口。

本规格交付独立模块 `sableos-persona`，提供 **12 个内置只读人格预设** 与 **自定义人格 CRUD**，并通过 **copy-in（复制实例化）** 方式生成完全独立的 Agent 目录。

### 架构红线（非协商）

1. **只做 copy-in 模板库，不做运行时动态引用**：一旦实例化成 `.sableos/agents/<agentName>/AGENT.md`，该 Agent 与源人格彻底解耦；后续修改或删除自定义人格不得影响任何已创建的 Agent，亦不引入按名引用的人格市场或运行时依赖。
2. **严守「一个目录 = 一个 Agent」与模块边界**：不修改 `sableos-core` 的 ReAct 循环、执行器或 `Profile` 运行模型；不把人格库并入 `sableos-tool`（宪章原则 V）。
3. **无新增数据库表 / 迁移**：自定义人格以普通文件存储在 `.sableos/personas/` 下，天然支持用户编辑、Git 跟踪与备份。
4. **复用既有校验底座**：路径边界防穿越复用/抽提自 `sableos-core` 的 [AgentStore.java](../../sableos-core/src/main/java/com/sableos/core/agent/AgentStore.java) / [PathBoundaryChecker.java](../../sableos-core/src/main/java/com/sableos/core/filechange/PathBoundaryChecker.java)，frontmatter 与正文解析复用 [AgentLoader.java](../../sableos-core/src/main/java/com/sableos/core/agent/AgentLoader.java) 与 [AgentDefinitionFile.java](../../sableos-core/src/main/java/com/sableos/core/agent/AgentDefinitionFile.java)。

---

## User Scenarios & Testing

### User Story 1 — 浏览与检索内置及自定义人格（Priority: P1）

作为平台使用者或 Agent 维护者，我希望按来源、分类和关键词浏览内置与自定义人格，并查看其推荐工具、运行参数与提示词正文，以便快速选出合适的角色模板。

**优先级依据**: 人格库的首要价值是降低新建高质量 Agent 的门槛；内置预设开箱即用，零配置即可验收。

**Independent Test**: 无需创建任何自定义人格、无需配置 LLM key，启动后通过 REST 或 CLI 列出 12 个内置预设，按分类/关键词过滤并读取单条详情，确认全部标记 `readonly=true`。

**Acceptance Scenarios**:

1. **Given** 空工作区（`.sableos/personas/` 不存在或为空），**When** 调用 `GET /api/v1/personas` 或 `sableos persona list`，**Then** 返回随 JAR 内置的 12 个预设，均包含 `id`、`name`、`category`、`tags`、`summary`、`recommendedTools`、`source=BUILTIN`、`readonly=true`。（FR-001、FR-002）
2. **Given** 已存在内置预设与若干自定义人格，**When** 按 `source=custom`、`category` 或 `keyword` 检索，**Then** 仅返回匹配条目且结果按稳定排序（`source` → `category` → `id`）输出；查询不存在的 `id` 返回 `404`。（FR-002、FR-003）

---

### User Story 2 — 自定义人格 CRUD 与只读保护（Priority: P2）

作为团队负责人，我希望把验证好的人格沉淀到 `.sableos/personas/`，支持新建、修改与删除；同时保证内置预设不可篡改或删除，任何路径穿越或恶意内容都被拒绝。

**优先级依据**: 企业需要维护自有岗位模板与规范，而内置预设作为基线必须受保护。

**Independent Test**: 创建自定义人格 `team-reviewer` → 更新正文与标签 → 列出/查看确认持久化 → 尝试 `PUT`/`DELETE` 内置预设确认被拒 → 尝试 `../escape`、绝对路径、明文密钥字段确认被拒 → 删除 `team-reviewer` 确认磁盘目录被清理。

**Acceptance Scenarios**:

1. **Given** 已认证且具备管理权限的调用方，**When** `POST /api/v1/personas` 创建合法自定义人格，**Then** 文件落盘 `.sableos/personas/<id>/PERSONA.md`，返回 `source=CUSTOM`、`readonly=false` 且重启后仍可读取。（FR-004、FR-005）
2. **Given** 目标 `id` 为内置预设，**When** 尝试 `PUT` 或 `DELETE`，**Then** 返回 `403` 或 `409`（明确拒绝原因码 `BUILTIN_READONLY`），内置目录与返回值保持不变。（FR-005）
3. **Given** 自定义人格创建请求含 `..`、前导 `/`、Windows 盘符、符号链接目标或 frontmatter 含明文密钥（如 `api-key` / `token` / `secret`），**When** 提交校验，**Then** 返回 `400` 且磁盘零写入。（FR-006）

---

### User Story 3 — Copy-in 实例化为独立 Agent 并完全解耦（Priority: P1）

作为 Agent 维护者，我希望选中某个人格后一键（或一条 CLI 命令）生成独立的 Agent 目录，并指定实际使用的 `provider` 与工具范围；生成后即便源人格被修改或删除，该 Agent 仍能正常加载与运行。

**优先级依据**: copy-in 解耦是本模块最核心的契约；若只读列表没有实例化能力，人格库无法形成闭环。

**Independent Test**: 先用 `previewOnly=true` 预览生成后的 `AGENT.md`，确认未写盘；再执行实例化生成 `my-reviewer` 并经 `AgentLifecycleService` 注册；随后修改/删除源自定义人格，重新加载并运行 `my-reviewer`，确认其指令与配置完全不受影响。

**Acceptance Scenarios**:

1. **Given** 合法的人格模板 `id` 与已注册 `provider`，**When** 调用 `POST /api/v1/personas/{id}/instantiate`（或 `sableos profile create my-reviewer --persona <id>`），**Then** 生成 `.sableos/agents/my-reviewer/AGENT.md`，通过 `AgentLoader.deriveProfile` 校验并立即可在 Agent 列表中查到。（FR-007、FR-008）
2. **Given** `my-reviewer` 由自定义人格 `team-reviewer` copy-in 生成，**When** 更新或删除 `team-reviewer`，**Then** `.sableos/agents/my-reviewer/AGENT.md` 的 SHA-256 与运行行为逐字节不变。（FR-007）
3. **Given** 目标 Agent 名 `my-reviewer` 已存在，**When** 再次发起实例化，**Then** 默认返回 `409`（`AGENT_ALREADY_EXISTS`），原目录零变更。（FR-008）

---

### User Story 4 — 管理台、CLI 与REST 体验一致（Priority: P3）

作为日常使用者，我希望在管理台 `/admin/personas` 中直观浏览、搜索、维护自定义人格并弹出「基于此人格创建 Agent」向导；在 CLI 中使用等价子命令，三端字段与错误语义保持一致。

**优先级依据**: REST 与核心服务闭环后，前端与 CLI 为主要交付面。

**Independent Test**: 启动服务后在管理台完成浏览、过滤、新建/编辑/删除自定义人格及预览并创建 Agent；再通过 `sableos persona list/show/create/delete` 与 `sableos profile create --persona` 核对一致结果。

**Acceptance Scenarios**:

1. **Given** 管理台已打开 `/admin/personas`，**When** 切换中英文并筛选内置/自定义，**Then** 卡片/列表、只读徽标与详情抽屉渲染无错且零 `v-html`；内置项不显示删除/保存按钮（或禁用并说明只读）。（FR-009、FR-010）

---

### Edge Cases

- **同名冲突（内置 vs 自定义）**：创建自定义人格时若 `id` 与任意内置预设同名（忽略大小写，兼容 Windows/macOS 文件系统），必须返回 `409`（`PERSONA_ID_CONFLICT`），避免遮蔽或误读。
- **并发写与原子落盘**：同一自定义人格并发更新采用按规范化 `id` 分条的 `ReentrantLock`（禁止 `synchronized` 做文件 IO，避免 JDK 21 钉住虚拟线程）+ 同目录临时文件原子替换。
- **模板推荐了当前未注册/不可用的工具**：`instantiate` 允许保留推荐工具并在预览与返回中给出 `warnings`（与 `AgentLoader`「未注册工具只告警不丢弃」策略一致），但**禁止**自动扩权或绕过沙箱白名单。
- **超长正文 / 非法 UTF-8 / 二进制混入**：单份 `PERSONA.md` 大小上限默认 `256 KiB`（可配 `sableos.persona.max-file-bytes`），超限或非法编码直接拒绝。
- **外部手工编辑 `.sableos/personas/`**：遵循无脏缓存原则，读取时实时读盘校验；若某个手工修改后的文件解析失败，列表接口将该条目隔离报告诊断告警（不拖垮其余合法预设/人格）。
- **symlink 逃逸**：`.sableos/personas/<id>/` 或 `PERSONA.md` 若为指向根目录外的符号链接，一律按越界拒绝。

---

## Requirements

### Functional Requirements

- **FR-001** `sableos-persona` 作为独立 Maven 模块加入 parent POM，仅依赖 `sableos-core` 与必要标准库/YAML 解析（不得反向修改 `sableos-core` 的 ReAct 与执行链）。
- **FR-002** `PersonaPresetCatalog` 随 JAR 资源内置 **12 个只读人格预设**（见下表），启动期完成 Schema 校验，任何预设缺失或格式错误均快速失败。
- **FR-003** 提供统一查询能力：支持按 `source`（`ALL` / `BUILTIN` / `CUSTOM`）、`category`、`keyword`（匹配 `id`、`name`、`summary`、`tags`）过滤，输出固定排序。
- **FR-004** `PersonaStore` 以 `${sableos.root:.sableos}/personas/<id>/PERSONA.md` 持久化自定义人格，支持 `create` / `update` / `delete` / `get` / `list`，无需任何 Flyway 迁移。
- **FR-005** 内置预设恒为 `readonly=true`，任何 `update` / `delete` / 覆盖同名 `create` 均须显式拒绝并返回稳定原因码（`BUILTIN_READONLY` / `PERSONA_ID_CONFLICT`）。
- **FR-006** 严格路径与内容安全校验：`id` 匹配 `^[a-z0-9][a-z0-9-]{1,62}$`（小写字母、数字、连字符，防大小写冲突与路径穿越）；做 `toRealPath` 边界复检；拒绝 symlink 逃逸；frontmatter 禁止包含 `api-key`、`apiKey`、`token`、`secret`、`password` 等凭据键；日志输出动态字符串必须执行 `replaceAll("[\r\n]", "_")` 净化。
- **FR-007** `instantiate(personaId, request)` 采用严格 **copy-in 语义**：生成独立 `.sableos/agents/<agentName>/AGENT.md`（写入来源备注注释如 `<!-- instantiated-from: ... -->`，但不写入运行时引用字段），生成后必须调用既有 `AgentLoader.deriveProfile` 校验并通过 `AgentLifecycleService` 注册；源人格后续变更/删除对已创建 Agent 零影响。
- **FR-008** `instantiate` 支持 `previewOnly=true` 只读预览合并后的 `AGENT.md` 与 `warnings`；默认禁止覆盖已有 Agent（冲突返回 `409`）。创建时允许调用方显式覆写 `provider.name`、`provider.model`、`tools` 与描述字段；`provider.name` 必须显式指定且已登记在 `sableos.providers`，`provider.model` 省略时只从该 provider 的 `default-model` 解析，未登记或无默认模型时返回 `400`，禁止猜测或静默回落。
- **FR-009** 暴露 REST API（沿用 5 字段 `ApiResponse` 契约，含 `traceId`）与 CLI 子命令，复用 018 `AccessAuthorizer`：`enforced` 模式下写操作（创建/更新/删除/实例化）要求已认证管理员主体，只读查询按安全模式约束。
- **FR-010** 管理台新增 `/admin/personas` 路由（同步更新 `en.ts` 双语文案并手工执行 `npm ci && npm run build` 刷新 `static/admin/**`），复用既有布局、弹窗、表单与空/错态组件，严禁使用 `v-html`。

### 12 个内置人格预设基线清单

| # | `id` | 名称 | 分类 (`category`) | 典型推荐工具（不自动授权，实例化时核对） |
| --- | --- | --- | --- | --- |
| 1 | `software-engineer` | 后端/全栈研发工程师 | `engineering` | `read_file`, `edit_file`, `multi_edit`, `write_file`, `grep`, `glob`, `shell`, `todo_write`, `read_todos` |
| 2 | `code-reviewer` | 代码审查专家 | `engineering` | `read_file`, `grep`, `glob`, `list_dir`, `shell` |
| 3 | `qa-engineer` | 测试与质量保障工程师 | `engineering` | `read_file`, `edit_file`, `write_file`, `grep`, `glob`, `shell`, `todo_write` |
| 4 | `system-architect` | 架构评审顾问 | `engineering` | `read_file`, `grep`, `glob`, `list_dir`, `todo_write` |
| 5 | `sre-troubleshooter` | 运维与故障排查助手 | `operations` | `read_file`, `grep`, `shell`, `http_get`, `todo_write` |
| 6 | `security-auditor` | 安全与合规审查员 | `security` | `read_file`, `grep`, `glob`, `list_dir` |
| 7 | `product-analyst` | 产品需求分析师 | `product` | `read_file`, `write_file`, `save_memory`, `recall_memory`, `todo_write` |
| 8 | `data-analyst` | 数据分析助理 | `data` | `read_file`, `shell`, `write_file`, `todo_write` |
| 9 | `research-assistant` | 行业与技术调研员 | `research` | `http_get`, `read_file`, `write_file`, `save_memory`, `recall_memory` |
| 10 | `technical-writer` | 技术文档与规范写手 | `content` | `read_file`, `edit_file`, `write_file`, `grep`, `glob` |
| 11 | `support-specialist` | 客户支持与 FAQ 专家 | `support` | `read_file`, `recall_memory`, `save_memory`（063 落地后可推荐绑知识库） |
| 12 | `general-assistant` | 通用办公效率助手 | `general` | `read_file`, `write_file`, `save_memory`, `recall_memory`, `todo_write` |

### Key Entities & File Format

```yaml
# .sableos/personas/<id>/PERSONA.md
---
id: team-reviewer
name: 团队代码审查员
category: engineering
summary: 按团队规范执行只读代码审查并输出分级问题清单
tags: [java, review, readonly]
version: 1
recommended_tools:
  - read_file
  - grep
  - glob
recommended_settings:
  max_iterations: 8
  temperature: 0.2
---
# 角色职责
...（直接作为 copy-in 后 AGENT.md 的任务指令正文）...
```

### API / CLI / Config 契约概要

**REST API**：

| 方法与路径 | 说明 | 关键错误码 |
| --- | --- | --- |
| `GET /api/v1/personas?source=&category=&keyword=` | 列出预设 + 自定义人格 | `400` 非法枚举 |
| `GET /api/v1/personas/{id}` | 读取单个人格详情与模板正文 | `404` 不存在 |
| `POST /api/v1/personas` | 创建自定义人格 | `400` 校验失败、`409` 重名/撞内置、`401/403` |
| `PUT /api/v1/personas/{id}` | 更新自定义人格 | `400`、`403/409` 内置只读、`404` |
| `DELETE /api/v1/personas/{id}` | 删除自定义人格 | `403/409` 内置只读、`404` |
| `POST /api/v1/personas/{id}/instantiate` | copy-in 生成新 Agent（支持 `previewOnly`） | `400` 缺 provider/非法名、`404`、`409` Agent 已存在 |

**CLI**：
- `sableos persona list [--source builtin|custom] [--category <cat>] [--keyword <kw>]`
- `sableos persona show <id>`
- `sableos persona create <id> --file <PERSONA.md>`
- `sableos persona delete <id> [--yes]`
- `sableos profile create <agentName> --persona <id> --provider <name> [--model <model>]`
  - `--provider` 必须引用 `sableos.providers` 中已登记的 provider；未登记时在写盘前拒绝并返回非零退出码。
  - `--model` 可省略：省略时使用该 provider 的 `default-model`；显式值时优先使用显式值。provider 未配置默认模型时拒绝并返回非零退出码。

**配置项**（`application.yaml`）：
- `sableos.persona.dir`: 默认 `${sableos.root:.sableos}/personas`
- `sableos.persona.max-file-bytes`: 默认 `262144`（256 KiB）
- `sableos.persona.custom-write-enabled`: 默认 `true`
- `sableos.providers[].default-model`: 可选；`profile create --persona` 省略 `--model` 时的唯一回落来源

---

## Success Criteria

- **SC-001** 启动即提供全部 12 个只读内置预设；`GET /api/v1/personas` 与 `sableos persona list` 输出一致、零配置可用。（FR-001、FR-002、FR-003）
- **SC-002** 自定义人格 CRUD 在重启后持久化；内置预设改删、路径穿越、symlink 逃逸、大小写撞名、明文凭据键 100% 被拦截且磁盘零残留。（FR-004、FR-005、FR-006）
- **SC-003** 基于预设与自定义人格 copy-in 生成的 Agent 均可通过 `AgentLoader.deriveProfile` 与实际运行；修改/删除源自定义人格后，已创建 Agent 文件哈希与运行结果不变。（FR-007、FR-008）
- **SC-004** 管理台 `/admin/personas` 在中英文与深浅主题下可用，零 `v-html`、零控制台错误，并与 REST/CLI 保持契约一致。（FR-009、FR-010）

---

## Assumptions & 跨规格衔接

- `sableos-persona` 不负责 Skill 绑定（软链接仍由 `028` 管理）和知识库绑定（由 `063` 负责）。
- `sableos-persona` 不改动 `sableos-core` 任何既有运行契约；仅在必要时抽提纯工具类的路径/frontmatter 解析助手。
- 在 `065` 多节点模式下，自定义人格如需跨节点共享，须纳入共享配置/存储同步范围（见 [065](../065-multi-node-deployment/spec.md)）。

---

## Harness 与完成门禁

### 验收用例

| 用例 | 优先级与类型 | 需求追溯 | 前置与测试数据 | 执行步骤 | 通过判据 | 实跑状态 |
| --- | --- | --- | --- | --- | --- | --- |
| TC-062-01 · 12 个内置预设加载与检索 | P1 / 契约、启动 | FR-001、FR-002、FR-003、SC-001 | 隔离空 `.sableos/` | 启动校验预设数、Schema 合法性，按 `source`/`category`/`keyword` 查询 | 12 项全部 `BUILTIN` + `readonly=true`，过滤精确，排序稳定，非法预设启动期快速失败 | 已通过（`PersonaIT` + 预设/服务单测） |
| TC-062-02 · 自定义 CRUD 与只读保护 | P1 / 权限、持久化 | FR-004、FR-005、SC-002 | 临时工作区 + 两套测试上下文模拟重启 | 创建→读取→更新→重启读回→尝试改删内置→删除自定义 | 自定义跨重启完整保留，内置改删返回 `BUILTIN_READONLY`，`enforced` 未认证 `401` | 已通过（`PersonaIT`） |
| TC-062-03 · 路径穿越、软链与凭据拦截 | P1 / 安全、边界 | FR-006、SC-002 | 构造 `../x`、`/etc/x`、`C:\x`、大小写撞内置名、外部 symlink、含 `api-key` frontmatter、超 256 KiB | 依次提交创建/读取/删除 | 全部拒绝并返回明确错误码，目录外零文件读写 | 已通过（`PersonaIT` + 边界单测） |
| TC-062-04 · Copy-in 预览、实例化与解耦 | P1 / 核心链路 | FR-007、FR-008、SC-003 | 已注册 mock Provider，新建自定义人格 `p-custom` | `previewOnly=true` 核对未落盘→实例化 `a-from-p`→记录 SHA-256→修改并删除 `p-custom`→重载并运行 `a-from-p`→同名再实例化 | 预览零写盘；`a-from-p` 成功注册并可运行；源修改/删除后哈希与行为不变；重复实例化返回 `409` | 已通过（`PersonaIT`） |
| TC-062-05 · CLI 与管理台端到端 | P2 / UI、集成 | FR-009、FR-010、SC-004 | 隔离实例 + Playwright | 跑 CLI 四命令与 `--persona`；浏览器验证列表/过滤/CRUD/预览创建/EN-ZH 切换 | 零 HTTP >= 400 错误，无 `v-html`，三端结果一致 | 已通过（真实 CLI + Chrome；浅色主题因全站无切换入口未验证） |

### 完成检查表

- [x] **H0 开工与依赖** 核对 parent POM、宪章 I/V/VIII、`AgentLoader`/`AgentStore` 复用点，确认无 Flyway 迁移。
- [x] **H1 设计保真** 核对 copy-in 语义、12 个内置预设、REST/CLI/管理台契约。
- [x] **H2 跨功能回归** 回归 `AgentLoader*`、`AgentStore*`、`AgentLifecycleServiceTest`、`ArchitectureTest`。
- [x] **H3 依赖核实** 确认无新增不必要的第三方依赖（复用 SnakeYAML / Spring Web）。
- [x] **H4 全局不变量** 核对无 `synchronized` 阻塞 IO、CRLF 净化字面形态、5 字段响应信封、无明文密钥落盘。
- [x] **H5 实现质量** `mvn -B clean verify` 全绿（含 Spotless/Checkstyle/PMD-P3C/SpotBugs），管理台 `npm ci && npm run build` 产物入库。
- [x] **H6 验收与留证** 补齐 `acceptance-report.md`、`TEST-*.xml` 实跑计数、浏览器留证与提交记录。
