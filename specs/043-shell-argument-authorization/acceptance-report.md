# 验收报告 — shell 子命令与参数级授权（043-shell-argument-authorization）

**验收日期**: 2026-12-11

**基线**: 分支 `feature/backlog-spec-kit`（worktree `spec-043`），基线 Surefire 1683 + Failsafe 8。

**结论**: ✅ **通过**。两条例行待办（§6.11「为 `shell` 增加子命令和参数级授权」与「验收启动进程前的拒绝与启动后的失败」）均已落地；
全量 `mvn -B clean verify -Dowasp.skip=true` 全绿，测试数 **1741 Surefire + 8 Failsafe**，0 失败，1 skipped
（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`，与本次改动无关）。

## 1. 交付摘要

在**可执行程序白名单**之上新增一层**参数策略**：按结构化 `arguments` 判定「子命令 + 选项 + 位置参数」是否获准。
未获准的调用在启动进程之前被拒绝，走既有失败路径落 `execution_mode=DENIED` 审计。

| 交付物 | 落点 |
| --- | --- |
| 不可变参数策略与判定 | `sableos-tool/.../sandbox/ShellArgumentPolicy.java`（`check` / `matchesDenied`） |
| 配置绑定与启动期校验 | `sableos-tool/.../sandbox/ShellArgumentPolicyProperties.java`（`toPolicy`） |
| 执行前置守卫 | `sableos-core/.../tool/ToolPreExecutionGuard.java`（契约）+ `sableos-tool/.../sandbox/ShellArgumentGuard.java`（实现） |
| 执行器接线 | `sableos-core/.../tool/ToolExecutor.java`（`evaluatePreExecutionGuard`，在 `tool.execute()` 之前） |
| 沙箱叠加（直接调用兜底） | `sableos-tool/.../sandbox/WhitelistSandbox.java`（`checkShellCommand` 三参重载）+ `SandboxAction` 的 `arguments` |
| 进程启动缝 | `sableos-tool/.../builtin/ShellProcessLauncher.java` + `ProcessBuilderShellLauncher.java` |
| 工具改造 | `sableos-tool/.../builtin/ShellTools.java`（enforce 带参数、启动走 launcher、抑制理由重写） |
| 审批路径对齐 | `sableos-tool/.../interaction/SandboxInteractionChecker.java`（批准后预检也过参数策略） |
| 装配 | `sableos-boot/.../ToolConfiguration.java`、`ReactConfiguration.java`、`sableos-cli/.../SandboxWhitelistBootstrap.java`、`SableOsRuntime.java` |
| 默认配置 | `sableos-boot/src/main/resources/application.yaml`（`sableos.tools.shell.arguments.executables: {}`） |

**无新增 Flyway 迁移**、**无新增第三方依赖**、**未改 `WhitelistSandbox` 的文件 / HTTP 校验**、**未改 039 的结果键与截止时间语义**。

## 2. 验收用例与结果

| 待办 | 验收口径 | 用例 |
| --- | --- | --- |
| 同一白名单程序给一组获准参数与一组未获准参数；获准按现有流程执行、未获准返回参数策略拒绝原因 | 见 §2.1 | `ShellArgumentPolicyTest`、`ShellArgumentGuardTest`、`ShellToolsLaunchTest#allowedArguments_startOnceAndSucceed` |
| 用进程启动测试替身断言程序或参数策略拒绝时启动调用为零 | 见 §2.2 | `ShellToolsLaunchTest#whitelistDenial_neverStartsProcess` / `#argumentPolicyDenial_neverStartsProcess` |
| 可控测试进程返回非零退出码；命令结果与审计能区分两种情况；只有实际退出才记录退出码 | 见 §2.3 | `ShellToolsLaunchTest#launchedProcessFailingWithExitCode_carriesExitCode`、`ShellArgumentAuditTest#auditDistinguishesDenialFromRealNonZeroExit` |

### 2.1 获准 vs 未获准（同一可执行文件）

- `ShellArgumentPolicyTest#allowedSubCommand_passes` / `#unallowedSubCommand_isDenied`：`git status --short` 放行、`git push` 拒绝且理由点名 `push`。
- `ShellToolsLaunchTest#allowedArguments_startOnceAndSucceed`：获准参数**真的启动一次**，按 039 结构返回 `exitCode=0` / `EXITED` / stdout。
- `ShellToolsLaunchTest#argumentPolicyDenial_neverStartsProcess`：未获准参数抛 `SandboxViolationException`，消息含「参数策略拒绝」与被拒 token，**启动零次**，且消息里没有 `exitCode`。

### 2.2 拒绝路径启动调用为零（进程启动替身）

`ShellToolsLaunchTest.CountingLauncher` 是 `ShellProcessLauncher` 的计数替身（**不是**静态 mock，零新增依赖）：

- 程序白名单拒绝：`launcher.calls() == 0`；
- 参数策略拒绝：`launcher.calls() == 0`；
- 获准路径：`launcher.calls() == 1`（反证替身确实能观测到启动）；
- 启动失败（可执行文件获准但不存在）：`launcher.calls() == 1`（启动**尝试**发生过，与策略拒绝的零次相反）。

### 2.3 启动前拒绝 vs 启动后失败的审计区分

`ShellArgumentAuditTest` 用**同一条执行链**（`ToolExecutor` → `ShellTools` → 真沙箱）跑两次：

| 输入 | 结果 | `execution_mode` | 结果内容 |
| --- | --- | --- | --- |
| 未获准子命令 | 失败，`[DENIED:ARGUMENT_POLICY]` | `DENIED` | **不含** `exitCode` |
| 获准 + 脚本 `exit 3` | 失败 | `REAL` | 含 `exitCode=3` / `EXITED` |
| 获准 + 脚本 `exit 0` | 成功 | `REAL` | 含 `exitCode=0` / `EXITED` |

`ToolExecutorGuardTest` 另行钉住守卫层：拒绝时 `tool.execute()` **零调用**、审计 `DENIED`、失败审计不落 `resultJson`；守卫自身异常按 **fail-closed** 拒绝（`[DENIED:GUARD_ERROR]`）。

## 3. FR ↔ 代码 ↔ 测试追溯

| FR | 代码落点 | 测试 |
| --- | --- | --- |
| FR-001 先程序白名单、再参数策略，任一失败都零启动 | `ShellTools.shell`（enforce 首行带 `arguments`）、`WhitelistSandbox.checkShellCommand`、`ToolExecutor.executePipeline` | `ShellToolsLaunchTest`（两条零启动）、`WhitelistSandboxTest#argumentPolicy_notReachedWhenProgramDenied` |
| FR-002 只收窄不放大（无条目 = 放行） | `ShellArgumentPolicy.check` 首段 | `ShellArgumentPolicyTest#unregisteredExecutable_isAllowed`、`ShellArgumentGuardTest#unregisteredExecutable_isAllowed`、`ShellArgumentBindingTest#absentConfiguration_doesNotTighten`、`WhitelistSandboxTest#argumentPolicy_unregisteredExecutableIsNotTightened` |
| FR-003 子命令 = 首个非选项 token，大小写敏感 | `ShellArgumentPolicy.check` 子命令识别 | `#allowedSubCommand_passes` / `#unallowedSubCommand_isDenied` / `#subCommandIsCaseSensitive` / `#missingSubCommand_isDenied` |
| FR-004 子命令选项白名单 + `=` 前缀 | `matchesAny` / `isPrefixEntry` | `#subCommandOptions_exactMatch` / `#prefixEntry_matchesValueForm` / `#optionAbbreviation_isNotExpanded` |
| FR-005 危险选项优先于白名单 | `matchesDenied` | `#dangerousOptions_areDeniedEvenIfLooksHarmless` / `#dangerousOption_winsOverAllowList` / `#dangerousOption_beforeSubCommandIsDenied` |
| FR-006 全局选项位置与取值型选项 | `check` 子命令前分支 | `#globalOptionWithValue_beforeSubCommandPasses` / `#globalOption_afterSubCommandIsDenied` / `#unknownOptionBeforeSubCommand_isDenied` / `#valueOptionMissingValue_isDenied` |
| FR-007 `--` 终止符与位置参数开关 | `check` 终止符分支 | `#positionalArguments_followSwitch` / `#terminator_treatsRestAsPositional` / `#terminatorWithoutSubCommand_isDenied` / `#loneDash_isPositional` |
| FR-008 可读拒绝理由（含 CRLF 净化） | `ShellArgumentPolicy.deny` / `safe` | `#reasonSanitizesCrlf`、各拒绝用例的消息断言 |
| FR-009 拒绝走 DENIED、execute/启动零次 | `ToolExecutor.evaluatePreExecutionGuard`、`ShellArgumentGuard.REASON_CODE` | `ToolExecutorGuardTest`（4 条）、`ShellToolsLaunchTest`（零启动）、`ShellArgumentAuditTest` |
| FR-010 只有真退出才出现 exitCode | `ShellTools.completed` / 拒绝路径纯文本 | `ShellArgumentAuditTest`、`ShellToolsLaunchTest#argumentPolicyDenial_neverStartsProcess` |
| FR-011 非法策略启动期失败 | `ExecutableRule` / `SubCommandRule` 紧凑构造器、`ShellArgumentPolicy.of` | `ShellArgumentPolicyTest#invalidConfiguration_failsFast`、`ShellArgumentPolicyPropertiesTest`（3 条） |
| FR-012 配置来源 = 配置文件，零迁移 | `ShellArgumentPolicyProperties` + `application.yaml` | `ShellArgumentBindingTest`（层级键绑定 + 守卫裁决 + 缺省不收紧） |
| FR-013 不改 039 结果键 / 截止语义、不改文件与 HTTP 校验 | `ShellTools`（仅替换启动入口） | 既有 `ShellToolsTest`（17 条全绿）、`WhitelistSandboxTest`（37 条，文件/HTTP 段落未改） |
| FR-014 保留并更新 COMMAND_INJECTION 抑制理由 | `ShellTools.shell` 注解、`ProcessBuilderShellLauncher.start` | 构建期 SpotBugs 通过（`BugInstance size is 0`） |

附带覆盖：`SandboxInteractionCheckerArgumentTest`（4 条）钉住 **022 批准后预检也过参数策略**，防止「人工批准」成为绕过通道。

## 4. 命令与结果

```bash
mvn spotless:apply
mvn -B clean verify -Dowasp.skip=true
```

- 结果：`BUILD SUCCESS`，全部 10 个模块 `SUCCESS`。
- 计数（读 `target/surefire-reports/TEST-*.xml` 与 `failsafe-reports/TEST-*.xml` 的 `tests` 属性，非 `.txt` 汇总）：
  - **Surefire 1741**，failures 0，errors 0，skipped 1（`ArtifactRetentionPostgresIT`）
  - **Failsafe 8**，failures 0，errors 0，skipped 0
  - 相对基线 1683：**+58**
- 质量门禁：Spotless（`validate`）通过；P3C/PMD 通过；Checkstyle 通过；SpotBugs（Max/Low + FindSecBugs）`BugInstance size is 0`。
- OWASP 依赖检查按 AGENTS §5.3 以 `-Dowasp.skip=true` 跳过（本地不可靠，以 CI 独立 job 为准）。

## 5. 新增 / 变更用例

新增 **58** 条：8 个新测试类共 54 条，另在既有 `WhitelistSandboxTest` 内补 4 条（33 → 37）。

| 测试类 | 条数 | 职责 |
| --- | --- | --- |
| `ShellArgumentPolicyTest` | 21 | 策略判定全语义（FR-002~FR-008、FR-011） |
| `ShellArgumentPolicyPropertiesTest` | 7 | 配置折换与启动期快速失败 |
| `ShellArgumentGuardTest` | 8 | 守卫入参提取、原因码、非 shell / 非法入参容错 |
| `ShellToolsLaunchTest` | 5 | 进程启动替身：零启动 / 一次启动 / 非零退出 / 启动失败 |
| `ShellArgumentAuditTest` | 2 | 审计口径区分 DENIED 与 REAL+exitCode |
| `ToolExecutorGuardTest` | 4 | 执行器管道插入点、fail-closed、无守卫回归 |
| `SandboxInteractionCheckerArgumentTest` | 4 | 022 批准后预检同样过参数策略 |
| `ShellArgumentBindingTest` | 3 | 真实 Spring 上下文下的层级键绑定与守卫裁决 |
| `WhitelistSandboxTest`（既有，+4） | 37（原 33） | 沙箱直接调用路径的参数收窄与顺序 |

## 6. 语义决定与偏差说明

1. **配置来源选配置文件而非 008 CRUD + V5 增列**：理由见 `spec.md` 的 Assumptions（零迁移、部署级策略与「哪些程序可执行」分开治理、008 的管理面是 root 等价粗粒度接口）。
2. **`ShellArgumentPolicy` / `ExecutableRule` 的大小写口径**：子命令、选项、可执行文件名全部**大小写敏感精确比对**，与 `WhitelistSandbox.checkShellCommand` 既有口径一致；不做 Unicode 折叠。
3. **`--opt=value` 不拆解**：整 token 参与比对，靠 `=` 结尾的前缀条目命中；短选项合并与粘连写法视为未获准（保守）。
4. **危险选项匹配比白名单宽一档**：非前缀条目额外匹配 `条目 + "="`（`--exec-path` 命中 `--exec-path=/tmp/evil`）。初稿 FR-005 只写「整 token 相等」，实现按安全面更严的语义补齐后**已回写 spec 的 FR-005**，并在 `ShellArgumentPolicy#matchesDenied` 的 Javadoc 与 `plan.md` 语义小节同口径说明。属于**实现比初稿更严格**，未放宽任何已登记行为。
5. **`SandboxAction` 增加第三字段**：二参构造器保留，12 处既有调用点行为完全不变；只有 `ShellTools` 与 `SandboxInteractionChecker` 带上参数。
6. **`ToolExecutor` 构造函数新增末位参数**：既有 13 个构造器全部保留并委派，新增一个 14 参构造器专供 043 装配，旧调用点零破坏。
7. **`executePipeline` 重构**：为满足 PMD `MethodTooLongRule`（80 行）把 PRE_TOOL / 复检 / 取消三步抽成 `evaluatePreToolGate`、把守卫抽成 `evaluatePreExecutionGuard`，**判定顺序与文案逐条不变**，由既有 `PreToolHookPipelineTest` / `PreToolReCheckConcurrencyTest` / `ToolExecutorApprovalTest` 全绿佐证。
8. **`ProcessBuilder` 落到独立类**：`COMMAND_INJECTION` 抑制与唯一风险点同处一行；`ShellTools.shell` 上原抑制**保留并重写 justification**（四条缓解），另在 `ProcessBuilderShellLauncher.start` 上新增一处带同一口径理由的抑制。

## 7. 已知遗留

- 参数策略**不支持运行期热更新**：变更需重启（配置文件为事实源）。若后续要 CRUD，需先决定存储形态，届时另开规格。
- 未覆盖短选项合并（`-am`）、粘连（`-C/path`）、Shell 语法解析——均为**有意保守**（未登记即拒绝），不是漏洞。
- 参数策略只管「能不能用这组参数启动」，**不校验取值内容**（如 `git -C <path>` 的路径）：路径边界仍归 025 任务工作区与文件沙箱。
- 本任务未改 `AGENTS.md` §10-B / `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.11 的勾选与落点，按约定交协调者统一更新。

## 8. `/speckit-analyze` 口径自查

- `spec.md` 的 FR-001 ~ FR-014 每一条在 §3 追溯表里都有代码落点与至少一个测试；无孤儿 FR。
- `tasks.md` 的 T001 ~ T023 与实际改动一一对应（T012 的「抽取启动缝」最终落为 `ShellProcessLauncher` + `ProcessBuilderShellLauncher` 两个类，已在该项注明）。
- 用户故事 US1 / US2 / US3 各自有独立的可跑用例类，互不依赖即可演示。
- 未发现宪章违例；`plan.md` 的 Constitution Check 九项全过，Complexity Tracking 为空。
