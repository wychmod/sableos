# 验收报告 — 规则文件读取限额与工作区级 bootstrap 默认清单（046）

**Feature**: `046-context-file-limits-and-workspace-bootstrap` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-11

**分支**: `feature/backlog-spec-kit`（worktree `spec-046`）

**待办原文**: [阶段一待办 §7.2](../../docs/reports/SableOS-阶段一待办与-PRD-核查.md#72-上下文预算与工具结果分层) 的两条合并——
「限制系统消息规则文件的读取大小」与「为所有 Agent 增加工作区级 `bootstrap` 默认清单」。

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | 新增 `com.sableos.core.context.ContextRuleFileTooLargeException`（`ERROR_CODE = CONTEXT_RULE_FILE_TOO_LARGE`，带 `relativePath` / `maxFileBytes`，message 固定句式含相对路径与上限）；`ContextLoader` 新增 5 参构造器（工作区默认清单 + 单文件上限，`≤ 0` / `Integer.MAX_VALUE` 快速失败）与 `maxRuleFileBytes()`，`readRuleFile` 按「上限 + 1」字节读取后判超限再解码，`mergedBootstrap` 先默认后 Agent 并按规范化相对路径去重 |
| core 错误映射 | `RunCoordinator.reasonOf` → `CONTEXT_RULE_FILE_TOO_LARGE`；`DefaultSingleRunService.errorOf` 同码透传；`PreflightServiceImpl.capture` 原样上抛（不被折成「Agent 配置无法读取」） |
| boot | `ContextBudgetProperties` 新增 `rules.max-file-bytes`（默认 1048576，非正快速失败）与 `bootstrap.defaults`（默认空列表）两段及访问器；`ReactConfiguration.contextLoader` 注入并使用两者 |
| boot 配置 | `application.yaml` 写入 `sableos.context.rules.max-file-bytes: 1048576` 与 `sableos.context.bootstrap.defaults: []`，含注释与示例（定位根 = 工作区根、去重口径、两种失败对外口径） |
| web | `GlobalExceptionHandler` 新增 `ContextRuleFileTooLargeException` → HTTP 400 专用 handler（不走通用 `IllegalArgumentException`，避免与「原样回显调用方输入」混淆） |
| 测试 | core `ContextLoaderRuleFileLimitsTest`（18，新增）、`ContextLoaderTest`（4，回归不变）、`RunCoordinatorTest`（5，+1）、`DefaultSingleRunServiceTest`（11，+1，并修掉测试桩 `copy` 丢 `errorMessage` 的既有缺陷）；boot `ContextRuleFilesConfigurationTest`（5，新增）；web `GlobalExceptionHandlerTest`（18，+1） |

未新增 Maven 模块、未新增第三方依赖、未新增 Flyway 迁移；`com.sableos.core..` 对外部模块保持零依赖（`ArchitectureTest` 通过）。

## 2. 需求落点

| 需求 | 落点 |
| --- | --- |
| FR-001 配置键 `sableos.context.rules.max-file-bytes`，默认 1 MiB | `ContextBudgetProperties.RuleFiles`（`sableos-boot/.../prompt/ContextBudgetProperties.java:61`）、`application.yaml` 的 `sableos.context.rules` |
| FR-002 作用于 `AGENT.md` 正文来源与每个 bootstrap | `ContextLoader.agentBody`（`:200`）与 `ContextLoader.bootstrapContent`（`:209`）都改走 `readRuleFile` |
| FR-003 按字节计、恰好上限可加载、按「上限 + 1」读 | `ContextLoader.readRuleFile`（`:218`）：`Files.newInputStream` + `readNBytes(max + 1)`，超限判定在 UTF-8 解码之前 |
| FR-004 超限 fail-fast，消息含相对路径 + 上限 | `ContextRuleFileTooLargeException`；定位由 `ContextLoader.displayPath`（`:237`）给出（相对工作区根优先） |
| FR-005 零模型调用、运行终态 `CONTEXT_RULE_FILE_TOO_LARGE`、Web 400 | `RunCoordinator.reasonOf`（`sableos-core/.../run/RunCoordinator.java:937` 新增分支）、`DefaultSingleRunService`、`GlobalExceptionHandler.handleRuleFileTooLarge` |
| FR-006 `bootstrap.defaults` 默认空、空时逐字节一致 | `ContextBudgetProperties.BootstrapFiles`、`ContextLoader.mergedBootstrap`（空清单时仅遍历 `profile.bootstrap()`） |
| FR-007 先默认后 Agent | `ContextLoader.mergedBootstrap`（`:142`） |
| FR-008 按规范化相对路径去重 | `ContextLoader.normalizedRelativePath`（`Path.normalize()` + 分隔符统一，`InvalidPathException` 退回原文） |
| FR-009 对所有 Agent 生效（含新建） | 默认清单挂在 `ContextLoader` 上、按 `Profile` 组装时合并，与 Agent 创建时间无关 |
| FR-010 缺失文件 WARN 跳过 | `ContextLoader.bootstrapContent` 的既有分支未改 |
| FR-011 上限非正启动期失败 | `ContextLoader` 构造器与 `RuleFiles` 紧凑构造器各校验一次 |
| FR-012 定位根 = 工作区根 | `ReactConfiguration.contextLoader` 把 `bootstrapDir`（=`root`）与默认清单一起传入 |
| FR-013 保留 019 总预算检查 | `PromptBuilder` / `BudgetExceededException` 未改；019 既有用例在本轮全量构建中全绿 |
| FR-014 无新增迁移 | 仓内 `db/migration/{sqlite,postgresql}/` 未改动 |

## 3. 自动化验收用例

### 3.1 US1 — 单文件字节上限（`sableos-core` `ContextLoaderRuleFileLimitsTest`）

上限 `64` 字节；中文 UTF-8 每字 3 字节，因此「21 中文 + 1 ASCII」恰好 64、「22 中文」= 66 越限——**字符数远小于上限却仍越限**，直接证明按字节计。

| 用例 | 断言 | 结果 |
| --- | --- | --- |
| `normalFile_loadsCompletely` | 10 个中文（30 字节）完整进入 system prompt | 通过 |
| `exactlyAtLimit_loadsCompletely` | 内容字节数恰为 64，完整加载且不报错（上限是「≤」） | 通过 |
| `oneByteOverLimit_failsFast` | 66 字节 → 抛 `ContextRuleFileTooLargeException`，消息含 `base.md`、`64 bytes`、「未向模型发送不完整规则」 | 通过 |
| `oversizedAgentBody_reportsRelativePath` | 生产布局（`bootstrapDir` = 工作区根）下超限 `AGENT.md` 的消息点名 `agents/ops/AGENT.md` | 通过 |
| `oversizedException_carriesStructuredFields` | `relativePath() == "big.md"`、`maxFileBytes() == 64`，供映射与诊断复用 | 通过 |
| `nonPositiveLimit_failsAtConstruction` | 上限 `0` / `-1` 在构造期抛 `IllegalArgumentException`（点名 `max-file-bytes`） | 通过 |
| `defaultConstructor_usesDefaultLimit` | 3 参构造器取 `DEFAULT_MAX_RULE_FILE_BYTES`（1 MiB），既有装配不变 | 通过 |
| `oversizedFile_neverCallsProvider` | 规则文件超限时 `ReActLoop.runWithReason` 在组装阶段抛错，`ProviderService` **零交互** | 通过 |

### 3.2 US2 — 工作区级 bootstrap 默认清单（同一测试类）

| 用例 | 断言 | 结果 |
| --- | --- | --- |
| `emptyDefaults_behavesLikeBefore` | 默认清单空时输出与 3 参构造器**逐字节相等**（回归） | 通过 |
| `defaultsThenAgentOrder_isPreserved` | 默认「工作区共享规则」出现在 Agent「专用规则」之前 | 通过 |
| `duplicateReference_loadsOnce` | 默认写 `AGENTS.md`、Agent 写 `./AGENTS.md`，共享正文只出现 1 次 | 通过 |
| `normalizedPathDeduplicates` | 默认清单内部 `./AGENTS.md` 与 `AGENTS.md` 规范化后只算一份 | 通过 |
| `laterCreatedAgent_alsoGetsDefaults` | 一个「既有」、一个「新建」Agent，都带默认清单正文 | 通过 |
| `agentWithOwnBootstrap_loadsBoth` | 带专用启动文件的 Agent 同时加载默认清单与自己的文件 | 通过 |
| `missingDefaultFile_isSkipped` | 默认清单里的缺失文件 WARN 跳过，其余照常加载 | 通过 |
| `defaultFile_isSubjectToLimit` | 默认清单里的文件同样受 US1 上限约束 | 通过 |
| `singleAgentsFileInjectedOnce`（`@ParameterizedTest`，`AGENTS.md` / `./AGENTS.md`） | Agent 自己重复写两次 `AGENTS.md`，系统消息只含一份 | 通过（2 次） |

### 3.3 错误映射与装配（其余模块）

| 用例 | 断言 | 结果 |
| --- | --- | --- |
| `RunCoordinatorTest.ruleFileTooLargeMapsToStableTerminalReason` | `FAILED` + `terminalReason=CONTEXT_RULE_FILE_TOO_LARGE`，`errorMessage` 含路径与上限 | 通过 |
| `DefaultSingleRunServiceTest.ruleFileTooLargeUsesStableErrorCode` | `--output` 错误码稳定为 `CONTEXT_RULE_FILE_TOO_LARGE` | 通过 |
| `ContextRuleFilesConfigurationTest`（5） | 默认值；kebab 覆盖绑定；通过生产 `ReactConfiguration.contextLoader` 工厂真的生效（上限 + 默认清单）；非正上限绑定期失败 | 通过 |
| `GlobalExceptionHandlerTest.ruleFileTooLargeMaps400` | HTTP 400，message 含 `AGENTS.md` 与 `1048576 bytes` | 通过 |
| `ContextLoaderTest`（4，既有） | 全段注入 / 无缓存 / Skill 缺失点名 / Bootstrap 缺失 WARN 四条语义不变 | 通过 |

> 测试桩修正说明：`RunCoordinatorTest.MemoryStore.copy` 此前忽略 `transitionToTerminal` 传入的 `errorMessage`，
> 导致「终态错误消息」在桩里恒为旧值。新增用例需要断言 `errorMessage`，故补上该参数（生产 `RunStore` 本就持久化它，
> 属测试桩与生产契约对齐，不削弱任何既有断言）。

## 4. 执行命令与结果

环境：Windows 10（win32），Oracle JDK `21.0.3`，Apache Maven `3.9.8`；OWASP Dependency-Check 按仓库配置本地跳过，
以 CI 独立 job 为权威门禁（本报告不虚报本地 NVD 扫描）。

```bash
mvn spotless:apply
mvn -q -B verify -Dowasp.skip=true
```

| 命令 | 结果 |
| --- | --- |
| `mvn -B -pl sableos-core test -Dtest='ContextLoaderRuleFileLimitsTest,ContextLoaderTest,RunCoordinatorTest,DefaultSingleRunServiceTest'` | 38 项通过，0 失败 |
| `mvn -B -pl sableos-boot -am test -Dtest=ContextRuleFilesConfigurationTest` | 5 项通过 |
| `mvn -B -pl sableos-web -am test -Dtest=GlobalExceptionHandlerTest` | 18 项通过 |
| **`mvn -q -B verify -Dowasp.skip=true`（全量）** | **BUILD SUCCESS** |

### 4.1 测试计数（读 `target/**/TEST-*.xml` 的 `tests` 属性，不汇总 `.txt`）

| 套件 | 本次 | 基线（2026-12-11） | 增量 |
| --- | --- | --- | --- |
| Surefire | **1709**（0 失败 / 0 错误 / skipped 1，`ArtifactRetentionPostgresIT` 无 PostgreSQL 时 `assumeTrue`） | 1683 | **+26** |
| Failsafe | **8**（0 失败） | 8 | 0 |

新增 26 项构成：`ContextLoaderRuleFileLimitsTest` 18 + `ContextRuleFilesConfigurationTest` 5 +
`GlobalExceptionHandlerTest` +1 + `RunCoordinatorTest` +1 + `DefaultSingleRunServiceTest` +1。

## 5. 与待办前提的差异（以代码为准）

- **待办原文说「给 `bootstrap` 启动文件设置单文件字节上限」**：实现额外把上限也用在 `AGENT.md` 正文来源文件上，
  因为待办同句的「避免模型只收到半份规则」同样适用于 `AGENT.md` 正文（它也是规则来源）。这不是偏离，属实现层面的
  一致化；已在 `spec.md` FR-002 写明。
- **待办建议的配置键**为 `sableos.context.rules.max-file-bytes` 与 `sableos.context.bootstrap.defaults`，实现采用同名前缀，
  唯一细节是 `max-file-bytes` 的实际键为 `sableos.context.rules.max-file-bytes`（kebab-case，与仓库既有风格一致）。
- **`ContextLoader` 的 5 参构造器**新增了 `Integer.MAX_VALUE` 上限的拒绝分支：读取侧按「上限 + 1」探测越界，
  若上限取 `Integer.MAX_VALUE` 会整型溢出，把超限文件误判为恰好达标。这是实现发现的前提修正，已写进 spec 的 Assumptions 之外
  在异常/构造器注释中说明。

## 6. 已知遗留

- 默认清单允许绝对路径（与既有 `Profile.bootstrap()` 一致，不额外禁止）；本规格不为绝对路径提供语义保证，
  由运维显式启用的工作区配置负责。若后续需要严格限制为「工作区内相对路径」，应在装配层加 `startsWith` 校验，属独立需求。
- 去重按相对路径文本判等，不做 `toRealPath`。若同一份文件经两条不同相对路径（如软链与真实路径）进入，会各加载一次；
  规则文件不跟随软链语义，这是有意取舍（避免热路径文件 IO）。如需强制，须改为真实路径判等并承担 IO 成本。
- `mvn verify` 本地跳过 OWASP 依赖扫描，按仓库约定以 CI 独立 job 为准。
- `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §7.2 的勾选与落点、`AGENTS.md` §10 索引由**协调者统一更新**，
  本任务未改这两处（避免并行分支冲突）。
