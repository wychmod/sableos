# 功能规格 — shell 子命令与参数级授权

**Feature**: `043-shell-argument-authorization`

**Created**: 2026-12-11

**Status**: Implemented

**Input**: [阶段一待办 6.11 为 `shell` 增加子命令和参数级授权](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#611-命令执行结果与超时) 与同节「验收启动进程前的拒绝与启动后的失败」。

## 背景与目标

`shell` 目前只有**可执行程序级**白名单：`WhitelistSandbox.checkShellCommand` 取首个空白分隔 token 精确比对 `shell.allowed_commands`（`WhitelistSandbox.java:145`），随后 `ShellTools.shell` 把结构化 `arguments` 原样作为 argv 交给 `ProcessBuilder`。

这带来一个真实缺口：白名单放行 `git` 是为了让 Agent 查仓库，但放行之后 `git push`、`git clean -fdx`、`git -c core.sshCommand=... push` 与 `git status` 在沙箱眼里**完全等价**。程序白名单回答的是「能不能启动这个名字的进程」，无法回答「用这组参数启动这个程序算不算获准」。

本规格交付：在程序白名单之上增加**参数策略**——按结构化 `arguments` 判定子命令与参数范围是否获准；未获准的调用在**启动进程之前**被拒绝，走既有失败路径落 `DENIED` 审计。同时补齐「启动前的拒绝」与「启动后的失败」两类审计留证，并用进程启动测试替身证明拒绝路径下启动调用为零。

## User Scenarios & Testing

### 用户故事 1 — 只给查仓库的子命令（P1）

作为运维人员，我希望为只读 Agent 只放行 `git status`、`git diff` 这类查询子命令。Agent 尝试 `git push` 时应在**启动进程之前**被拒绝，并拿到可读的拒绝原因。

**优先级依据** 这是本规格的主目标，也是当前白名单最直接的缺口——程序级放行等于把整棵子命令树一起放行。

**独立验收** 对同一个已列入程序白名单的 `git`，给出一组获准参数（`git status --short`）与一组未获准参数（`git push origin main`），前者按现有流程执行、后者返回参数策略拒绝原因。

**验收场景**

1. 给定已配置 `git` 的参数策略，当调用 `shell("git", ["status", "--short"])` 时，命令按现有流程执行并返回结构化结果。（FR-001、FR-003、FR-004）
2. 给定同一策略，当调用 `shell("git", ["push", "origin", "main"])` 时，返回参数策略拒绝原因，`execution_mode=DENIED` 且进程启动零次。（FR-003、FR-009）
3. 给定 `git` 没有任何参数策略条目（默认部署），`shell("git", [...])` 的行为与本次改动前完全一致。（FR-002）

### 用户故事 2 — 选项注入与顺序规则可解释（P2）

作为安全评审者，我希望危险选项（`-c`、`--exec-path`、`--upload-pack=...`）即使被写进一个宽松的允许前缀也仍可被显式拒绝，且 `git -C <path> status` 这类「全局选项在子命令之前」的调用有一致、可写进文档的判定规则。

**优先级依据** 选项注入是参数级授权的核心风险面；顺序规则不确定会导致「同样的意图有时放行、有时拒绝」，无法验收。

**独立验收** 危险选项、全局选项位置错误、`--` 终止符、大小写变体各有用例，拒绝理由分别点明违规 token。

**验收场景**

1. 给定 `denied-options` 配置，当参数含 `-c` 或 `--upload-pack=evil` 时，拒绝理由点明「危险选项」。（FR-005）
2. 当全局选项（如 `-C`）出现在子命令之前时放行，出现在子命令之后时拒绝，理由是「全局选项必须位于子命令之前」。（FR-006）
3. 给定 `allow-positionals=true`，`git diff -- path/to/file` 放行；为 `false` 时同一调用被拒绝并点明位置参数。（FR-007）

### 用户故事 3 — 启动前的拒绝与启动后的失败可区分（P3）

作为排障人员，我希望审计能区分「在启动进程之前就被拒绝」与「进程启动了、但退出码非零」，并且只有真正退出时才出现退出码。

**优先级依据** 这是验收口径的留证要求；两类失败在结果与审计里混同会让「参数策略到底生效没有」无法回答。

**独立验收** 用进程启动测试替身断言拒绝路径启动调用为零；再用可控的退出码测试进程，核对两类失败的 `execution_mode` 与结果内容。

**验收场景**

1. 程序白名单或参数策略拒绝时，`ProcessBuilder.start()` 的替身调用次数为零；参数策略拒绝还要额外满足 `tool.execute()` 零调用（`DENIED`）。（FR-009、FR-010）
2. 进程真实启动并退出码非零时，`execution_mode=REAL`、结果含 `exitCode` 与两路输出。（FR-010）
3. 未启动的拒绝结果**不含**退出码，`terminationStatus` 也不会被伪造成 `EXITED`。（FR-010）

## 需求

### 功能需求

- **FR-001** 参数策略必须位于程序白名单**之后**：先 `sandbox.enforce(SHELL_COMMAND, executable)`，再过参数策略；两者任一失败都不得启动进程。
- **FR-002** **只收窄不放大**：某个可执行文件没有参数策略条目时，保持现行为（程序白名单通过即放行）；有条目时，未命中即拒绝。
- **FR-003** 匹配单位是**子命令**：命令行中**首个非选项** argv token（不经过 Shell、不做空白切分）即子命令，必须**大小写敏感精确命中**策略登记的获准集合；缺失子命令即拒绝。
- **FR-004** 子命令之后的选项必须命中该子命令登记的选项白名单；白名单项以 `=` 结尾时按**前缀**匹配（如 `--max-count=` 匹配 `--max-count=10`），否则按整 token 精确匹配。
- **FR-005** 危险选项判定**先于**白名单：命中 `denied-options`（整 token 相等、token 以 `条目=` 开头，或条目本身以 `=` 结尾时按前缀匹配）即拒绝，理由点明「危险选项」与具体 token。非前缀条目额外匹配 `条目 + "="` 的取值形态（`--exec-path` 命中 `--exec-path=/tmp/evil`）。
- **FR-006** 子命令之前只允许**全局选项**（`global-options`）；全局选项出现在子命令之后即拒绝，理由明确「全局选项必须位于子命令之前」。`value-options` 中的选项消费其后一个 token 作为取值（如 `-C <path>`），该取值不参与子命令识别、也不做内容校验。
- **FR-007** `--` 终止符之后的 token 一律视为位置参数；位置参数只在对应子命令 `allow-positionals=true` 时放行，且 `--` 之前必须已出现获准子命令。
- **FR-008** 拒绝理由必须可读并可直接落审计：包含可执行文件名、违规 token（经 CRLF 净化）与规则要点；格式固定为 `参数策略拒绝：<可执行文件> <具体原因>`。
- **FR-009** 参数策略拒绝必须走既有失败路径：`ToolExecutionMode.DENIED`、`tool.execute()` 零调用、进程启动零次、审计 `error_message` 含 FR-008 的可读原因（原因码前缀 `[DENIED:ARGUMENT_POLICY]`）。绕开执行层直接调用工具时，参数策略仍须在启动进程前抛 `SandboxViolationException` 子类，进程仍零启动。
- **FR-010** 只有进程真正启动并退出（`terminationStatus=EXITED`）时，结果与审计才出现 `exitCode`；未启动的拒绝结果不含退出码，也不得伪造 `terminationStatus`。
- **FR-011** 策略配置非法（子命令名以 `-` 开头、条目含空白或为空、选项条目为空）必须在**启动期快速失败**，不静默忽略。
- **FR-012** 配置来源选**配置文件**：`sableos.tools.shell.arguments.executables.<可执行文件>`，**不新增 Flyway 迁移**。理由见「Assumptions」。
- **FR-013** 不得改变 039 的结构化结果键（`exitCode` / `stdout` / `stderr` / `terminationStatus` / 两个截断标记）与单一截止时间语义；不得改变 `WhitelistSandbox` 对文件 / HTTP 的校验。
- **FR-014** `ShellTools` 上的 SpotBugs `COMMAND_INJECTION` 抑制必须保留，并按新的注入面重写 justification（参数策略只是收窄，argv 直传、不经 Shell 的既有事实不变）。

### 关键实体

- **参数策略（`ShellArgumentPolicy`）**：可执行文件 → 规则（获准子命令、每子命令的选项白名单与位置参数开关、全局选项、取值型选项、危险选项）。不可变快照，校验热路径无锁。
- **参数策略配置（`ShellArgumentPolicyProperties`）**：`sableos.tools.shell.arguments.*` 的绑定形态；构造期校验并折成不可变结构。
- **参数执行守卫（`ToolPreExecutionGuard` / `ShellArgumentGuard`）**：core 侧「执行前裁决」契约 + tool 侧 shell 实现；让拒绝在 `tool.execute()` 之前收敛为 `DENIED`。
- **进程启动缝（`ShellProcessLauncher`）**：`ShellTools` 唯一的进程创建入口，测试可注入计数替身。

## 成功标准

- **SC-001** 同一个已白名单可执行程序：获准参数按现有流程执行并返回 039 的结构化结果；未获准参数返回可读的参数策略拒绝原因，`execution_mode=DENIED`。
- **SC-002** 程序白名单拒绝与参数策略拒绝两种情况下，进程启动调用次数均为 0；`REAL` 与 `DENIED` 在审计里可区分。
- **SC-003** 非零退出的真实进程仍记 `REAL` 且结果含实际 `exitCode`；未启动的拒绝不含退出码。
- **SC-004** 零参数策略配置时行为与改动前逐项等价（既有 `ShellToolsTest` / `WhitelistSandboxTest` / `ShellTools` 装配零破坏）。
- **SC-005** 全量 `mvn -q -B verify -Dowasp.skip=true` 全绿，测试数不低于基线 1683，无新增第三方依赖。

## Assumptions

- **配置来源二选一的结论**：选配置文件而非「复用 008 白名单 CRUD + V5 表增列」。理由：① 增列要加双轨 V21，且白名单管理接口是**root 等价**的粗粒度运维面（008 的 `add` 只有 `type` + `value`），把每子命令的选项矩阵塞进去会让 CRUD 变成策略编辑器，收益远小于复杂度；② 参数策略是**部署级**策略，与「哪些程序可执行」分开维护更符合最小权限；③ 配置文件方案零迁移、零新增运维接口，重启生效在核心阶段可接受。
- 策略以**可执行文件名**为键，大小写敏感，与程序白名单首 token 的比对口径一致（`WhitelistSandbox.checkShellCommand` 精确、大小写敏感）。
- argv token 按原样判定，**不做 trim、不做空白切分**（`arguments` 是结构化数组，不是 Shell 命令行）；含前后空白的 token 不会被当成获准子命令。
- `value-options` 的值 token（如 `-C <path>`）只做「跳过」，不做内容校验——路径边界由 025 任务工作区与文件沙箱负责，不在本规格内。
- 策略变更需重启生效；不提供运行期 CRUD（与 008 的程序白名单解耦）。
- `shell` 仍是写类工具（`SideEffectClass.WRITE`），仍默认在 022 `approval-required-tools` 中；审批在参数策略之前发生，本规格不改变审批语义。

## 范围之外

- 不做 Shell 语法解析、通配符展开、环境变量替换；仍是 argv 直传。
- 不做流式输出（6.11 另行交付）。
- 不改 `WhitelistSandbox` 的 `FILE_READ` / `FILE_WRITE` / `HTTP_REQUEST` 校验，也不改 008 的白名单管理接口。
- 不为 MCP 工具或业务 `@Tool` 提供参数策略（守卫按工具名识别，只实现 shell）。
- 不解析 `--opt value` 之外的长选项缩写（如 `--stat` 不接受 `--sta`）。
