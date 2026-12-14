# 功能规格 — 按当前 Agent 的 Skill 绑定读取包内参考资料

**Feature**: `050-skill-resource-read`

**Created**: 2026-12-13

**Status**: Implemented

**Input**: [阶段一待办 §7.4](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#74-远端-mcp-与-skill-分发) 新增条目——
「按当前 Agent 的 Skill 绑定读取包内参考资料。支持用 Skill 名称和包内相对路径按需读取文本资料，例如
`references/debugging.md`。复用 `load_skill_body` 的绑定校验，确认目标的真实路径位于该 Skill 包内。
读取受现有工具授权、审计和输出上限约束。」

> 本地报告未跟踪本批新增段落（基线 `main@05b4e5f` 上该段落只存在于协调者分支的 `9f7d560`），
> 因此待办原文以任务下发时的内联文本为准；恢复报告勾选由协调者统一处理。

## 背景与目标

028 把 Skill 做成「元数据进提示词、正文按需读取」的渐进式披露：`ContextLoader.systemPrompt` 只注入
`name` / `description` / 路径，`load_skill_body` 按 Skill 名取 `SKILL.md` 正文，绑定关系由
`.sableos/agents/<agent>/skills/<skill>` 的**受控相对软链接**唯一决定。

但 Skill 包里的**附属参考资料**（`references/*.md`、`gotchas.txt` 之类）目前只能靠通用 `read_file` 读——
这就要求把公共 `skills/` 根塞进全局文件白名单，而一旦这么做，**未绑定该 Skill 的 Agent 也能读到别人的 Skill**，
直接击穿 028 的隔离目标。于是出现一个尴尬局面：主说明能按绑定读到，主说明里指向的参考文档却读不到（或必须放弃隔离）。

本规格交付：
- core 端口 `ContextLoader.readBoundSkillResource(agent, skill, relativePath)`——**复用 `load_skill_body`
  的绑定校验链**，再对包内相对路径做七道判定，返回 `BoundSkillResource`；
- 内置工具 `load_skill_resource`（只读、可并行、`READ_ONLY`），结果带**来源行**、不回显绝对路径；
- 新增配置键 `sableos.skills.resource.max-bytes`（默认 256 KiB）与二进制拒绝。

## User Scenarios & Testing

### 用户故事 1 — 已绑定的 Agent 能顺着主说明读包内文档（P1）

作为 Agent 作者，我在 `SKILL.md` 里写「排查步骤见 `references/debugging.md`」，希望模型能在需要时真的把这份文档读进来，
而不是读到一句「请用 `read_file` 打开 /abs/.../skills/debug-guide/references/debugging.md」然后越权失败。

**优先级依据** 这是 028 渐进式披露没写完的那一段：主说明可按绑定读取、附属参考却不可读，等于把 Skill 写成半成品。

**独立验收** 建一个带 `references/debugging.md` 的 Skill，用已绑定该 Skill 的 Agent 调用 `load_skill_resource`
读到正文；同一 Agent 未绑定的 Skill、以及同一文档换一个未绑定的 Agent 请求，都被拒绝。

**验收场景**

1. 给定 Agent 通过软链接绑定了 `debug-guide`，当它请求 `references/debugging.md` 时，返回该文件正文，
   并在首行给出来源 `[skill=debug-guide path=references/debugging.md type=text/markdown bytes=N]`。（FR-001、FR-002、FR-012）
2. 给定另一 Agent 未绑定 `debug-guide`，当它请求同一文档时被拒绝，消息点名 Skill，且结果不含任何正文。（FR-003）
3. 给定绑定软链已断（目标目录被删/移走），请求被拒绝——不回退到「按名字猜路径」。（FR-003）
4. 给定绑定软链指向 `skills/` 根之外，即使包内结构完整也拒绝（沿用 028 的绑定越界语义）。（FR-003）

### 用户故事 2 — 包外路径与路径花招一律拒绝，且拒绝发生在读取之前（P2）

作为安全负责人，我不接受「先读后判」：任何路径穿越尝试都必须在打开文件之前被拒，否则时间差与错误信息本身就会泄露
「包外那个文件存不存在」。

**优先级依据** 路径穿越是这条能力唯一的高危面；校验顺序错一步就等于把任意文件读取送进模型上下文。

**独立验收** 用**根本不存在的**目标做请求：若实现先读后判会报「不存在/读取失败」，而正确实现报路径类拒绝。
再加「包内中间目录软链指向包外」「包内文件本身是指向包外的软链」两种真实逃逸。

**验收场景**

1. `..`、`../x`、`references/../../x` 被拒，原因码 `PATH_TRAVERSAL`；`references/../SKILL.md` 这类
   **归一化后无害**的写法同样拒绝（不静默折叠）。（FR-004）
2. 绝对路径（`/etc/passwd`）、Windows 盘符（`C:/x`、`c:\x`）被拒，原因码 `PATH_ABSOLUTE`。（FR-004）
3. 含 NUL 的路径、含反斜杠的路径（跨平台混淆）被拒，原因码 `PATH_INVALID`。（FR-004）
4. 规范化后仍在包内但 `toRealPath()` 落在包外（中间目录是软链）被拒，原因码 `PATH_OUTSIDE_SKILL`。（FR-005）
5. 目标是目录、是设备文件、或不存在，分别被拒（`NOT_REGULAR_FILE` / `RESOURCE_NOT_FOUND`）。（FR-006）
6. 上述每一条都**不产生任何文件读取**：请求的目标不存在时仍报路径类原因码，而不是读取失败。（FR-004 ~ FR-006）

### 用户故事 3 — 读取受字节上限与文本形态约束（P3）

作为运维者，我不希望某个 Agent 把 200 MB 的日志当「参考资料」读进上下文；也不希望二进制内容被当成乱码文本送进模型。

**优先级依据** 与 046 同一类风险（上下文被挤爆、报错点远离真正原因），但影响面小于绑定隔离与路径穿越。

**独立验收** 用恰好等于上限、超一字节、二进制（前 8 KiB 含 NUL）、空文件四种资源各跑一次。

**验收场景**

1. 恰好等于上限：完整读取（上限是「≤」）。（FR-008）
2. 超一字节：抛 `SkillResourceTooLargeException`，消息含相对路径与上限，**绝不返回截断内容**。（FR-007）
3. 上限按**字节**计：22 个中文（66 字节）在 64 字节上限下被拒。（FR-008）
4. 前 8 KiB 内出现 NUL：按二进制拒绝；NUL 出现在窗口之后不判二进制。（FR-009）
5. 空文件：可读，`bytes=0`，工具渲染「（空文件）」而不是空串。（FR-010）
6. 上限非正 / 取 `Integer.MAX_VALUE`：启动期快速失败。（FR-011）

## Requirements

### 功能需求

- **FR-001** 新增 core 端口 `ContextLoader.readBoundSkillResource(String agentName, String skillName, String relativePath)`，
  返回 `BoundSkillResource(skillName, relativePath, mediaType, content, bytes)`。
- **FR-002** 返回记录**只带 Skill 名与规范化后的包内相对路径**，不含真实绝对路径。
- **FR-003** 复用 `load_skill_body` 的绑定校验：名称合法 → 软链存在且是符号链接 → 真实 Skill 目录落在 `skillsRoot` 内 →
  含 `SKILL.md`；任一不满足抛 `SkillResourceRejectedException`（`reasonCode=NOT_BOUND`，继承 `SkillNotBoundException`）。
- **FR-004** `relativePath` 自身静态校验：非空/非空白、无 NUL、非绝对（前导 `/` 或 `\`）、无盘符、无反斜杠、
  **任一 `..` 段**（按原始分段判，`a/../b` 这类归一化后无害的写法也拒，不静默折叠）；分别给
  `PATH_INVALID` / `PATH_ABSOLUTE` / `PATH_TRAVERSAL`。
- **FR-005** `skillDir.resolve(relativePath).normalize()` 必须仍以真实 Skill 目录为前缀；再 `toRealPath()` 后**第二次**判前缀
  （防中间目录软链逃逸），越界给 `PATH_OUTSIDE_SKILL`。
- **FR-006** 目标必须是普通文件；目录/设备给 `NOT_REGULAR_FILE`，不存在给 `RESOURCE_NOT_FOUND`。
- **FR-007** 字节上限：新增配置键 `sableos.skills.resource.max-bytes`，默认 `262144`（256 KiB）；读取按「上限 + 1」探测，
  超限抛 `SkillResourceTooLargeException`（消息含相对路径与上限，声明「未返回截断内容」）。
- **FR-008** 上限按 UTF-8 **字节**计，恰好等于上限可完整读取。
- **FR-009** 二进制拒绝：前 `BINARY_SNIFF_BYTES`（8 KiB）内出现 NUL 即判二进制，给 `BINARY_NOT_SUPPORTED`。
- **FR-010** 空文件可读（`bytes=0`、`content=""`）；工具层渲染「（空文件）」。
- **FR-011** 上限非正或等于 `Integer.MAX_VALUE` 时**启动期快速失败**，不静默回落；旧五参构造器保持默认 256 KiB。
- **FR-012** 工具 `SkillTools.loadSkillResource`：`@Tool(name="load_skill_resource")`，
  参数 `skillName`（必填）、`path`（必填，包内相对路径）；`@ToolAttributes(readOnly=true, parallelizable=true,
  sideEffectClass=READ_ONLY)`；结果首行为来源行。
- **FR-013** 无 `ProfileContext` 时抛 `IllegalStateException`（明确文案），不拿 null 名字去查绑定。
- **FR-014** 工具加入 `ToolSandboxWiringTest.EXEMPTIONS` 并写明理由（与 `load_skill_body` 同类：路径由 `ContextLoader`
  强校验，不走全局文件白名单）。
- **FR-015** 审计：`ToolAuditArgumentMinimizer` 登记 `load_skill_resource`，保留 `skillName` 与 `path`，
  `operation=load-skill-resource`；失败路径同样落审计。
- **FR-016** 同步全部内置工具清单：`ToolBeanScanStartupTest.BUILTIN_TOOLS`、`ToolListCommand.BUILTIN_TOOLS`、
  `SableToolContractTest.OPTIONAL_PARAMETERS`、`ToolAttributesClassificationTest`。
- **FR-017** 零 Flyway 迁移、零新依赖；不执行 Skill 包内任何脚本、不 `chmod`。

### 关键实体

- **BoundSkillResource**：`skillName` / `relativePath` / `mediaType`（`text/markdown` | `text/plain`）/ `content` / `bytes`。
- **SkillResourceRejectedException**（继承 `SkillNotBoundException`）：`relativePath` + `reasonCode`
  （`NOT_BOUND` / `PATH_INVALID` / `PATH_ABSOLUTE` / `PATH_TRAVERSAL` / `PATH_OUTSIDE_SKILL` /
  `RESOURCE_NOT_FOUND` / `NOT_REGULAR_FILE` / `BINARY_NOT_SUPPORTED` / `READ_FAILED`）。
- **SkillResourceTooLargeException**：`relativePath` + `maxBytes`，`REASON_CODE = RESOURCE_TOO_LARGE`。
- **SkillResourceProperties**（`sableos.skills`）：`Resource(maxBytes)`，默认 262144。

## Success Criteria

- **SC-001** 已绑定 Agent 读包内文档成功；未绑定 Agent / 断链 / 绑定越界三种情形均被拒绝，各有用例。
- **SC-002** `..`、绝对路径、盘符、NUL、反斜杠、中间目录软链逃逸、文件软链逃逸全部拒绝，且断言「零读取」
  （目标不存在时仍报路径类原因码）。
- **SC-003** 恰好上限 / 超一字节 / 二进制 / 空文件四态各有用例；超限断言消息含相对路径与上限。
- **SC-004** 工具输出带来源行且不含真实绝对目录；空文件渲染「（空文件）」。
- **SC-005** 真实 `ToolExecutor` + 真 SQLite 下 `tool_invocations` 落库：`minimized=true`、`operation=load-skill-resource`、
  保留 `skillName` 与 `path`。
- **SC-006** 全量 `mvn -q -B verify -Dowasp.skip=true` 全绿，Surefire ≥ 基线 1901，Failsafe 8；无新增迁移、无新增依赖。

## Assumptions

- **只支持文本**。二进制（图片、压缩包、可执行文件）明确拒绝——本规格的用途是「读参考文档」，不是通用文件投递；
  真要读二进制应走 034 的产物/附件通道，而不是塞进提示词。
- **上限与 046 的规则文件上限互相独立**。规则文件读了就进提示词（`sableos.context.rules.max-file-bytes`，默认 1 MiB）；
  Skill 资源读了进工具结果（默认 256 KiB）。合成一个键会让「Skill 里放一份正常大小的参考文档」被规则文件上限误伤。
- **不回显绝对路径**。028 的提示词注入会带 Skill 的本地绝对路径（那是 `read_file` 时代的定位手段）；050 的工具结果不需要它，
  回显反而把主机布局交给模型。
- **每次调用现读文件、不缓存**（与 `ContextLoader` 其余路径一致）。
- 绑定真相源不变：仍只有 `.sableos/agents/<agent>/skills/*` 的受控相对软链接，不新增绑定表。

## Clarifications

> 按 `/speckit-clarify` 的思路就地澄清，不阻塞实施。

- **Q：为什么不直接用 `read_file` + 把 `skills/` 加白名单？** **A：那会破坏 028 的隔离目标。** 全局文件白名单是
  「按路径放行」，不区分 Agent；一旦 `skills/` 进白名单，未绑定该 Skill 的 Agent 也能 `read_file` 读到别人的包。
  本能力把「能不能读」绑定到「这条软链存不存在」，因此必须绕开全局白名单，并在 `ToolSandboxWiringTest` 里显式登记豁免理由。
- **Q：异常类型为什么不复用 `SkillNotBoundException` 的 message 而要新增类型？** **A：区分修复动作。**
  「未绑定」的修复是去建软链，「路径不合法」的修复是改参数；两者都拒绝但可诊断性不同。为了不破坏 028 的既有捕获语义，
  新异常**继承** `SkillNotBoundException`，按父类型捕获的上层代码行为不变。
  （父类型为此新增了一个 `protected SkillNotBoundException(String)`：只收一个字符串，避免与既有的
  `(String, String)` / `(String, Throwable)` 在 `super(msg, null)` 处产生重载歧义。）
- **Q：`..` 的处理为什么要「先字符串判、再规范化判」两道？** **A：** 字符串判挡住所有显式 `..` 段（包括 `a/../b` 这种
  规范化后无害的写法——语义上它就是「想穿越」，不该被静默接受）；规范化后的前缀判挡住当前平台对 `..` 的特殊处理差异。
  两道都保留，代价是可以不用的一条用例，收益是跨平台行为一致。
- **Q：为什么还要检查反斜杠？** **A：** 项目在 Windows 上开发、在 Linux 上部署。`references\debugging.md`
  在 Linux 是一个文件名里带反斜杠的普通文件名，在 Windows 是两级目录——允许它会让同一次调用在两端读到不同文件。统一拒绝、
  只接受 `/`，语义唯一。
- **Q：二进制判定为什么是「前 8 KiB 含 NUL」而不是按扩展名？** **A：** 扩展名可伪造，NUL 是文本文件几乎不可能出现的字节；
  8 KiB 窗口与 Git 的文本判定同一口径。代价是「纯 UTF-8 但不含 NUL 的怪文件」会被当文本读——可接受，它确实是文本。
- **Q：为什么要单独加配置键而不是复用 046 的？** **A：** 见 Assumptions。两个界的作用面不同（提示词 vs 工具结果），
  阈值也不同（1 MiB vs 256 KiB）；复用会让调一个键意外放开另一个。
- **Q：`SKILL.md` 本身能不能用这个工具读？** **A：能。** 它就在包内、是普通文本文件。读到的包含 frontmatter 原文，
  与 `load_skill_body`（剥离 frontmatter、带 description）互补；两者互不干扰（有用例钉住）。

## 范围之外

- 不读二进制、不解释图片、不解压包内压缩件。
- 不做「按 glob 列出包内文件」的能力（模型可以先读 `SKILL.md` 得知有哪些参考）。
- 不改 028 的导入/校验流程（`SkillStagingValidator` 仍然只在导入时判一次性静态规则）。
- 不改 021 的授权链、022 的审批清单（本工具默认不需审批：只读且被绑定约束）。
- 不做前端界面；Skill 资源读取只面向模型工具调用。
- 不新增 Flyway 迁移、不新增依赖。
