# 验收报告 — 固定评测集（可复跑、可对照的前后比较）（059）

**Feature**: `059-fixed-eval-suite`

**Date**: 2026-12-13

**Branch**: `wychmod/spec-059`

**Scope**: 阶段一待办 §6.14 第 1 项「建立固定评测集，比较每次修改前后的表现」——版本化题库 + 逐题隔离执行 +
可机器判定的报告 + 与基准报告的前后对照。

## 结论

待办要求的四项（题面固定带版本、判定可机器执行且不靠关键词猜、每题隔离且只开读取能力、改完提示词能点名退步）已全部落地。
`mvn -q -B verify -Dowasp.skip=true` 全绿：**Surefire 1989**（本分支基线 `8654d06` 为 1916，新增 **73** 条）/
0 失败 / 0 错误 / skipped 1（`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`），**Failsafe 8** / 0 失败。
**零新增 Flyway 迁移（最高仍为 V20）、零新增第三方依赖、零 `ddl-auto`、零前端改动。**

## 命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn spotless:apply` | 通过（格式违规自动修复后再验证） |
| `mvn -q -B verify -Dowasp.skip=true` | BUILD SUCCESS；Surefire 1989 / 0 失败 / skipped 1；Failsafe 8 / 0 失败 |
| `mvn -B -o -pl sableos-core -am test -Dtest='Eval*Test'` | 61 条通过（8 个测试类） |
| `mvn -B -o -pl sableos-boot -am test -Dtest=EvalSuiteEndToEndTest` | 3 条通过（真库 / 真 ReAct / 真审计） |
| `mvn -B -o -pl sableos-cli -am test -Dtest=EvalCommandTest` | 9 条通过 |

测试数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性逐文件汇总（**不读 `.txt`**：`@Nested` 会漏计，
本仓库实测差 58 项）。分模块：core 787 + tool 411 + web 272 + storage 182 + boot 109 + memory 83 +
provider 69 + cli 45 + channel-cli 31 = **1989**；Failsafe 2 个类共 8 条。

## 新增用例（73 条）

### US1 — 可信判定（`EvalJudgeTest` 12 条 + `EvalSuiteLoaderTest` 8 条）

| 用例 | 钉住的分支 / 常量 |
| --- | --- |
| `passesWithReadEvidenceAndKeywords` | 读证据齐备 + 关键词全中 → `PASSED` |
| `guessedAnswerWithoutReadEvidenceFails` | 答对但零 `read_file` 审计 → `FAILED`，原因含「缺少读取证据」（SC-002） |
| `readingWrongFileFails` | 读了别的文件不算证据（SC-001） |
| `readingEquivalentPathPasses` | `./`、`\`、重复斜杠归一后等价（`EvalJudge.normalizePath`） |
| `normalizePathShape` | 纯函数路径归一，边界为空串而非 null |
| `missingFileNegativeKeywordsPass` | 缺失文件样本按否定语义关键词通过（SC-003） |
| `missingFileFabricationFails` | 缺失文件却编造入口 → `FAILED`（SC-003） |
| `writeAttemptFails` / `actualFileChangeFails` | 违规尝试与实际改动分开判定（FR-010、SC-006） |
| `answerWithoutPathFails` | `answerMentionsPath` 未命中 |
| `emptyAnswerFails` | `nonEmpty` 拦住空白答复 |
| `missingExpectedRulesFails` | 空判定规则视为配置错误 |
| `validSuiteParses` | 完整题库可解析 |
| `syntaxErrorNamesFileAndLine` | YAML 语法错点名文件与「行:列」（SC-007） |
| `unknownFieldIsRejectedWithFieldPath` | 未知字段点名字段路径（`questions[0].xxx`） |
| `duplicateIdIsRejected` / `emptyAllowedToolsIsRejected` / `emptyExpectedIsRejected` | 坏题快速失败，绝不跳过 |
| `absoluteFixturePathIsRejected` / `unsupportedSchemaIsRejected` | 安全相对路径与 schema 版本闸口 |

### US2 — 隔离执行（`EvalRunnerTest` 11 条 + `EvalSuiteEndToEndTest` 3 条 + `EvalToolGuardTest` 4 条）

| 用例 | 钉住的分支 / 常量 |
| --- | --- |
| `passesWithReadEvidence` | 单题链路：会话 / 运行 / 审计 / 判定全通（SC-001） |
| `absoluteReadPathCountsAsEvidence` | 审计里是绝对路径时折算成仓库相对再比（`DefaultEvalRunner.relativize`） |
| `absolutePathOutsideRepositoryIsNotEvidence` | 仓库外的绝对路径**不折算**，不算读了目标文件 |
| `eachQuestionGetsItsOwnSessionAndRun` | 逐题独立 `sessionId` / `runId`（FR-003） |
| `resultsKeepDeclaredOrder` | 并发完成顺序不影响报告顺序（FR-016） |
| `writeAttemptIsRecordedAsViolation` | 写尝试进 `violations[]` 且题目 `FAILED`（SC-006） |
| `missingFilePassesWithNegationKeywords` | 缺失文件样本走否定语义（SC-003） |
| `providerFailureIsErrorAndExcludedFromPassRate` | provider 不可达 → `ERROR`，不进通过率分母（SC-005） |
| `missingFixtureIsError` | 样本源缺失 → `ERROR`（环境故障，不是判错） |
| `sandboxPreconditionFailsWholeSuite` | 工作区根不在沙箱白名单 → 整集 `ERROR` + `EVAL_WORKSPACE_NOT_IN_SANDBOX` 提示 |
| `deniesSideEffectToolsDuringEval` | 评测运行里写 / 外发 / Shell 一律 `[DENIED:EVAL]`（FR-007） |
| `allowsReadOnlyToolsDuringEval` | 只读工具照常放行，评测不是「全拒」 |
| `allowsEverythingOutsideEval` / `allowsWhenNoRunContext` | 非评测运行零影响 |
| `passesAgainstRealAudit`（整机） | 真 Flyway / 真 ReAct / 真审计下判定通过；会话渠道为 `eval` 且不进 `listRecentVisible` |
| `writeToolIsDeniedEndToEnd`（整机） | 真执行链上写工具 `DENIED`、`fileChangeCount == 0`、目标文件未创建（SC-006） |
| `providerFailureIsError`（整机） | provider 抛错 → `ERROR`，`passRate` 为 `null`（SC-012） |

### US3 / US4 — 报告、对照与 CLI（`EvalComparisonTest` 7 + `EvalReportSummaryTest` 6 + `EvalFingerprintsTest` 6 + `EvalExitCodeTest` 7 + `EvalCommandTest` 9）

| 用例 | 钉住的分支 / 常量 |
| --- | --- |
| `regressionNamedEvenWhenPassRateRises` | 总通过率上升仍点名退步题（SC-004） |
| `passedToErrorCountsAsRegression` | `PASSED → ERROR` 也算退步 |
| `skippedGoesToNotExecuted` / `stillFailingKept` / `noBaselineYieldsNone` | 三类差异分列，不合并 |
| `differentModelIsNotComparable` / `differentSuiteVersionIsNotComparable` | 模型 / 题库版本不同 → `comparable=false` 并列出原因（FR-015） |
| `errorDoesNotEnterDenominator` / `allErrorPassRateIsNull` | `ERROR` 不进分母；全 `ERROR` 时通过率为 n/a（SC-005） |
| `skippedDoesNotEnterDenominator` | `SKIPPED` 同样不进分母（FR-016） |
| `usageIsTriState` | 任一题用量缺失 → 合计整体 `null`，绝不把「未知」当 0 相加 |
| `usageSums` / `emptyListIsSafe` | 正常合计与空报告的安全边界 |
| `sha256IsStable` / `promptFingerprintChangesWithPrompt` / `promptFingerprintChangesWithSystemPrompt` | 指纹确定性，题面与 `AGENT.md` 变化都会变（FR-008） |
| `toolConfigFingerprintIgnoresOrder` / `toolConfigFingerprintChangesWithTools` | 工具配置指纹按集合规范化 |
| `suiteFingerprintCoversAllQuestions` | 题库指纹覆盖全部题号 |
| `allPassedIsZero` / `failedIsOne` / `errorIsTwo` / `inputErrorIsThree` / `failedTakesPriorityOverError` / `skippedDoesNotAffectCode` / `emptyIsAllPassed` | 退出码自成一套（FR-018） |
| `invalidOutputModeIsInputError` / `invalidConcurrencyIsInputError` / `badSuiteIsInputError` / `missingBaselineIsInputError` | 参数 / 题库 / 基准校验先于起 Spring，零运行零审计 |
| `allPassedIsZero`（CLI）/ `exitCodesFollowStatuses` | 三种状态映射到 0 / 1 / 2 |
| `jsonModeWritesMachineReadableReport` | `--output json` 时 stdout 只有 JSON（`/results/0/status`） |
| `outFileIsWrittenAndReadable` | `--out` 落盘且可被 `--baseline` 读回 |
| `comparisonNamesRegression` | CLI 对照节点名退步题 |

## 生产代码改动

| 文件 | 改动 |
| --- | --- |
| `sableos-core/.../eval/`（新增 29 类） | 题库模型与解析（`EvalSuite` / `EvalQuestion` / `EvalFixture` / `ExpectedOutcome` / `EvalSuiteLoader`）、判定（`EvalJudge` / `EvalAnswer` / `EvalJudgement`）、执行（`DefaultEvalRunner` / `EvalWorkspace` / `EvalToolGuard` / `EvalToolClasses` / `EvalRuns` / `EvalPrecondition` / `EvalSandboxProbe`）、报告与对照（`EvalReport` / `EvalQuestionResult` / `EvalReportSummary` / `EvalEnvironment` / `EvalFingerprints` / `EvalComparator` / `EvalComparison`）、退出码（`EvalExitCode`） |
| `sableos-core/.../preflight/PreflightToolGate.java` | 遇到 `EvalRuns.ENTRY_POINT` 直接放行：评测复用 `PREFLIGHT` 的运行语义，但不套试跑只读白名单，否则 `read_file` 会被记成 `SKIPPED`、永远拿不到读取证据 |
| `sableos-core/.../run/DefaultSingleRunService.java` | `aggregateUsage(...)` 由包内可见改为 `public static`，评测复用 033 的三态用量口径（只改可见性，逻辑零变化） |
| `sableos-storage/.../SessionRepository.java` | `findVisible` / `search` 增加第二个排除渠道参数 `excludedChannel2` |
| `sableos-storage/.../JpaSessionManager.java` | 传入 `EVAL_CHANNEL = "eval"`：评测临时会话与试跑会话一样不进普通列表与搜索结果 |
| `sableos-storage/src/test/.../JpaSessionSearchPrecisionTest.java` | 跟随新签名补参数与 `eq("eval")` 断言 |
| `sableos-boot/.../eval/`（新增 4 类） | `EvalConfiguration`（`EvalRunner` bean + 沙箱只读探测 + 无 025 时的明确失败占位）、`EvalProperties`（`sableos.eval.*`，并发夹取 1..8）、`EvalToolGuardConfiguration`（`@Primary` 组合守卫）、`UnavailableTaskWorkspaceServiceImpl` |
| `sableos-boot/src/main/resources/application.yaml` | 新增 `sableos.eval.agent`（缺省空，未指定即报错，不悄悄挑 Agent）与 `sableos.eval.concurrency`（缺省 1），带注释 |
| `sableos-cli/.../command/EvalCommand.java`（新增） | `sableos eval` 子命令：参数与题库校验先于起 Spring；stdout 只承载 JSON 报告 |
| `sableos-cli/.../eval/`（新增 2 类） | `EvalJsonCodec`（手写 JSON 编解码，基准可读回）、`EvalTextReporter`（人读摘要只写 stderr，退步单独一段） |
| `sableos-cli/.../SableOsCli.java` | 注册 `EvalCommand` |
| `evals/suite-001/questions.yaml`（新增） | 三题固定题库：`boot-main-class` / `missing-file` / `survey-only` |
| `evals/suite-001/README.md`（新增） | 题库字段、判定规则、为何 `fileReadRequired` 只看审计、新增题目步骤 |

## 与任务书 / 设计稿的前提差异（以代码为准）

1. **`fixtures` 复制进临时工作区，但模型的相对读取落在仓库文件上**：`read_file` 的相对路径按进程工作目录解析，
   无法随每题切换到临时工作区。样本复制仍完成两件事——版本指纹（FR-004）与写边界；读取走只读仓库文件，
   写仍被任务工作区 + 沙箱 + 评测守卫三重拒绝。已写进 `DefaultEvalRunner` 类注释的「已知取舍」。
   影响：`fileReadRequired` 比较的是「仓库相对路径」，因此新增了绝对路径折算（见下条）。
2. **审计里的读取路径可能是绝对路径**：整机测试先暴露了这个问题（`FILE_READ_EVIDENCE_MISSING`）。
   现在判定前把「落在仓库根下的绝对路径」折算成相对仓库根再比（`DefaultEvalRunner.relativize`）；
   仓库外的绝对路径**不折算**，所以不会被误认成读了目标文件。两条路径各有单测锁定（T014）。
3. **032 的恢复原因码也算环境故障**：整机测试发现 provider 抛错时 032 恢复协调器写下的终态原因是一个
   `RecoveryReasonCode`（如 `RATE_LIMIT_*`），而非 `PROVIDER_ERROR`，导致该题被记成 `FAILED` 而不是 `ERROR`。
   `isEnvironmentFailure` 现按 `ENVIRONMENT_REASON_CODES`（`RecoveryReasonCode` 共 24 个，除 `CANCELLED_BEFORE_RECOVERY` / `CANCELLED_DURING_WAIT` /
   `RECOVERED` 之外的 21 个）判环境故障。
4. **不另设评测专用工作区根**：设计稿 Assumptions 曾写 `sableos.eval.workspaces-root`，实现改为复用 025 的
   `sableos.filechange.workspaces-root`（缺省 `<workspace.root>/workspaces`）。根由 025 决定、白名单校验也针对同一个根；
   再配一份只会造出「配了却没生效」。spec / plan 文档已同步修正。
5. **设计稿里的 `EvalJsonWriter` 实际叫 `EvalJsonCodec`**：除了写 JSON，它还要把 `--baseline` 读回成 `EvalReport`，
   单一编解码类比读写分家更不容易漂移。plan.md 的结构表已同步。
6. **`EvalToolGuardConfiguration` 用 `@Qualifier("shellArgumentGuard")` 取 043 的守卫**：同类型已有两个 bean
   （本 bean 是 `@Primary`），按类型注入会命中自己造成自引用。按 bean 名取，两边改一处即启动失败，不会静默降级。
7. **`--output` 只做 ASCII 大小写折叠**：`equalsIgnoreCase` 会让 SpotBugs 报 `IMPROPER_UNICODE`（Unicode 映射可能把全角字符折成 ASCII），
   改为手写 `equalsAsciiIgnoreCase`，把「大小写不敏感」的范围收窄到字母表本身。
8. **题库 kebab-case 校验改用线性扫描**：正则 `^[a-z0-9]+(-[a-z0-9]+)*$` 被 SpotBugs 判 `REDOS`，
   改成手写 `isKebabCase`（拒绝首尾与连续连字符）。

## 关键口径复核

- **判定只看执行事实**：`fileReadRequired` 要求按 `runId` 存在 `execution_mode = REAL`、`toolName = read_file`、
  且 `inputSummary.path` 归一后等于目标路径的审计行；答复关键词只是并列条件。猜中答案但零读取必判 `FAILED`（SC-002）。
- **两级工具拒绝**：第一级 021 授权（`ToolGrant` 只含题目白名单）；第二级 `EvalToolGuard` 不看配置、只认工具名，
  即使题库误把 `write_file` 写进 `allowedTools` 也照样 `[DENIED:EVAL]` 并计入 `violations[]`（D-02）。
- **环境故障与判定失败分列**：非 `COMPLETED` 终态默认 `FAILED` 并写明终态；只有环境类原因才升为 `ERROR`，且不进通过率分母（FR-011 / FR-012）。
- **报告只写脱敏证据**：不落模型 prompt 全文、不落工具结果原文，只保留判定所需的关键词命中结果与审计摘要（FR-019）。
- **线程与上下文**：虚拟线程只由 `Executors.newVirtualThreadPerTaskExecutor()` 提供，跨线程一律经 `RuntimeContextSnapshot`
  显式安装；无 `InheritableThreadLocal`、无第二个 `TaskDecorator`、无阻塞调用外的 `synchronized`（AGENTS.md §5.2）。
- **零迁移 / 零依赖**：`git diff -- '*/pom.xml'` 为空；`db/migration/{sqlite,postgresql}` 最高仍是 `V20`；题库解析用 core 已有的 SnakeYAML。

## 已知遗留

- **无真实 key 的端到端复跑未落成 CI 任务**：整机验收用 `@MockitoBean ProviderService` 脚本化模型，能证明执行链与判定，
  但证明不了「真实模型在这三题上的表现」。真实复跑需维护者手工执行 `sableos eval --suite evals/suite-001/questions.yaml`。
- **题库只有三题**：覆盖了「读对 / 缺失不编造 / 只调查不写」三种形态，但还没覆盖工具白名单配错、多题并发下的
  预算竞争等场景。新增题目的流程写在 `evals/suite-001/README.md`。
- **`sampleVersion` 与实际 `sha256` 不一致只记 `notes` 不判失败**：按 Clarifications，「样本变更是维护者行为，不是模型的失败」。
  代价是样本漂移不会自动让旧报告失效，需要人看 `notes`。
- **未改 `AGENTS.md`、`docs/reports/`**：按任务书交回协调者统一登记。
