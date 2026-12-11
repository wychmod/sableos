# Tasks — shell 子命令与参数级授权（043-shell-argument-authorization）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-014 拆分。三个用户故事之间存在**硬依赖**（策略类 → 守卫 → 启动缝），
> 串行推进：US1（策略与接线）→ US2（危险选项与顺序规则）→ US3（启动前拒绝 vs 启动后失败的留证）。
> 每步结束都能单独跑 `mvn -B -pl sableos-tool test -Dtest='ShellArgument*Test'`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`WhitelistSandbox.checkShellCommand`（只比首 token）、`ShellTools.shell` 的
      `sandbox.enforce` 首行与 `builder.start()` 位置、`WhitelistPolicy` 的不可变快照与 `refresh`、
      `DefaultSandboxWhitelistAdmin.refreshPolicy` 的三类重建、`SandboxWhitelistBootstrap.toPolicy`、
      `ToolExecutor.executePipeline` 的六步顺序与 `finishWithoutExecution`、`SandboxInteractionChecker`（022 批准路径
      仍只校验程序名）、`ToolSandboxWiringTest` 的首行 enforce 纪律、`ShellToolsTest` 的 17 条既有用例。
      确认**无新增 Flyway 迁移**、**无新增第三方依赖**。

## 2. US1 — 参数策略与接线（P1，FR-001 ~ FR-004、FR-008、FR-012）

- [x] T002 [US1] 新增 `ShellArgumentPolicy`（`sableos-tool/.../sandbox/`）：不可变规则快照 + `check(executable, arguments)`
      返回 `Allow` / `Deny(reason)`；无该可执行文件的条目即放行（FR-002）。
- [x] T003 [US1] 新增 `ShellArgumentPolicyProperties`（`@ConfigurationProperties(prefix = "sableos.tools.shell.arguments")`）：
      `Map<String, ExecutableRule>` → 构造期校验（空/空白条目、以 `-` 开头的子命令名、空白选项）并在启动期抛出（FR-011）；
      折成不可变 `ShellArgumentPolicy`。
- [x] T004 [US1] 子命令识别：首个非选项 token，**大小写敏感精确命中**；缺失子命令即拒绝（FR-003）。
- [x] T005 [US1] 子命令之后选项：整 token 精确匹配，条目以 `=` 结尾时按前缀匹配（FR-004）。
- [x] T006 [US1] `SandboxAction` 增加可选 `arguments` 字段（`null` = 无参数信息），二参构造器保留；
      `WhitelistSandbox.checkShellCommand` 在程序白名单通过后叠加参数策略（直接调用路径兜底，FR-001）。

## 3. US2 — 危险选项与顺序规则（P2，FR-005 ~ FR-007）

- [x] T007 [US2] `denied-options` 判定先于白名单：整 token 相等或 `条目=` 前缀，理由点明「危险选项」与 token（FR-005）。
- [x] T008 [US2] 子命令之前只允许 `global-options`；`value-options` 消费后一个 token 作为取值（不校验内容）；
      全局选项出现在子命令之后即拒绝（FR-006）。
- [x] T009 [US2] `--` 终止符之后一律视为位置参数；`allow-positionals=false` 时拒绝，`true` 时放行，且要求此前已识别到子命令（FR-007）。

## 4. US3 — 启动前拒绝与启动后失败的留证（P3，FR-009、FR-010、FR-013、FR-014）

- [x] T010 [US3] core 新增 `ToolPreExecutionGuard` 契约（`check(toolName, argumentsJson)` → `Decision`）；
      `ToolExecutor` 在授权 / 钩子 / 预检之后、`tool.execute()` 之前调用，拒绝 → `finishWithoutExecution(..., DENIED)`。
- [x] T011 [US3] tool 新增 `ShellArgumentGuard`（只认 `shell` / `shell_exec`，从 `argumentsJson` 取 `executable` + `arguments`）。
- [x] T012 [US3] `ShellTools` 抽出 `ShellProcessLauncher` 作为唯一进程创建入口；生产实现
      `ProcessBuilderShellLauncher` 构造 `ProcessBuilder` 并绑定任务工作区目录；保留构造函数兼容（默认 launcher）。
      `ProcessBuilder` 单独成类是为了让 `COMMAND_INJECTION` 抑制与唯一风险点同处一行。
- [x] T013 [US3] 重写 `ShellTools` 上的 SpotBugs `COMMAND_INJECTION` justification：写明新增的参数策略是第三道收窄，
      argv 直传 / 不经 Shell 的事实不变（FR-014）。
- [x] T014 [US3] 装配：`ToolConfiguration` 启用新的 Properties、构造 policy / guard / launcher 并注入 `ShellTools`
      与 `WhitelistSandbox`；`ReactConfiguration` 把 guard 注入 `ToolExecutor`（新增**末位**构造参数，
      既有构造器全部保留并委派）。

## 5. 测试

- [x] T015 [US1] `ShellArgumentPolicyTest`：获准子命令放行、未获准子命令拒绝、无配置时行为不变（回归）、
      大小写变体拒绝、缺失子命令拒绝、选项前缀匹配与精确匹配、位置参数开关。
- [x] T016 [US2] `ShellArgumentPolicyTest`：危险选项（`-c` / `--exec-path` / `--upload-pack=evil`）拒绝且理由可读；
      `git -C <path> status` 放行、`git status -C <path>` 拒绝；`--` 终止符两种开关。
- [x] T017 [US1] `ShellArgumentPolicyPropertiesTest`：合法配置折成不可变策略；非法配置（空子命令名 / 以 `-` 开头 /
      空白选项）启动期快速失败。
- [x] T018 [US3] `ShellToolsLaunchTest`：注入计数 launcher，断言程序白名单拒绝与参数策略拒绝时 `start()` 零调用；
      断言非零退出的真实进程落 `REAL` 且结果含 `exitCode`；拒绝结果不含 `exitCode`。
- [x] T019 [US3] `ToolExecutorGuardTest`：守卫拒绝 → `DENIED` 审计、`execute()` 零调用、`errorMessage` 含
      `[DENIED:ARGUMENT_POLICY]`；守卫放行 → 正常执行；守卫自身异常 → fail-closed 拒绝。

- [x] T019a [US3] `ShellArgumentAuditTest`：同一条执行链上「参数拒绝 → DENIED 且无 exitCode」与
      「获准 + 真进程退出码非零 → REAL 且含 exitCode」两态对照。
- [x] T019b [US3] `SandboxInteractionCheckerArgumentTest`：022 批准后预检同样过参数策略，
      防止「人工批准」成为绕过参数级授权的通道。
- [x] T019c [US1] `ShellArgumentBindingTest`：真实 Spring 上下文下 `sableos.tools.shell.arguments.*`
      的层级键能绑到 record，且装配出的守卫按绑定结果裁决；未配置时不收紧。
- [x] T020 回归：`ShellToolsTest`（17 条）、`WhitelistSandboxTest`（37 条，含本规格新增 4 条）、
      `WhitelistPolicyRefreshTest`、`SandboxWhitelistAdminTest`、`ToolSandboxWiringTest`、
      `SableToolContractTest`、`ToolAttributesClassificationTest`、`SandboxViolationAuditTest`、
      `ToolExecutorApprovalTest` 全部通过且断言强度不变。

## 6. 验收与文档

- [x] T021 全量 `mvn -B clean verify -Dowasp.skip=true` 全绿；**Surefire 1741 + Failsafe 8**（基线 1683，+58）；
      无新增第三方依赖。
- [x] T022 出 `acceptance-report.md`（结论、用例数、命令与结果、FR ↔ 代码 ↔ 测试追溯表、语义偏差说明）。
- [x] T023 交回协调者：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.11 的勾选与落点、`AGENTS.md` §10-B
      由**协调者统一更新**（本任务不改这两处，避免并行分支冲突）。

## 完成判据

- 获准参数与未获准参数在同一可执行文件上可分别验收；
- 进程启动替身能证明拒绝路径零启动；非零退出与未启动在结果与审计里可区分；
- 全量门禁绿；不修改 `AGENTS.md`、`docs/reports/`、`static/admin/**`。
