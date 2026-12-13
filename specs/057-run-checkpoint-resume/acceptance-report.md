# 验收报告 — 普通任务的断点续执行（057）

**Feature**: `057-run-checkpoint-resume`

**状态**: 已实现并通过全量构建

**分支 / 基线**: `wychmod/spec-057`（工作区基线 `9f7d560`）

**范围**: `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.12 第一条（含子项「取消任务时保存最后一份完整快照」）。
第二条「恢复前核对现场」与子项「恢复时给缺失工具结果的调用补上中断说明」**不在本 feature 内**——057 只定义 `ResumePreflight` SPI
并实现默认「全部通过」策略，供 058 替换。

---

## 1. 结论

| 验收判据 | 结果 | 证据 |
| --- | --- | --- |
| 「读 → 改 → 跑测试」中断后恢复：写入只发生一次 | ✅ | `ResumeWriteExactlyOnceTest`（`writeExecutions == 1`，重放请求被 `[SKIPPED:ALREADY_CONFIRMED]` 拦下且审计为 `NOT_EXECUTED`） |
| 预算不重置 | ✅ | `RunResumePlannerTest#planCarriesSnapshotBudget`、`DefaultSingleRunServiceResumeTest#resumeAcceptsNewRunWithInheritedBudget`（新运行 `timeout == 快照剩余预算`）、`#expiredDeadlineYieldsNoBudget` |
| 取消后最后一份快照 `COMPLETE / CANCELLED`，在外副作用标 `UNKNOWN` | ✅ | `RunCheckpointCancelTest#cancelKeepsConfirmedAndMarksInFlightUnknown` |
| 旧 `RUNNING` 快照不得覆盖最终快照 | ✅ | 存储层条件写入 `RunCheckpointMigrationAndStoreIT#runningAfterCompleteIsRejected` + 服务层同断言 |
| 「任务已取消」与「进度是否保存」分两路 | ✅ | `CancelOutcome.progressSaved`（`true` / `false` / `null` 三态），取消测试覆盖 `true` 与 `false` |
| 普通「继续」不触发恢复、已完成任务不自动重跑 | ✅ | `DefaultSingleRunServiceResumeTest#plainContinueNeverEntersResumePath`；`RunResumePlannerTest#completedRunIsRejected` |
| V22 双轨迁移在真 SQLite + 真 Flyway 上从零执行成功，PG 脚本静态核对 | ✅ | `RunCheckpointMigrationAndStoreIT`（6 项，含 `dualTrackMigrationsMatch`） |
| 零新增依赖 / 未改 `AGENTS.md` / `docs/reports/` / `static/admin/**` / `frontend/` | ✅ | `git status` 仅含本 feature 的 Java / SQL / spec 产物 |
| `mvn -q -B verify -Dowasp.skip=true` 全绿 | ✅ | 见 §4 |

---

## 2. 四件产物

| 文件 | 内容 |
| --- | --- |
| `specs/057-run-checkpoint-resume/spec.md` | 3 个用户故事（P1/P2/P3）、FR-001 ~ FR-018、边界情况、SC-001 ~ SC-006、8 条澄清（C-1 ~ C-8） |
| `specs/057-run-checkpoint-resume/plan.md` | 宪法检查（全 ✅）、`run_checkpoints` 数据模型、载荷形状、恢复重放策略、复杂度跟踪（空） |
| `specs/057-run-checkpoint-resume/tasks.md` | T001 ~ T036，6 个阶段，全部勾选 |
| `specs/057-run-checkpoint-resume/acceptance-report.md` | 本文件 |
| （附）`specs/057-run-checkpoint-resume/research.md` | R-1 ~ R-11：写入点定位、异步隔离、版本与 COMPLETE、不重建 ReAct、恢复提示、预算、对账、只读端点、载荷体积、测试策略、零依赖 |

---

## 3. 交付物清单

### 3.1 数据模型（V22 双轨）

- `sableos-storage/src/main/resources/db/migration/sqlite/V22__run_checkpoints.sql`
- `sableos-storage/src/main/resources/db/migration/postgresql/V22__run_checkpoints.sql`

`run_checkpoints`：`checkpoint_id` PK、`run_id`、`session_id`、`version`、`kind`、`status`、`terminal_phase`、`payload_json`、
`created_at`；唯一索引 `(run_id, version)`；查询索引 `(session_id, created_at DESC)` / `(run_id, version DESC)` /
`(run_id, created_at DESC)`。**V22 归本 feature，未占用 V21（属 054）。**

### 3.2 core（`com.sableos.core.checkpoint`）

枚举与值对象：`CheckpointKind`、`CheckpointStatus`、`CheckpointTerminalPhase`、`ToolActionSideEffect`、`ToolActionOutcome`、
`ToolActionState`、`CheckpointPayload`、`RunCheckpoint`、`ResumableRun`、`ResumeState`。

端口与实现：`RunCheckpointStore`（端口）、`RunCheckpointService`（写入编排）、`RunCheckpointCollector`（采集与脱敏）、
`CheckpointPayloadCodec`（载荷编解码）、`SessionHistoryCodec`（历史尾部副本）、`CheckpointIds`（标识）。

恢复：`ResumePreflight`（SPI）、`ResumeContext`、`DefaultResumePreflight`（057 占位）、`RunResumePlanner`（只读规划）。

### 3.3 既有类的接入点

| 文件 | 改动 |
| --- | --- |
| `RunCoordinator` | `installCheckpointService` / `bindCheckpointSession`；`activate()` 写 `TASK_START`；`cancel()` 写 `CANCEL` 并回传 `progressSaved`；`finish()` / 新增 `finishDetached()` 写 `TERMINAL`（取消路径不重复写）。`CancelOutcome` 扩为 4 字段并保留 3 字段兼容构造器 |
| `ToolExecutor` | 15 参构造器（旧构造委托）；`replayGuardResult`（重放拦截 + `PRE_TOOL`），`finishExecuted` 写 `POST_TOOL_RESULT` |
| `ReActLoop` | 新增 `resumeFromHistory(Session, Profile)`，**不追加用户消息** |
| `AgentService` | 新增 `resumeFromCheckpoint`；`processChecked` 补 `bindCheckpointSession` |
| `DefaultSingleRunService` | `installResumePlanner` / `installCheckpointService`；`executeResume`；新增 `inheritProgress` 与 `recordResumeHandoff`；`drive()` 按 `request.resume()` 分支 |
| `SingleRunRequest` / `SingleRunError` | `resume` / `resumeRunId`（含兼容构造器与 `resumeOf` 工厂）；新增 `RESUME_UNAVAILABLE` / `RESUME_BLOCKED` / `RUN_NOT_FOUND` / `RESUME_NO_USER_MESSAGE` |
| `JpaRunStore` | `reconcileOrphanedRuns` 按最新快照标 `RECOVERABLE=UNKNOWN`（读不到或未装配时保持原语义） |

### 3.4 storage

`RunCheckpointEntity`（实现 `Persistable`，见 §6-D1）、`RunCheckpointRepository`、`JpaRunCheckpointStore`。

### 3.5 web

`RunCheckpointView`、`ResumableRunView`；`RunApiController` 新增
`GET /api/v1/runs/{runId}/checkpoints/latest` 与 `GET /api/v1/sessions/{sessionId}/resumable-runs`
（`AccessAuthorizer` 同口径：401 / 403 / 404）。

### 3.6 cli

`RunCommand` 新增 `--resume <runId>`，阶段 A 校验：与 `--message` / `--stdin` / `--session` 互斥；`--resume` 时 `--agent` 可省略
（Agent 名只能取自原运行记录）。`toRequest(...)` 统一构造请求。

### 3.7 boot

`sableos-boot/.../checkpoint/CheckpointConfiguration.java`：`runCheckpointStore`、`checkpointExecutor`（独立虚拟线程执行器）、
`runCheckpointService`、`resumePreflight`（`@ConditionalOnMissingBean`，供 058 覆盖）、`runResumePlanner`、
`checkpointInstaller`（`SmartInitializingSingleton` 里 `installCheckpointService`，避免协调器 ↔ 快照服务构造期互引）。
`RunConfiguration` / `ReactConfiguration` / `AgentConfiguration` 用 `ObjectProvider` 可选注入，缺失时行为与 043 / 033 逐项一致。

---

## 4. 构建与测试

```
mvn -q -B spotless:apply
mvn -q -B verify -Dowasp.skip=true     → BUILD SUCCESS（10 模块全 SUCCESS）
```

测试数（读 `*/target/surefire-reports/TEST-*.xml` 与 `*/target/failsafe-reports/TEST-*.xml` 的 `tests` 属性累计，
**未使用 `.txt` 摘要**——嵌套类会被它少算）：

| 套件 | 数量 | 失败 | 跳过 |
| --- | --- | --- | --- |
| Surefire（全 10 模块） | **1970** | 0 | 1（`ArtifactRetentionPostgresIT`，需外部 PG，既有） |
| Failsafe | 8 | 0 | 0 |

基线对照：任务书写的是「≥ 1901」。本分支实际基线为 **1916 Surefire + 8 Failsafe**（052 已合入，任务书的 1901 略旧）。
本 feature 新增 **54 项**（1970 − 1916），全部通过；**真实验收下限应为 1916**，见 §6-D5。

### 新增测试

| 测试 | 覆盖 |
| --- | --- |
| `RunCheckpointServiceTest`（9） | 写入时机、版本推进、`COMPLETE` 后拒绝 `RUNNING`、重复收尾保结论、载荷不落原文、未装配静默、`markResumed` 封口、按会话去重 |
| `SessionHistoryCodecTest`（6） | 尾部副本脱敏（密钥替换、配对标识保留）、整组截断、按位置合并（覆盖 / 补缺失 / 空存储）、垃圾输入容错 |
| `RunResumePlannerTest`（7） | 预算继承、终态拒绝、无快照拒绝、运行不存在、截止过期不补足、历史尾部并入 |
| `RunCheckpointCancelTest`（3） | 取消保留已确认 / 在途标 `UNKNOWN` / 版本有序 / 迟到快照被拒 / `progressSaved` 三态 |
| `ResumeWriteExactlyOnceTest`（2） | 验收场景「读 → 改 → 跑测试」写入恰好一次；在外副作用标 `UNKNOWN` |
| `DefaultSingleRunServiceResumeTest`（4） | 未装编排器拒绝、规划被拒不产生运行、新 runId + 预算继承 + `resumeFromCheckpoint`、普通「继续」不走恢复 |
| `RunCheckpointMigrationAndStoreIT`（6，integration） | V22 建表 / 唯一索引、版本冲突、`COMPLETE` 后拒绝 `RUNNING`、单一 `COMPLETE`、按会话去重、双轨脚本核对 |
| `JpaRunStoreReconcileTest`（4） | 对账标 `RECOVERABLE=UNKNOWN`、`COMPLETE` 保持原语义、读失败回落、未装配回落 |
| `RunCheckpointApiTest`（7） | 投影字段、无快照 404、运行 / 会话 404、401、列表排序与状态、未装配退化 |
| `RunCommandResumeTest`（6） | 免 `--agent`、三项互斥、空 `--resume`、请求不带消息、无快照退出码 2 |

（`integration` 标签默认被 `excludedGroups` 排除，手动跑：
`mvn -B -pl sableos-storage -am test -Dtest=RunCheckpointMigrationAndStoreIT -DexcludedGroups= -Dgroups=integration`。）

---

## 5. 「以代码为准」的差异（相对 spec / tasks 的文字）

- **T009 的入口名**：tasks 写 `taskStarted / preTool / postToolResult / terminal / cancelled`，实现收敛为
  `taskStarted / preTool / postToolResult / finish(kind, phase)`。理由：`TERMINAL` 与 `CANCEL` 只有 `kind` / `phase` 不同，两个方法会
  立刻退化成同一段代码，而 `finish` 天然带「是否确认落库」的返回值，正是取消提示要的。
- **T010 的 `accept(request, explicitRunId, remainingBudgetMs)` 重载**：改为不扩 `accept` 签名。预算本来就由 `RunCoordinator.Request.timeout`
  表达，再加一个参数会让「超时」出现两个来源；恢复剩余预算经 `RunCoordinator.Request.timeout` 传入即可（测试已钉住）。
- **T013 / T014 的分工**：`ResumePreflight` 的调用点落在 `RunResumePlanner`（只读规划）而不是 `AgentService.resumeFromCheckpoint`。
  理由：拒绝必须在「受理运行之前」发生，否则被拒的恢复会留下一条 RUNNING 运行行；规划阶段是最靠前且可单独测试的位置。
  `AgentService.resumeFromCheckpoint` 保持纯执行语义。
- **T022 子任务停止**：**未新增**取消级联代码。023 的 `DefaultDelegationServiceImpl.registerCascade` 已在父令牌取消时
  级联 `childToken.cancel(...)` 并按工单收口子运行；057 只确认这条既有链路可用，重复实现会形成第二个取消源。
- **T029 的 `ResumeRunService`（core 端口）**：未引入。恢复编排就近放在 `DefaultSingleRunService.executeResume` +
  `RunResumePlanner`（规划 / 执行两段），避免为一次调用新建端口再写一个只被调用一次的适配器。
- **T030 的「CHECKPOINT_RESUMED 诊断行（stderr）」**：未实现。033 的 stdout 契约是「只有答复正文 / 固定 13 字段 JSON」，
  额外诊断行属于新增对外输出；恢复是否发生已由 `runs.entry_point = cli_resume` 与快照链上的 `resumedByRunId` 可查，无需再占用 stderr。
- **T033 的 `RunConfiguration.agentService`**：`AgentService` 引用了既有 `bindCheckpointSession`，没有新增构造参数；恢复编排器与快照服务
  安装在 `singleRunService`（§3.7）。

## 6. 实现期发现并修正的问题

- **D1（严重）`run_checkpoints` 的「追加」会变成「覆盖」**：实体主键由运行时赋值，Spring Data 的 `save()` 对已有 id 的实体走
  `merge`（先查再改），于是 `(run_id, version)` 撞车时不是被唯一索引拒绝，而是**静默改掉已有行**。修复：`RunCheckpointEntity`
  实现 `Persistable`，`isNew()` 恒 `true` 让仓储一律走 `persist`。由 `RunCheckpointMigrationAndStoreIT#versionUniquenessIsEnforced`
  先失败发现。
- **D2 历史尾部副本原本带原文**：`messagesJson` 直接序列化会话消息，用户消息里的 `sk-...` 会原样落库，违反 FR-004。
  修复：`SessionHistoryCodec.encodeTail(messages, maxBytes, sanitizer)` 逐条脱敏（文本 + 工具参数），保留角色 / 工具名 / `toolCallId`。
- **D3 合并策略随之改为按位置对齐**：尾部是脱敏副本、存储侧是原文，内容指纹比对必然失败。改为按
  `payload.messageCount()` 定位：存储侧已覆盖快照时刻就一个字节都不追加，否则只补「未落库的那一段」。
- **D4 恢复后重放拦截失效**：恢复用**新 `runId`** 受理，而拦截按「当前运行」查已确认集合，新集合是空的——已完成的写入会被再执行一次，
  正是验收要防的。修复：`RunCheckpointService.inheritProgress(新, 原)`，由 `executeResume` 在受理后立即调用，并把账本从原运行迁走。
  由 `ResumeWriteExactlyOnceTest` 发现。
- **D5 基线数字**：任务书写 ≥ 1901，分支实际基线 1916（052 已合入）。已按 1916 作为下限，实测 1970。
- **D6 `confirmedResults` 只留最后一条**：过程快照原先每条只带「本次确认」，最新快照因此看不到前面已完成的工作。改为按 run 累计
  （幂等去重 + `MAX_CONFIRMED_RESULTS` 截断），收尾快照带全量。
- **D7 `COMPLETE` 收尾快照里已确认项缺工具名 / 副作用**：账本从 `Set<String>` 改成 `Map<String, ToolActionState>`，恢复后能看清
  「确认的是哪个写文件的调用」。
- **D8 PMD / SpotBugs 门槛**：三处超长方法与一个魔法字符串按既有风格拆出私有方法 / 常量；新代码的 `EI_EXPOSE_REP(2)`、
  `NP_BOOLEAN_RETURN_NULL`、`IMPROPER_UNICODE`、`DM_CONVERT_CASE` 逐条加 `@SuppressFBWarnings` 并写明「为何是误报 + 撤销条件」。
  其中 `RunResumePlanner` 的 `sanitizer` 字段确实未使用，已删除（构造参数保留以不动签名）。

---

## 7. 已知遗留（明确不在 057）

1. **恢复前现场核对**（058）：版本漂移、权限、工作目录、Git 提交等一律未做；`DefaultResumePreflight` 只做「有可恢复快照 + 载荷可解析」。
2. **恢复时给缺失工具结果的调用补中断说明**（058 子项）：057 只把这类调用标 `UNKNOWN` 并列入待核对项。
3. **子任务不自动恢复**：恢复只针对被中断的那个运行；被取消的子运行需另行处理。
4. **前端**：未做任何展示改动（`static/admin/**` 与 `frontend/` 零改动）；两个只读端点已就绪，供后续接入。
5. **载荷体积**：历史尾部上限 256 KiB、已确认结果 20 条；超限会置 `messagesTruncated` / `truncated` 并在待核对项里明示，不静默丢。
6. **`AGENTS.md` §10 与 `docs/reports/` 的勾选**：按任务约定由协调者统一更新，本分支未改。
