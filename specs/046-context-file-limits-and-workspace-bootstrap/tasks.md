# Tasks — 规则文件读取限额与工作区级 bootstrap 默认清单（046-context-file-limits-and-workspace-bootstrap）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-014 拆分。两段改动共用同一条装配链（配置 → 装配 → `ContextLoader`），
> 但 US1 与 US2 可独立验证：US1 只改「读文件」这一处，US2 只改「合并清单」这一处，互不依赖。
> 每步可单独跑 `mvn -B -pl sableos-core test -Dtest=ContextLoaderRuleFileLimitsTest`。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`ContextLoader` 的 `systemPrompt` 组装顺序（identity → agentBody → 每个 `profile.bootstrap()` → skills）、
      `readFile` 的 `Files.readString`、`bootstrapContent` / `agentBody` 的缺失 WARN 语义；`ReactConfiguration.contextLoader`
      的装配点（`root.resolve("agents")` / `root` / `root.resolve("skills")`）；`ContextBudgetProperties` 的 record 绑定风格；
      `RunCoordinator.reasonOf` / `DefaultSingleRunService.errorOf` / `GlobalExceptionHandler` 的既有异常映射。
      确认**无新增 Flyway 迁移**、**无新增依赖**。

## 2. US1 — 单文件字节上限（P1，FR-001 ~ FR-005、FR-011、FR-013）

- [x] T002 [US1] 新增 `ContextRuleFileTooLargeException`（`sableos-core/.../context/`）：带 `relativePath` 与
      `maxFileBytes`，`ERROR_CODE = CONTEXT_RULE_FILE_TOO_LARGE`；message 固定句式含相对路径与上限，CRLF 净化用
      `replaceAll("[\r\n]", "_")` 字面形态。
- [x] T003 [US1] `ContextLoader` 新增 5 参构造器（`workspaceBootstrapDefaults` + `maxRuleFileBytes`，`≤ 0` /
      `Integer.MAX_VALUE` 快速失败），保留 3 参构造器（默认清单空、上限 1 MiB）；新增 `maxRuleFileBytes()` 访问器。
- [x] T004 [US1] 用 `readRuleFile(Path)` 替换 `readFile`：`Files.newInputStream` + `readNBytes(max + 1)`，超限抛异常、
      否则按 UTF-8 解码；`agentBody` 与 `bootstrapContent` 都改走它。
- [x] T005 [US1] 错误定位 `displayPath(Path)`：优先相对工作区根（`bootstrapDir`），其次相对 Agent 根父目录，
      生产装配下得到 `AGENTS.md` / `agents/<name>/AGENT.md` 形态。
- [x] T006 [US1] `ContextBudgetProperties` 新增 `RuleFiles`（`rules.max-file-bytes`，默认 1048576，非正 /
      `Integer.MAX_VALUE` 构造期快速失败）与 `maxRuleFileBytes()`；`ReactConfiguration.contextLoader` 传入上限。
- [x] T007 [US1] 错误映射：`RunCoordinator.reasonOf` → `CONTEXT_RULE_FILE_TOO_LARGE`；
      `DefaultSingleRunService.errorOf` 同码；`GlobalExceptionHandler` 新异常 → 400；`PreflightServiceImpl.capture`
      原样上抛（不折成「Agent 配置无法读取」）。
- [x] T008 [US1] `application.yaml` 写入 `sableos.context.rules.max-file-bytes: 1048576` 与注释（含两种失败口径）。
- [x] T009 [US1] 保留 019 总预算检查：`PromptBuilder` 未改，`BudgetExceededException` 路径不变（回归由既有 019 用例覆盖）。

## 3. US2 — 工作区级 bootstrap 默认清单（P2，FR-006 ~ FR-010、FR-012）

- [x] T010 [US2] `ContextLoader.systemPrompt` 改为遍历 `mergedBootstrap(profile.bootstrap())`。
- [x] T011 [US2] `mergedBootstrap`：`workspaceDefaults` 在前、`profile.bootstrap()` 在后；`LinkedHashSet` 按
      `Path.normalize()` 后统一 `/` 的文本去重；空条目跳过。
- [x] T012 [US2] `ContextBudgetProperties` 新增 `BootstrapFiles`（`bootstrap.defaults`，默认空列表）与
      `bootstrapDefaults()` 访问器；`ReactConfiguration.contextLoader` 传入默认清单。
- [x] T013 [US2] `application.yaml` 写入 `sableos.context.bootstrap.defaults: []` 与注释（定位根 = 工作区根、去重口径、
      示例），显式说明「默认空 = 行为不变」。
- [x] T014 [US2] 默认清单里的文件与 Agent `bootstrap` 同走 `readRuleFile`，因此同样受 US1 上限约束。

## 4. 测试

- [x] T015 [US1] `ContextLoaderRuleFileLimitsTest`：普通文件完整加载、恰好达到上限（21 中文 + 1 ASCII = 64 字节）、
      超 1 字节（22 中文 = 66 字节）失败、超限异常消息含相对路径与上限、结构化字段（`relativePath` / `maxFileBytes`）、
      构造期拒非正上限、缺省构造器取 1 MiB、超限时 `ReActLoop` 零模型调用。
- [x] T016 [US1] `ContextLoaderRuleFileLimitsTest`：`AGENT.md` 正文超限按生产布局点名 `agents/<name>/AGENT.md`。
- [x] T017 [US2] `ContextLoaderRuleFileLimitsTest`：默认清单空 = 与 3 参构造器输出逐字节一致（回归）；默认 + Agent 顺序；
      重复引用只一份；`./AGENTS.md` 与 `AGENTS.md` 规范化去重；新建 Agent 自动带上默认清单；带专用文件的 Agent 两者都加载；
      默认清单缺失文件 WARN 跳过；默认清单文件同样受上限约束；`@ParameterizedTest` 两种书写都只注入一份。
- [x] T018 [US1] `ContextLoaderTest` 四条既有用例全部保持通过（断言与语义不削弱）。
- [x] T019 [US1] `RunCoordinatorTest` 新增原因码映射用例；`DefaultSingleRunServiceTest` 新增错误码用例
      （含修掉测试桩 `copy` 丢 `errorMessage` 的既有缺陷）。
- [x] T020 [US1] `ContextRuleFilesConfigurationTest`（boot，`ApplicationContextRunner`）：默认值、kebab 覆盖绑定、
      通过生产 `ReactConfiguration.contextLoader` 工厂真的生效、非正上限绑定期失败。
- [x] T021 [US1] `GlobalExceptionHandlerTest` 新增 400 映射用例（message 含相对路径与上限）。

## 5. 验收与文档

- [x] T022 全量 `mvn spotless:apply` + `mvn -q -B verify -Dowasp.skip=true` 全绿；无新增依赖、无新增迁移。
- [x] T023 交回协调者：`docs/reports/SableOS-阶段一待办与-PRD-核查.md` §7.2 两条的勾选与落点、`AGENTS.md` §10 索引
      由**协调者统一更新**（本任务不改这两处，避免并行分支冲突）。

## 完成判据

- 普通文件、恰好上限、超限三态各有自动化用例，覆盖包含中文的 UTF-8 文件；
- 超限时断言零模型调用，且错误可定位到具体文件与上限；
- 默认清单为空时输出与改动前一致；默认 + Agent 有序、去重、对所有 Agent 生效；
- 全量门禁绿，测试数 ≥ 基线 1683（Surefire）+ 8（Failsafe）；
- 不修改 `AGENTS.md`、`docs/reports/`、`static/admin/**`。
