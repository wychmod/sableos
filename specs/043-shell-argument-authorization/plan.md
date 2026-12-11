# Implementation Plan: shell 子命令与参数级授权

**Branch**: `feature/backlog-spec-kit` | **Date**: 2026-12-11 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `specs/043-shell-argument-authorization/spec.md`

## Summary

在既有 `Sandbox.enforce(SHELL_COMMAND, ...)` 程序白名单之上增加一层**参数策略**：按结构化 `arguments` 判定「子命令 + 选项 + 位置参数」是否获准，未获准则在启动进程之前拒绝。为了同时满足「按既有失败路径落 `DENIED`、`tool.execute()` 零调用、进程启动零次」三条验收口径，需要两处结构改动：

1. `sableos-core` 增加「执行前守卫」契约（`ToolPreExecutionGuard`），由 `ToolExecutor` 在授权/钩子之后、`tool.execute()` 之前调用；守卫拒绝按 `DENIED` 收口。
2. `ShellTools` 把 `ProcessBuilder.start()` 收进唯一的可注入入口（`ShellProcessLauncher`），使「拒绝时启动零次」可被测试替身直接计数。

参数策略本身放在 `sableos-tool` 的 `sandbox` 包（与 `WhitelistPolicy` 同处一处，匹配语义与配置绑定不分家）。

## Technical Context

**Language/Version**: Java 21（硬约束，禁用非 21 特性）

**Primary Dependencies**: Spring Boot 3.x（`@ConfigurationProperties`）、Jackson（结果序列化，已有）、Spring AI `@Tool` 注解管道（已有）；**无新增第三方依赖**

**Storage**: 无新增存储；策略来自配置文件 `sableos.tools.shell.arguments.*`，**无 Flyway 迁移**

**Testing**: JUnit 5 + AssertJ + Mockito（均为既有依赖）；进程启动用注入替身，不用静态 mock

**Target Platform**: 单二进制 fat JAR；Windows / Linux 双平台（`ShellToolsTest` 已有 OS 分支夹具）

**Project Type**: Maven 多模块（改动落在 `sableos-core`、`sableos-tool`、`sableos-boot` 三个模块的 `src`）

**Performance Goals**: 参数校验是纯内存字符串判定，单次调用 O(参数个数 × 规则条目数)；位于进程启动之前，相对进程创建开销可忽略；校验热路径无锁（不可变快照）

**Constraints**: 不得改变 039 的结果键与截止时间语义；不得改 `WhitelistSandbox` 的文件 / HTTP 校验；不得新增第二个 `TaskDecorator`、不得用 `InheritableThreadLocal`、不得 `synchronized` 包裹阻塞调用

**Scale/Scope**: 单可执行文件规则条目为个位数到数十条；配置条目总量按运维手写量级

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 结论 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 通过 | 只用 JDK 21 API（`record` / `List.copyOf` / switch 表达式均为 21 内既有用法）；无新模块 |
| II. 自实现 ReAct | ✅ 通过 | 不触碰 `ReActLoop`；守卫接在 `ToolExecutor` 的既有管道上 |
| III. Spring AI 只用一半 | ✅ 通过 | 仍走 `@Tool` 注解管道；不启用自动执行，`ToolExecutor` 仍是唯一执行入口 |
| IV. Provider 显式映射 | ✅ 不涉及 | — |
| V. Tool 单模块 | ✅ 通过 | 参数策略与守卫实现都在 `sableos-tool`（core 只放契约，符合依赖倒置） |
| VI. 审计 day one 落库 | ✅ 通过 | 拒绝走既有 `ToolExecutionMode.DENIED` 审计；不新增表、不改列 |
| VII. Sandbox 接口先行 | ✅ 通过 | 不改 `Sandbox` 接口；参数策略是 `WhitelistSandbox` 之上的二次收窄，通过新增 `ToolPreExecutionGuard` 契约实现 |
| VIII. 范围收敛 | ✅ 通过 | 只收窄 shell 一类动作；不引入治理/多租户能力 |
| IX. 每个 US 可演示 + analyze | ✅ 通过 | 三个 US 各有独立可跑用例；收尾跑 `/speckit-analyze` 自查 |

### 关键设计取舍（无宪章违例，故 Complexity Tracking 留空）

- **为什么不用 `ActionType` 新增参数动作**：`ActionType` 是 24 节定死的四值（`FILE_READ` / `FILE_WRITE` / `SHELL_COMMAND` / `HTTP_REQUEST`），扩枚举会动到 `WhitelistSandbox.enforce` 的 switch、以及全部 `SandboxAction` 调用点，且账面上把「动作类型」与「参数范围」两个概念混在一起。改为在 `SHELL_COMMAND` 之后再叠一层**策略**，语义更窄、改动面更小。
- **为什么需要 `ToolPreExecutionGuard`**：验收要求参数策略拒绝时「`tool.execute()` 零调用」。若只在 `ShellTools.shell` 内部校验，`execute()` 已经进入、审计会落 `REAL`（因为 `AnnotatedToolAdapter` 正常返回失败结果），与 `DENIED` 口径冲突。守卫把判定点前移到执行器，同时保留 `ShellTools` 内部校验作为**直接调用路径**的兜底（Sandbox 层仍抛异常、进程仍零启动）。
- **为什么进程启动要抽缝**：要求「用进程启动测试替身断言启动调用为零」，且任务明确禁止静态 mock。把 `ProcessBuilder` 的构造与 `start()` 收进 `ShellProcessLauncher`（单方法接口，生产实现构造 `ProcessBuilder` 并设置 `directory`），测试注入计数替身即可。
- **配置形态为何是嵌套 Map**：Spring Boot 的宽松绑定天然支持 `Map<String, ...>` 键；用 `sableos.tools.shell.arguments.executables.git.sub-commands.status.allow-positionals=true` 这类层级表达「程序 → 子命令 → 选项」，比扁平键短且不易拼错。映射键按**原样**保留（不做大小写折叠）——可执行文件名比对是大小写敏感的。

## Project Structure

### Documentation (this feature)

```text
specs/043-shell-argument-authorization/
├── spec.md              # 本规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收结论
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/tool/
├── ToolPreExecutionGuard.java          # 新增：执行前守卫契约 + 裁决结果
└── ToolExecutor.java                   # 改：管线里插入守卫（DENIED）

sableos-tool/src/main/java/com/sableos/tool/sandbox/
├── ShellArgumentPolicy.java            # 新增：不可变参数策略 + 判定
├── ShellArgumentPolicyProperties.java  # 新增：sableos.tools.shell.arguments.* 绑定与启动期校验
├── ShellArgumentGuard.java             # 新增：ToolPreExecutionGuard 的 shell 实现
└── WhitelistSandbox.java               # 改：SHELL_COMMAND 校验后叠加参数策略（直接调用兜底）

sableos-tool/src/main/java/com/sableos/tool/builtin/
├── ShellSoProcessLauncher …            # 见下
├── ShellProcessLauncher.java           # 新增：进程启动唯一入口
└── ShellTools.java                     # 改：改走 launcher；更新 SpotBugs justification

sableos-boot/src/main/java/com/sableos/boot/
├── tool/ToolConfiguration.java         # 改：启用新 Properties、构造守卫与 launcher、注入 ShellTools
└── react/ReactConfiguration.java       # 改：ToolExecutor 注入守卫

sableos-boot/src/main/resources/application.yaml  # 改：新增 sableos.tools.shell.arguments 段（默认空）

sableos-tool/src/test/java/com/sableos/tool/
├── sandbox/ShellArgumentPolicyTest.java        # 新增：策略单测（US1/US2 主战场）
├── sandbox/ShellArgumentGuardTest.java         # 新增：守卫 → 拒绝原因与审计口径
├── builtin/ShellToolsLaunchTest.java           # 新增：启动缝零调用 / 非零退出
└── builtin/ShellToolsTest.java                 # 改：保持不变（回归）

sableos-core/src/test/java/com/sableos/core/tool/
└── ToolExecutorGuardTest.java                  # 新增：守卫拒绝 → DENIED、execute 零调用
```

**Structure Decision**: 沿用既有 Maven 多模块分层。契约放 `sableos-core`（`ToolExecutor` 需要它，且 core 不能反向依赖 tool），实现放 `sableos-tool`（与白名单同一包，匹配语义与配置绑定同源），装配放 `sableos-boot`（`ToolConfiguration` / `ReactConfiguration` 是既有接线点）。

## 判定语义（实现口径，逐条对应 FR）

### 1. 策略加载

`sableos.tools.shell.arguments.executables.<exe>` 绑定为：

```yaml
sableos:
  tools:
    shell:
      arguments:
        executables:
          git:
            sub-commands:
              status:
                options: ["--short", "--porcelain"]
                allow-positionals: false
              diff:
                options: ["--stat", "--name-only", "--max-count="]
                allow-positionals: true
            global-options: ["-C", "--no-pager", "-c"]
            value-options: ["-C"]
            denied-options: ["-c", "--exec-path", "--upload-pack="]
```

- `sub-commands`：获准子命令 → 该子命令的规则。
- `options`（子命令级）：子命令之后允许出现的选项。条目以 `=` 结尾表示**前缀**匹配。
- `allow-positionals`：是否允许位置参数（`--` 之后的 token 也是一类位置参数），默认 `false`。
- `global-options`：允许出现在子命令**之前**的选项。
- `value-options`：需要消费后一个 token 作为取值的选项；只用于跳过值与识别子命令。
- `denied-options`：无论出现在哪个位置都先拒绝。条目以 `=` 结尾表示前缀；非前缀条目额外匹配 `条目 + "="`
  （`--exec-path` 命中 `--exec-path=/tmp/evil`）——只按整 token 比对会挡不住最常见的写法。

启动期校验（FR-011）：子命令名、选项条目、可执行文件键都不能为空或含空白；子命令名不能以 `-` 开头。非法即抛 `IllegalArgumentException`，让上下文启动失败。

### 2. 判定顺序（`ShellArgumentPolicy.check`）

```text
1. 该可执行文件无规则 → 放行（FR-002 向后兼容）
2. 遍历 argv（index = 0..n-1），先处理终止符：
   a. token == "--" → 其后全部为位置参数，交给当前子命令规则（无子命令即拒绝）
3. token 命中 denied-options（精确，或前缀条目以 "=" 结尾）→ 拒绝「危险选项」（FR-005）
4. 尚未识别子命令：
   a. token 以 "-" 开头：
      - 命中 global-options → 若是 value-options，跳过下一个 token；继续
      - 否则 → 拒绝「子命令之前只允许全局选项」
   b. 否则 → 该 token 即子命令（大小写敏感）：
      - 不在 `sub-commands` → 拒绝「子命令未获准」
      - 进入子命令阶段
5. 已识别子命令：
   a. token 以 "-" 开头 → 必须命中该子命令 options（精确或前缀），否则拒绝「选项未获准」
   b. 否则 → 位置参数：`allow-positionals` 为真才放行，否则拒绝「不允许位置参数」
6. 遍历结束：从未识别到子命令 → 拒绝「缺少子命令」（FR-003）
```

命中即返回 `Allow`；任何拒绝返回 `Deny(reason)`，reason 形如 `可执行文件 git：选项未获准 --force`，外层包成 `参数策略拒绝：git 选项未获准 --force`。

**不做的简化**（写明以避免"看起来漏了"）：

- 不做 `--opt=value` 的拆分：整 token 参与比对，因此 `--max-count=10` 靠前缀条目 `--max-count=` 命中。
- 不做短选项合并（`-am`）的拆分：与 `-a -m` 不等价，按整 token 比对；如运维需要，登记 `-am` 即可。
- 不解析 `-C/path` 这种粘连形态：`-C` 是 value-option，粘连写法视为未获准选项（保守）。

### 3. 与沙箱 / 执行器的接线

```text
ToolExecutor.executePipeline
  ├─ 021 授权裁决
  ├─ [新] 022/030 既有闸口
  ├─ [新] preExecutionGuard.check(name, argumentsJson)  ← 新增
  │     拒绝 → finishWithoutExecution(..., DENIED)，errorMessage 带 [DENIED:ARGUMENT_POLICY]
  └─ tool.execute(input)
        └─ ShellTools.shell
             ├─ sandbox.enforce(SHELL_COMMAND, executable)   ← 仍是首行
             └─ 启动进程
```

`ShellTools` 内部**不重复**做参数策略（守卫已在前置点判定），但 `WhitelistSandbox` 的 `SHELL_COMMAND` 分支会在程序白名单通过后**再叠一次**参数策略，理由是：`Sandbox` 是「涉外动作的全部校验入口」这一既有纪律（`ToolSandboxWiringTest` 钉住首行 `enforce`），直接调用工具（单测 / 未来其它调用方）也必须被收窄。两处调用同一个 `ShellArgumentPolicy`（同一实例，不可变），结论必然一致。

> 说明：`WhitelistSandbox.checkShellCommand` 现有签名只有 `String command`（首 token 语义），没有参数。为让该分支能校验参数，`SandboxAction` 需要携带结构化参数。方案：`SandboxAction` 增加**可选**第三字段 `List<String> arguments`（`null` 表示「无参数信息，只比程序名」），`ShellTools` 传入真实参数；其它 12 处 `new SandboxAction(type, target)` 调用点走二参构造器，行为完全不变。

### 4. 审计与结果口径

| 场景 | `execution_mode` | 结果 |
| --- | --- | --- |
| 程序白名单拒绝（执行器路径守卫先行） | `DENIED` | `[DENIED:ARGUMENT_POLICY] …` 或程序白名单原因 |
| 参数策略拒绝 | `DENIED` | `参数策略拒绝：<exe> <原因>`；**无 exitCode / terminationStatus** |
| 进程启动失败（`IOException`） | `REAL`（已进入 execute） | 既有 `UncheckedIOException` 收敛为失败结果 |
| 进程退出且 exitCode ≠ 0 | `REAL` | 039 结构体：`exitCode` / 两路输出 / `EXITED` |

「未启动不含 exitCode」由结果内容保证：拒绝路径返回的是纯文本拒绝原因（不是 `CommandResult` 的 JSON），因此结构上不可能出现 `exitCode` 键。

## Complexity Tracking

无宪章违例，无需跟踪表。

## Phase 0 / Phase 1 产出说明

本 feature 规模小（单策略类 + 单守卫 + 一处启动缝），按 `039` / `040` 的先例只出 `spec.md` / `plan.md` / `tasks.md` / `acceptance-report.md` 四件，不再单独拆 `research.md` / `data-model.md` / `contracts/` —— 判定语义已在本文件「判定语义」一节完整写明，避免同一份规则两处维护而漂移。
