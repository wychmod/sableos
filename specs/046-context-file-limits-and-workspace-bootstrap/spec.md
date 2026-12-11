# 功能规格 — 规则文件读取限额与工作区级 bootstrap 默认清单

**Feature**: `046-context-file-limits-and-workspace-bootstrap`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 §7.2 的两条合并](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#72-上下文预算与工具结果分层)——
「限制系统消息规则文件的读取大小」与「为所有 Agent 增加工作区级 `bootstrap` 默认清单」。

## 背景与目标

`ContextLoader`（`sableos-core/.../context/ContextLoader.java`）负责把 Agent 定义正文、`bootstrap` 启动文件与绑定的
Skill 元信息拼成 system prompt。现状有两个缺口：

- **规则文件按字节无上限**：`readFile(Path)` 用 `Files.readString(file, UTF_8)` 整读。`AGENT.md` 正文来源文件与每个
  `bootstrap` 文件都没有大小限制；一个误把整本手册粘进去的 `AGENTS.md` 会被完整送进模型，挤占 019 的上下文预算，
  且报错点在预算检查而不是「哪个文件太大」，用户难以定位。（待办原文）
- **每个 Agent 必须自己写 `bootstrap`**：工作区共享的 `AGENTS.md` 要在每个 `AGENT.md` 的 frontmatter 里各写一遍，
  新增或已有的 Agent 都容易漏配，也就容易「同一份共享规则只被一半 Agent 看到」。（待办原文）

本规格交付：**单文件字节上限（超限 fail-fast，绝不发半份规则）** 与 **工作区级 `bootstrap` 默认清单（先默认后 Agent、
按规范化相对路径去重）**。默认值均保持既有行为不变：上限默认 1 MiB，默认清单默认空列表。

## User Scenarios & Testing

### 用户故事 1 — 规则文件超限时明确失败，而不是把半份规则发给模型（P1）

作为运维人员，我希望某个规则文件过大时，本次请求**整体失败**并明确告诉我**是哪个文件、上限是多少**；
我绝不想看到模型收到半份规则后执行错误的行为。

**优先级依据** 半份规则比没有规则更危险：模型会按缺了一半的约定继续执行且无从察觉，问题只能在业务结果上暴露。
这是正确性缺陷，排在便利性之前。

**独立验收** 用普通文件、恰好达到上限、超限三种文件（内容含中文以证明按字节计）各跑一次，并断言超限时
零模型调用。

**验收场景**

1. 给定上限内的 `AGENT.md` / `bootstrap` 文件，当组装 system prompt 时，文件内容**完整**进入提示词。（FR-001、FR-002）
2. 给定恰好等于上限的文件（含中文），当组装时，仍**完整加载**、不报错——上限是「≤」而不是「<」。（FR-003）
3. 给定超过上限的文件，当组装时，抛错并**点名相对路径与上限字节数**，本次规则组装**停止**，**零模型调用**。（FR-004、FR-005）
4. 上限按**字节**计：同样字数的中文因其 UTF-8 编码占更多字节，会更早触发上限。（FR-003）

### 用户故事 2 — 工作区一处配置，所有 Agent 都看到共享规则（P2）

作为工作区管理员，我只想在工作区配置里写一次 `AGENTS.md`，现有 Agent 和以后新建的 Agent 都能看到这份共享规则；
同时，带专用启动文件的 Agent 仍加载自己的文件；同一份 `AGENTS.md` 若在两处都写了，系统消息里只出现一次。

**优先级依据** 属于配置便利与一致性，不改动安全或正确性语义；不开启时（默认空清单）行为完全不变，风险可控。

**独立验收** 在默认清单里配一次 `AGENTS.md`，核对：未在自己的 frontmatter 写它的 Agent 也能在 system prompt 中
看到共享规则；带专用 `bootstrap` 的 Agent 两者都加载；默认与 Agent 同时引用 `AGENTS.md` 时只出现一次。

**验收场景**

1. 给定默认清单为空，当组装时，输出与改动前**逐字节一致**（回归）。（FR-006）
2. 给定默认清单非空，当组装时，**先加载默认清单、再加载 Agent 自己的 `bootstrap`**，顺序稳定。（FR-007）
3. 给定同一文件（含路径规范化的等价写法，如 `AGENTS.md` 与 `./AGENTS.md`）在两处被引用，当组装时，
   **只加载一份**。（FR-008）
4. 给定一个此前不存在的 Agent（新建），当组装时，同样带上默认清单。（FR-009）
5. 默认清单里的缺失文件按既有语义 **WARN 跳过**，不阻断组装。（FR-010）

## Requirements

### 功能需求

- **FR-001** 新增配置项 `sableos.context.rules.max-file-bytes`，默认 `1048576`（1 MiB），并写入 `application.yaml`。
- **FR-002** 上限作用于 `ContextLoader` 加载的 **`AGENT.md` 正文来源文件** 与 **每个 `bootstrap` 文件**。
- **FR-003** 上限按**字节**计（UTF-8）；恰好等于上限的文件可完整加载。读取按「上限 + 1」探测，不先整读再判。
- **FR-004** 超限时 **fail-fast**：抛出 `ContextRuleFileTooLargeException`，message 含**相对路径 + 上限字节数**；
      本次规则组装停止，**不返回截断内容**。
- **FR-005** 超限时**不得发起模型调用**：`PromptBuilder` / `ReActLoop` 在组装阶段即失败；018 运行终态 `FAILED` +
      `terminalReason = CONTEXT_RULE_FILE_TOO_LARGE`；同步 Web 入口映射 HTTP 400。
- **FR-006** 新增配置项 `sableos.context.bootstrap.defaults`，默认**空列表**；为空时加载行为与改动前逐字节一致。
- **FR-007** 装配层把「工作区默认清单 + Agent 自己的 `bootstrap`」合成一个有序列表传给 `ContextLoader`；
      **先默认后 Agent**。
- **FR-008** 合并时按**规范化后的相对路径**去重（`Path.normalize()` + 分隔符统一），同一文件只加载一次。
- **FR-009** 默认清单对**所有 Agent** 生效（已有与新建），不区分创建时间。
- **FR-010** 默认清单与 Agent `bootstrap` 的缺失文件处理不变：记 WARN 后跳过。
- **FR-011** 上限非正（`≤ 0`）在**启动期快速失败**，不静默回落。
- **FR-012** 默认清单的定位根与 `Profile.bootstrap()` 相同（`sableos.root` / 工作区根），不另起根目录语义；
      允许工作区内子目录相对路径。
- **FR-013** 保留 019 的模型请求**总预算检查**（`PromptBuilder.buildWithBudget` 与 `BudgetExceededException`），
      本规格不改变它。
- **FR-014** 不新增 Flyway 迁移，不改审计表结构。

### 关键实体

- **规则文件上限**：单个 `AGENT.md` 正文来源文件 / `bootstrap` 文件的字节上限，配置键 `sableos.context.rules.max-file-bytes`。
- **工作区 bootstrap 默认清单**：有序相对路径列表，配置键 `sableos.context.bootstrap.defaults`，定位根 = 工作区根。
- **超限异常** `ContextRuleFileTooLargeException`：携带 `relativePath` 与 `maxFileBytes`，`ERROR_CODE = CONTEXT_RULE_FILE_TOO_LARGE`。

## Success Criteria

- **SC-001** 普通文件、恰好上限、超限三态各有自动化用例，覆盖含中文的 UTF-8 文件；超限用例断言消息含相对路径与上限。
- **SC-002** 超限时断言 `ProviderService` 零交互（本次未向模型发送不完整规则）。
- **SC-003** 默认清单为空时输出与改动前逐字节一致（回归用例）。
- **SC-004** 默认 + Agent 顺序、重复只一份、新建 Agent 自动带上默认清单均有用例。
- **SC-005** 全量 `mvn -B verify` 全绿，测试数 ≥ 基线 1683（Surefire）+ 8（Failsafe），无新增依赖、无新增迁移。

## Assumptions

- 上限默认 1 MiB 远高于正常规则文件（通常几 KiB 到几十 KiB），不会破坏既有工作区。
- 上限只作用于**规则文件**（`AGENT.md` 正文来源 / `bootstrap`），不影响 Skill 正文按需读取（那是 028 的 `load_skill_body`，
  有自己的校验，不在本规格范围）。
- 去重按**相对路径文本**判等（规范化后），不做真实路径（`toRealPath`）解析——规则文件不跟随软链，避免在热路径上做 IO。
  **代价（049 / N-7）**：同一文件的相对 / 绝对两种写法不去重，会各加载一次（只影响 token，不影响内容正确性）。
- 默认清单的缺失文件沿用既有 WARN 语义（不 fail-fast），因为工作区配置可能分环境；只有**超限**才 fail-fast。

## Clarifications

- **Q：上限是「字符」还是「字节」？** A：字节。待办原文明确「核对上限按字节计算」，中文等多字节字符按其 UTF-8
  字节数计入。验收用例用纯中文内容证明这一点（字数远小于上限但字节数越限）。
- **Q：超限后的错误如何呈现给用户？** A：分三层。① `ContextRuleFileTooLargeException` 的 message 即固定句式
  「系统消息规则文件超过单文件字节上限：file=<相对路径> limit=<N> bytes」；② 018 运行终态 `FAILED` +
  `terminalReason = CONTEXT_RULE_FILE_TOO_LARGE`，`errorMessage` 带同一句式（经脱敏）。③ 同步 Web 入口映射 HTTP 400，
  message 同上（异常不继承 `IllegalArgumentException`，走专用 handler，避免与通用 400 的原样回显混淆）。
- **Q：默认清单和 Agent `bootstrap` 的重复如何判定？** A：按 `Path.normalize()` 后的相对路径文本（分隔符统一为 `/`）判等。
  `./AGENTS.md` 与 `AGENTS.md` 视为同一份；`agents/x/a.md` 与 `agents/x/../x/a.md` 也视为同一份。不做 `toRealPath`，
  理由见 Assumptions。
- **Q：默认清单能不能用绝对路径？** A：定位根与 `Profile.bootstrap()` 相同（工作区根），语义上应是工作区内相对路径；
  与既有 `bootstrap` 一致，不额外禁止绝对路径（它就是会让 `bootstrapDir.resolve(abs)` 得到该绝对路径），
  但本规格不为其提供保证，且默认清单为工作区显式启用，由运维负责。
  **049 / N-7（已知边界）**：同一文件的相对 / 绝对两种写法（`AGENTS.md` 与 `/abs/ws/AGENTS.md`）**不会去重**，
  会各加载一次、prompt 里出现两份正文。去重键是规范化后的相对路径文本（见上一条），不做真实路径判等，
  理由与代价见 Assumptions。这是有意取舍，不是缺陷；要改须先解决热路径 IO 问题。
- **Q：为什么 `ContextRuleFileTooLargeException` 不继承 `IllegalArgumentException`？** A：项目既有的通用
  `IllegalArgumentException` → 400 会**原样回显** `ex.getMessage()`；本异常是领域失败，用独立类型 + 精确 handler 才能
  与「参数格式非法」区分，并与 `WhitelistValidationException` 的既有取舍一致。

## 范围之外

- 不改 019 的模型请求总预算策略（本规格只是**新增一层更早的单文件闸门**）。
- 不改 Skill 正文按需读取（`readBoundSkillBody`）的校验（028）。
- 不引入文件内容缓存或摘要；每次组装仍现读文件（技术方案 §8.3）。
- 不做前端管理页面；配置只走 `application.yaml` / 环境变量。
- 不新增 Flyway 迁移。
