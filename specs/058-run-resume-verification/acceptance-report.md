# 验收报告 — 恢复前核对现场与结果不明的操作（058）

**Feature**: `058-run-resume-verification`

**状态**: 已实现并通过全量构建

**分支 / 基线**: `wychmod/spec-058`（工作区基线 `56eb369`，即 057 已合入、V22 已存在）

**范围**: `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.12 第二条「恢复前核对现场」，含子项「恢复时给缺失工具结果的调用补上中断说明」。
057 定义的 `ResumePreflight` SPI 在本 feature 内被真实现场核对替换，**签名零改动**。

---

## 1. 结论

| 验收判据 | 结果 | 证据 |
| --- | --- | --- |
| 恢复前由若干项独立检查组成，任一项拦下即短路并保留第一个真原因 | ✅ | `DefaultResumeVerifier.standard(...)` 固定七项顺序；`ResumeVerificationTest#stopsAtFirstBlockage` |
| 拦下时原因码、影响范围、核对方法三样齐全 | ✅ | `ResumeBlockage` 四段固定短语 + `ResumeReasonCodes` 稳定原因码；`ResumeVerificationIdempotencyTest#preflightTranslatesVerdict` 断言 `detail` 含「影响范围：」「核对方法：」 |
| 文件已写入但结果未保存：有变更记录且现盘一致 → 按已确认放行、不重放 | ✅ | `ResumeVerificationTest#confirmedByDiskEvidence`（`verifiedCalls` 含该调用、`unconfirmedToolCallIds` 不含它） |
| 同一场景无变更记录 / 现盘对不上 → 拦下 | ✅ | `#noEvidenceBlocks`（`BLOCKED_AMBIGUOUS_WRITE`）、`#unknownWriteMismatchIsBlocked`（`BLOCKED_WORKTREE_CHANGED`） |
| 通知已发出但回执丢失 → 一律拦下、绝不自动重发 | ✅ | `#notifyIsNeverResent`（`BLOCKED_AMBIGUOUS_NOTIFY`），核对器路径内**不存在**任何重发分支 |
| 同一提交下手改过文件 → 拦下 | ✅ | `#confirmedWriteModifiedByHand`（`BLOCKED_WORKTREE_CHANGED`） |
| 权限被收回 → 拦下并指明工具名 | ✅ | `#revokedToolBlocks`（`BLOCKED_PERMISSION_REVOKED`，explanation 含工具名） |
| 对照：纯只读中断 + 现场一致 → `PASS`、允许重读、待人工核对数为 0 | ✅ | `#readOnlyGetsNoticeAndMayReRead`（`pendingVerificationCount()==0`） |
| 同轮两个同名调用只缺第二个：第一个不变、第二个恰好一条说明 | ✅ | `PromptBuilderResumeNoticeTest#onlyMissingCallGetsNotice` |
| 重复恢复不重复补写、不触发执行 | ✅ | `#repeatedResumeDoesNotDuplicate`（两次产物 `isEqualTo`、`executions == 0`、会话 `messages()` 不变） |
| `sessions.messages_json` 与 `tool_invocations.result_json` 一字不动 | ✅ | 说明只在 `PromptBuilder` 组装期现算（`RunContext` 携带标识，不落库）；`#onlyMissingCallGetsNotice` 断言会话消息逐项相等 |
| 多次核对不改快照、不改变更记录、工具零执行 | ✅ | `ResumeVerificationIdempotencyTest#repeatedVerificationHasNoSideEffects`（快照行 `List` 相等、载荷串相等、变更记录为空） |
| CLI 被拦下 → 非零退出、打印原因码、不产生运行行 | ✅ | `RunResumePlannerVerificationTest#blockedVerdictRejectsPlan` → `RunResumePlanner.Rejected`；`RunCommandResumeTest#missingCheckpointExitsTwo` 钉住退出码 2 |
| 只读端点 `GET /api/v1/runs/{runId}/resume-verification`：401 / 403 / 404 与既有端点同口径 | ✅ | `ResumeVerificationApiTest#accessControl`（404 / 403 / 401 三段断言）；结论为 200，拦截不是错误 |
| 端点不含载荷原文 | ✅ | `#passProjectsChecks` 断言 `$.data.messagesJson` 不存在；`ResumeVerificationView` 只有固定短语与标识 |
| 核对器缺席 / 抛异常 → fail-closed，不伪装通过、不抛 500 | ✅ | `#missingVerifierIsReported`（`RESUME_UNAVAILABLE`）、`#verifierFailureIsFailClosed`（`BLOCKED_VERIFIER_ERROR`）；`VerifyingResumePreflight` 同语义 |
| 旧快照没有配置指纹 → 跳过而不是判为变化 | ✅ | `ResumeVerificationTest#missingFingerprintIsSkipped`；`ConfigFingerprintTest#snapshotWithoutContextLeavesFingerprintEmpty` |
| 生产装配要求全部读取口齐备，缺一个整体回落 057 默认校验 | ✅ | `CheckpointConfiguration.resumePreflight` → `buildVerifier(...)` 任一为 null 即返回 `null` → `DefaultResumePreflight` |
| **零新增 Flyway 迁移** | ✅ | `git status -- '*db/migration*'` 为空；配置指纹在 `payload_json` 内（`schemaVersion` 1 → 2） |
| **零新增依赖** / 未改 `AGENTS.md` / `docs/reports/` / `static/admin/**` / `frontend/` | ✅ | `git status -- '*pom.xml'` 为空；改动只含 Java 与 `specs/058-*` |
| `mvn -q -B verify -Dowasp.skip=true` 全绿 | ✅ | 见 §4 |

---

## 2. 四件产物

| 文件 | 内容 |
| --- | --- |
| `specs/058-run-resume-verification/spec.md` | 3 个用户故事（P1/P2/P3）、FR-001 ~ FR-017、边界情况、SC-001 ~ SC-006 |
| `specs/058-run-resume-verification/plan.md` | 宪法检查（全 ✅）、采集 / 判定分离的理由、七项检查设计、数据模型演进、恢复流程接入点、复杂度跟踪（空） |
| `specs/058-run-resume-verification/tasks.md` | T001 ~ T036，7 个阶段，全部勾选 |
| `specs/058-run-resume-verification/acceptance-report.md` | 本文件 |

---

## 3. 交付物清单

### 3.1 core：核对子包 `com.sableos.core.checkpoint.verify`（新增）

**结论与端口**

- `ResumeVerifier`（端口）、`ResumeVerdict`（`sealed`：`Pass` / `Blocked`）、`ResumeBlockage`、`ResumeReasonCodes`、`VerifierCheck`
- `CheckOutcome`、`VerificationChecker`、`VerificationFacts`、`ResumeFactsCollector`、`DefaultResumeFactsCollector`
- `DefaultResumeVerifier`（顺序执行 + 首个拦截短路 + 采集 / 检查异常 fail-closed）
- `ResumeTargetGuard`（沙箱白名单窄端口）、`MinimizedArgs`（从 048 最小化摘要取 `path` / `executable` + `arguments` / `url`）

**七项检查（生产顺序）**

| # | 检查类 | 检查名 | 原因码 |
| --- | --- | --- | --- |
| 1 | `SnapshotIntegrityChecker` | 快照完整性 | `NO_CHECKPOINT` / `NOT_RESUMABLE` / `PAYLOAD_INVALID`（沿用 057）、`BLOCKED_SNAPSHOT_INVALID`、`BLOCKED_SESSION_OWNERSHIP` |
| 2 | `PermissionChecker` | 权限与工具可用性 | `BLOCKED_PERMISSION_REVOKED` |
| 3 | `ConfigFingerprintChecker` | Agent 与模型配置 | `BLOCKED_CONFIG_CHANGED`（无指纹时 `SKIPPED`） |
| 4 | `WorkspaceChecker` | 任务工作区 | `BLOCKED_WORKSPACE_MISSING` |
| 5 | `SubtaskChecker` | 子任务状态 | `BLOCKED_SUBTASK_UNFINISHED` |
| 6 | `TodoStateChecker` | 待办状态 | `BLOCKED_TODO_STATE_MISSING` |
| 7 | `ToolActionChecker` | 工具动作与结果 | `BLOCKED_AMBIGUOUS_WRITE` / `AMBIGUOUS_NOTIFY` / `AMBIGUOUS_COMMAND` / `UNKNOWN_EFFECT` / `WORKTREE_CHANGED` |

### 3.2 core：既有类接入点

| 文件 | 改动 |
| --- | --- |
| `ConfigFingerprint`（新增） | 规范化配置指纹：固定顺序 + 长度前缀 + 排序集合 → SHA-256；主提示词只留摘要 |
| `VerifyingResumePreflight`（新增） | 实现 057 的 `ResumePreflight`，把 `ResumeVerdict` 翻译成既有 `Decision`；无核对器时 `RESUME_UNAVAILABLE` |
| `CheckpointPayload` | `+configFingerprint`、`schemaVersion` 1 → 2、保留 14 参兼容构造 |
| `CheckpointPayloadCodec` | `normalize` 透传指纹 |
| `RunCheckpointCollector` | `collect(..., configFingerprint)` 重载；`toolAction` 改用 `ToolActionSideEffect.of(name, attributes)` |
| `RunCheckpointService` | `writeSnapshot` 从 `ProfileContext` 取当前 Profile 计算指纹 |
| `ResumePreflight` | `Decision` 增加可空 `verdict`（四参构造保持兼容）+ `pass/blocked(verdict)` 工厂 |
| `RunResumePlanner` | `Planned` 增加可空 `verdict`（六参构造保持兼容）+ `unconfirmedToolCallIds()` |
| `ToolActionSideEffect` | 新增 `of(toolName, attributes)`：先按名识别 `shell` / `notify`，再回落属性；`fromAttributes` 委托且注明核对必须用新方法 |
| `PromptBuilder` | `RESUME_INTERRUPTED_NOTICE`（固定短语）+ `resumedPairing(...)`：只改模型可见副本 |
| `RunContext` | `resumeNoticeToolCallIds`（一次性、运行作用域、不落库，与 051 `selectedSkills` 同范式） |
| `DefaultSingleRunService` | `drive(...)` 增加 `resumeNoticeIds`；恢复路径传核对结论，普通路径传空集；`execute` 拆出 `prepare` |
| `AgentService` | `resumeFromCheckpoint(session, runId, noticeIds)`；旧 2 参重载委托空集 |

### 3.3 boot

- `SandboxResumeTargetGuard`（新增）：用真实 `Sandbox.enforce` 作答，只读；沙箱为 null 时放行（无白名单即无可收紧规则）。
- `CheckpointConfiguration.resumePreflight`：优先使用上层 `ResumeVerifier`；否则在**全部**九个读取口齐备时组装 `DefaultResumeVerifier.standard(...)`，
  缺一个整体回落 `DefaultResumePreflight`。

### 3.4 web

- `ResumeVerificationView`（新增）：`runId / sessionId / profileName / resumable / passed / reasonCode / explanation / impactScope / remediation /
  pendingVerificationCount / checks / verifiedToolCalls / unconfirmedToolCalls` + 嵌套 `CheckView`。
- `RunApiController`：`GET /api/v1/runs/{runId}/resume-verification`，复用 `AccessAuthorizer.requireRunAccess(READ)`；无快照按 057 默认校验结论返回 200 而不是 404。

### 3.5 测试（新增 6 个类，共 43 项）

| 测试 | 数量 | 覆盖 |
| --- | --- | --- |
| `ResumeVerificationTest` | 21 | 四类拦截（写入结果丢失有 / 无证据、通知回执丢失、同一提交下手改、权限收回）、对照放行、其余现场检查（会话归属 / 快照不一致 / 配置变化 / 旧快照跳过 / 工作区清理 / 子工单 / 待办）、其余副作用（脚本 / 未知）、短路与 fail-closed |
| `PromptBuilderResumeNoticeTest` | 5 | 同轮两调用只缺第二个、重复恢复不重复、无点名保持 020 降级、未点名不补、固定短语且零执行 |
| `ResumeVerificationIdempotencyTest` | 3 | 重复核对零写入零执行（逐字节比对）、`VerifyingResumePreflight` 翻译、无核对器如实拒绝 |
| `ResumeVerificationApiTest` | 6 | 通过投影、拦截投影（HTTP 200）、重复调用只读、未装核对器、核对器异常 fail-closed、401 / 403 / 404 |
| `RunResumePlannerVerificationTest` | 3 | 拦截 → `Rejected`（原因码 + 影响范围 + 核对方法）、通过 → 计划携带缺结果标识、无核对器行为不变 |
| `ConfigFingerprintTest` | 5 | 稳定性、行为字段敏感性、null Profile、快照带指纹、无上下文留空 |

既有测试适配：`DefaultSingleRunServiceResumeTest` 的 `resumeFromCheckpoint` 桩改为 3 参（行为不变，4 项仍全绿）。

---

## 4. 构建与测试

```
mvn -q -B spotless:apply
mvn -B verify -Dowasp.skip=true     → BUILD SUCCESS（10 模块全 SUCCESS）
```

测试数（读 `*/target/surefire-reports/TEST-*.xml` 与 `*/target/failsafe-reports/TEST-*.xml` 的 `tests` 属性累计，
**未使用 `.txt` 摘要**——嵌套类会被它少算）：

| 套件 | 数量 | 失败 | 错误 | 跳过 |
| --- | --- | --- | --- | --- |
| Surefire（全 10 模块） | **2212** | 0 | 0 | 1（`ArtifactRetentionPostgresIT`，需外部 PG，既有） |
| Failsafe | 8 | 0 | 0 | 0 |

按模块（Surefire）：core 912、tool 423、web 292、storage 193、boot 122、memory 83、provider 69、cli 62、channel-cli 56。

**基线对照**（同一台机器在 `spec-058-baseline` 工作区对 `56eb369` 实跑 `mvn -B test`，读同一套 `TEST-*.xml`）：
基线 **2169 Surefire**（1 项失败，见 §6-D2；1 项跳过）。本 feature 新增 **43 项**（2212 − 2169），全部通过。
基线 Failsafe 在 `test` 阶段不执行，故只对照 Surefire。

---

## 5. 「以代码为准」的差异（相对 spec / tasks / 派单文字）

- **只读端点注入 `ResumePreflight` 而不是 `ResumeVerifier`**：派单写的是「核对端点复用 018 `AccessAuthorizer`」，未指定依赖。实现最初注入
  `ResumeVerifier`，结果所有 boot `@SpringBootTest` 上下文因该 bean 只在依赖齐备时才存在而启动失败。改为注入**总是存在**的
  `ResumePreflight`（`VerifyingResumePreflight` 或 057 的默认实现），端点与恢复入口因此看到**同一份结论**——若各自持有一个核对器，
  界面说「能恢复」而 CLI 拒绝就是更糟的错。`ResumeVerifier` 仍由 `CheckpointConfiguration` 优先取用。
- **没有记录 Git 提交指纹**：派单第 (3) 项提到「工作目录与 Git」。代码里 057 的 `CheckpointPayload` 从未记录 commit hash，057 的
  `DefaultResumePreflight` 也没有；按「代码为准」没有为 058 新加字段，工作区一致性改由
  「`workspaceId` 存在 / `ACTIVE` / 归属一致」+「025 `file_change_records.postVersion` 与现盘逐文件比对」承担，对应
  `BLOCKED_WORKSPACE_MISSING` 与 `BLOCKED_WORKTREE_CHANGED`。**仅比对受保护写入的文件**——未被 025 记录的文件不在核对范围，见 §7-3。
- **配置指纹用自拼规范化串而不是序列化 Profile**：直接对 `toString()` / JSON 求哈希会被字段顺序、集合迭代顺序与空值写法绑架，
  同一份配置重启后得到不同指纹 → 核对变成随机误报。见 `ConfigFingerprint` 类注释。
- **`ToolActionSideEffect.of(...)` 取代 `fromAttributes(...)`**：021 的 `SideEffectClass` 只有四值，内置 `shell` 声明为 `WRITE`，只看属性会把
  「跑了脚本」误记成「改了文件」，恢复时按错误的核对方法去比文件内容。`fromAttributes` 保留（委托 `of(null, ...)`）以不动既有调用方。
- **`DefaultSingleRunService.execute` 拆出 `prepare`**：PMD Alibaba `MethodTooLongRule`（80 行）触发；拆出后 `execute` 只保留
  「准备 → 受理 → 驱动」主线，`Prepared` record 让 `prepare` 只有一个返回形状。行为不变（阶段 A 拒绝仍不产生会话 / 运行 / 审计行）。

---

## 6. 实现期发现并修正的问题

- **D1（Spring 装配失败）`RunApiController` 依赖 `ResumeVerifier` 导致全量上下文起不来**：boot 的 `@SpringBootTest` 报
  `No qualifying bean of type 'ResumeVerifier'`。修复即 §5 第一条；由全量 `verify` 先失败发现，`ResumeVerificationApiTest` 与 boot 上下文共同钉住。
- **D2（既有缺陷，基线同样失败）`WorkOrderContinuationMigrationTest.migratesToV21` 断言过时**：它断言 `flyway_schema_history` 最后一条是 `21`，
  而 057 的 V22 合法地排在后面。在 `spec-058-baseline`（`56eb369`，本 feature 零改动）实跑确认**同样失败**，属既有缺陷而非本 feature 回归。
  修复：改为 `assertThat(versions).contains("21")` 并注释「这条用例要证明的是 V21 在链路上真的跑过，而不是 V21 永远是最高版本」。
- **D3（既有文件，静态分析）`PreflightServiceImpl.RecordingSink.persist` 的 `CRLF_INJECTION_LOGS`**：全量构建中 SpotBugs 曾在该方法上报；
  该方法进入日志模板的两个动态值都已净化（`runId` 走 `safe(...)` 的 `replaceAll("[\r\n]", "_")`，异常摘要走 `sanitizer.sanitizeForLog(...)`），
  属误报。按 AGENTS §5.3 加 `@SuppressFBWarnings` 并写明「为何是误报 + 撤销条件」，**未改任何行为**。注意：单独跑
  `mvn -pl sableos-core spotbugs:check` 在基线上报告 0 bug，说明该告警不可稳定复现；注解在两种情况下都安全。
- **D4 待核对数曾把只读调用算进去**：`pendingVerificationCount` 最初取 `missing.size()`，纯只读中断因此显示「1 项待核对」。
  改为只统计 `sideEffect != NONE` 的缺结果调用——只读调用恢复后重读即可，不需要人来核对。由 `#readOnlyGetsNoticeAndMayReRead` 发现。
- **D5 快照与会话来自不同上下文时误判**：`snapshotSessionMismatch` 最初拿到 `Pass`，原因是夹具用另一份上下文的现场去核对。
  改为 `factsWithContext(ResumeContext)` 让事实与上下文同源，测试才真正测到「快照的 sessionId 与运行记录不一致」。
- **D6 权限夹具过窄导致原因码错位**：测试 Profile 只声明 `read_file, write_file`，通知 / 脚本 / 未知副作用的用例全部先被
  `BLOCKED_PERMISSION_REVOKED` 拦下，测不到目标原因码。夹具补齐 `shell, notify, mcp_tool` 后各用例才命中预期分支。
- **D7 PMD `MethodTooLongRule` 二次触发**：`RunApiController.toResumeVerificationView` 超长，拆成 `decide` / `failure` / `checksOf` / `view`。

---

## 7. 已知遗留（明确不在本次范围）

1. **不自动修复现场**：核对只给结论与核对方法，不替你回滚文件、不重发通知、不改配置。恢复被拦下后如何处理由用户决定。
2. **Web 侧不发起恢复**：本 feature 只提供只读核对端点；`POST` 恢复入口仍是 CLI `--resume`。前端零改动（`static/admin/**` 与 `frontend/` 未碰）。
3. **文件级核对只覆盖 025 记录过的写入**：`ToolActionChecker` 用 `file_change_records.postVersion` 比对；未被 025 记录的写入（例如非受保护路径）
   在「结果未知」时按 `BLOCKED_AMBIGUOUS_WRITE` 拦下，在「已确认」时无从比对而放行（不重放即可）。这是有意的：宁可少判，不伪造证据。
4. **配置指纹只覆盖 `Profile` 可见字段**：`AGENT.md` 正文经摘要进入指纹，但其引用的 `BOOTSTRAP.md` / Skill 包内容不在其中；
   技能包变更不会被判为 `BLOCKED_CONFIG_CHANGED`。
5. **子任务不自动恢复**：与 057 一致，恢复只针对被中断的那个运行。
6. **`AGENTS.md` §10 与 `docs/reports/` 的勾选**：按任务约定由协调者统一更新，本分支未改。
