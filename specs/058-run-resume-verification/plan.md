# 实现计划 — 恢复前核对现场与结果不明的操作（058-run-resume-verification）

**Branch**: `wychmod/spec-058` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/058-run-resume-verification/spec.md`

## Summary

在 057 的 `ResumePreflight` SPI 上换一个**真实现场核对**：core 新增 `checkpoint/verify` 子包，把「采集事实」与「判定结论」拆开——
`ResumeFactsCollector` 只负责从既有端口取只读事实（运行记录、会话、Profile、运行授权、任务工作区、变更记录、子工单、待办），
`VerificationChecker` 逐个回答一个问题，`DefaultResumeVerifier` 顺序执行并在第一个拦截处短路。既有 057 的全部入口（`RunResumePlanner`、
`DefaultSingleRunService.executeResume`、CLI `--resume`）只认 `ResumePreflight`，因此**签名零改动**。

「结果缺失」的说明走一条**不落库**的路径：核对结论给出「缺结果的调用标识」，它被挂到本次运行的 `RunContext` 上，
`PromptBuilder` 在把历史单元翻译为原生消息时按标识现算——只改模型可见副本，`sessions.messages_json` 与 `tool_invocations.result_json` 一个字节都不动。

配置指纹作为**快照的新字段**（`CheckpointPayload.configFingerprint`，schemaVersion 1 → 2，带 14 参兼容构造器），
写入时由 `RunCheckpointService` 从 `ProfileContext` 取当前 Profile 计算；旧快照读出来是 `null`，核对侧按「无从比较」跳过。

## Technical Context

**Language/Version**: JDK 21（Maven 多模块，Spring Boot 3.5.16）

**Primary Dependencies**: Spring Boot 3.x、Spring Data JPA、Jackson；**零新增依赖**

**Storage**: **不新增迁移**——057 的 `run_checkpoints`（V22，双轨）就是承载表；配置指纹作为 `payload_json` 里的一个新字段，不需要改表结构

**Testing**: JUnit 5 + AssertJ + Mockito（Surefire）；全部用例**无 key、无外网、无真实数据库**

**Target Platform**: 单实例服务端；单二进制 fat JAR

**Project Type**: Maven 多模块单体（core / storage / web / cli / boot / channel-cli / tool / provider / memory）

**Constraints**: 禁止 `synchronized` 包裹阻塞调用；跨线程只用 `RuntimeContextSnapshot`；禁止 `InheritableThreadLocal`；禁止第二个 `TaskDecorator`；
不改 `TraceIds` 抑制；CRLF 净化保持 `replaceAll("[\r\n]", "_")` 字面量；信封 5 字段不动；`ddl-auto` 不改结构

**Scale/Scope**: 单次核对 ≤ 数十项动作、≤ 一次工作区查询、≤ 一次变更记录查询；核对在恢复受理前同步执行，必须**只读且快速**

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 / 约束 | 本 feature 的落点 | 结论 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | 只用 JDK 21 API（record / sealed interface / pattern matching），零新依赖 | ✅ |
| II. 自实现 ReAct | 不碰 `ReActLoop`；中断说明只在 `PromptBuilder` 的既有转换点生效 | ✅ |
| III. Spring AI 只用一半 | 不触碰 Provider 层；不启用自动 tool 执行 | ✅ |
| IV. Provider 显式映射 | 不涉及 | ✅ |
| V. Tool 三档且单模块 | 核对端口在 core；沙箱适配在 boot（`SandboxResumeTargetGuard`），core 不依赖 `sableos-tool` | ✅ |
| VI. 审计 day one 落库 | 核对**不写**任何审计；说明不落库（只影响模型可见副本） | ✅ |
| VII. Sandbox 接口先行 | 目标白名单判定经窄端口 `ResumeTargetGuard` 调用真实 `Sandbox.enforce` | ✅ |
| VIII. 范围收敛 | 只做核对与中断说明；不做自动修复、不做 Web 侧发起恢复 | ✅ |
| IX. 每 story 可演示 | 三个 user story 各有独立可跑用例 | ✅ |
| §5.1 表结构唯一权威 = Flyway 双轨 | **零新增迁移**；指纹在 `payload_json` 内，读侧对未知 / 缺失字段宽容 | ✅ |
| §5.2 禁 `synchronized` 阻塞调用 | 核对无锁、无阻塞 IO 编排（端口调用为既有只读查询） | ✅ |
| §5.2 禁 `InheritableThreadLocal` / 第二个 `TaskDecorator` | 说明标识挂在 `RunContext`（普通 `ThreadLocal`，与 051 `selectedSkills` 同范式） | ✅ |
| §5.2 traceId 用 `TraceIds` | 核对不生成 id | ✅ |
| §5.3 信封 5 字段 | 新端点复用 `ApiResponse`，不增字段 | ✅ |
| §10-C 硬约定（021/022/025/027） | 不重放已确认调用；不伪造工具结果；不绕过沙箱 | ✅ |
| ArchitectureTest：core 不得依赖 tool/web/storage | 核对全在 core；沙箱适配在 boot；web 只消费 core 的端口 | ✅ |

**结论**：无违反项，`Complexity Tracking` 留空。

## Project Structure

### Documentation (this feature)

```text
specs/058-run-resume-verification/
├── spec.md              # 本 feature 的功能规格
├── plan.md              # 本文件
├── tasks.md             # 实施任务
└── acceptance-report.md # 验收报告（实现完成后）
```

### Source Code（本 feature 实际落点）

```text
sableos-core/src/main/java/com/sableos/core/checkpoint/
├── ConfigFingerprint.java              # 规范化配置指纹（新增）
├── VerifyingResumePreflight.java       # ResumePreflight 的真实现（新增）
├── CheckpointPayload.java              # +configFingerprint、schemaVersion 1→2、14 参兼容构造
├── CheckpointPayloadCodec.java         # normalize 透传指纹
├── RunCheckpointCollector.java         # collect(..., configFingerprint) 重载；toolAction 用 of(name, attrs)
├── RunCheckpointService.java           # writeSnapshot 填当前 Profile 指纹
├── ResumePreflight.java                # Decision +verdict、pass/blocked 工厂
├── RunResumePlanner.java               # Planned +verdict、unconfirmedToolCallIds()
└── verify/                             # 核对子包（新增）
    ├── ResumeVerifier.java             # 端口
    ├── ResumeVerdict.java              # 结论（sealed：Pass / Blocked）
    ├── ResumeBlockage.java             # 拦截结论（原因码 / 解释 / 影响范围 / 核对方法）
    ├── ResumeReasonCodes.java          # 稳定原因码
    ├── VerifierCheck.java              # 单项检查明细
    ├── CheckOutcome.java               # 单项判定
    ├── VerificationChecker.java        # 判定单元端口
    ├── VerificationFacts.java          # 现场事实
    ├── ResumeFactsCollector.java       # 事实采集端口
    ├── DefaultResumeFactsCollector.java# 生产采集（各端口可选）
    ├── DefaultResumeVerifier.java      # 顺序执行 + 短路 + fail-closed
    ├── SnapshotIntegrityChecker.java   # 检查 1
    ├── PermissionChecker.java          # 检查 2
    ├── ConfigFingerprintChecker.java   # 检查 3
    ├── WorkspaceChecker.java           # 检查 4
    ├── SubtaskChecker.java             # 检查 5
    ├── TodoStateChecker.java           # 检查 6
    ├── ToolActionChecker.java          # 检查 7（核心）
    ├── ResumeTargetGuard.java          # 沙箱白名单窄端口
    └── MinimizedArgs.java              # 从 048 最小化摘要取目标

sableos-core/src/main/java/com/sableos/core/
├── prompt/PromptBuilder.java           # RESUME_INTERRUPTED_NOTICE + resumedPairing(...)
├── run/RunContext.java                 # resumeNoticeToolCallIds（一次性、不落库）
├── run/DefaultSingleRunService.java    # drive(...) 传 resumeNoticeIds
└── agent/AgentService.java             # resumeFromCheckpoint(session, runId, noticeIds)

sableos-boot/src/main/java/com/sableos/boot/checkpoint/
├── CheckpointConfiguration.java        # resumePreflight 装配真实现；依赖不全回落 057 默认
└── SandboxResumeTargetGuard.java       # Sandbox.enforce 适配（新增）

sableos-web/src/main/java/com/sableos/web/api/
├── RunApiController.java               # GET /api/v1/runs/{runId}/resume-verification
└── dto/ResumeVerificationView.java     # 只读投影（新增）
```

## 设计要点

### 1. 为什么「采集」与「判定」分开

判定单元如果自己去查库，单测就得把六个端口全 mock 一遍，而且每个检查都会重复读同一条运行行。拆成 `ResumeFactsCollector`（读一次、只读）
+ `VerificationChecker`（纯内存）后：检查器可以逐条断言，采集器只需要保证「端口缺席」与「对象不存在」区分开。

**这条区分是硬要求**：轻量装配没有某个端口时，对应检查必须 `SKIPPED` 并写明原因；而端口在、对象查不到（会话被删、工作区被清理）时必须**拦下**。
把两者都写成「null 就跳过」会让「现场被破坏」静默通过。

### 2. 为什么生产装配要求**全部**端口齐备

`CheckpointConfiguration.resumePreflight` 只在能拿到全部读取口时才装配 `VerifyingResumePreflight`；缺一个就整体回落到 057 的 `DefaultResumePreflight`。
原因：半数检查项 `SKIPPED` 却对外声称「核对通过」，比不核对更危险——用户会以为现场已经被确认过。回落是诚实的退化。

### 3. 结果未知的写入怎么判定「已生效」

025 的 `file_change_records` 在工具返回**之前**就落库，且带 `postVersion`（写完之后的 sha256 + 大小）。所以：

- 结果未知 + 有变更记录 + 现盘 `matches(postVersion)` → **已生效**：按已确认处理、恢复时不重放、也不补「结果未确认」；
- 结果未知 + 无记录 / 读不到 / 对不上 → 拦下（对不上按 `BLOCKED_WORKTREE_CHANGED`：文件被改过，不能假设写成功）；
- 已确认 + 有记录 + 现盘对不上 → 拦下（同一提交下手改过）。

「读不到」永远不是「没变」：`ReadVersionProbe` 返回空、探针为 null、路径越界，一律按拦下处理。

### 4. 中断说明为什么不落库

057 的恢复会把快照历史尾部并入会话，但**不落库**（落库发生在运行正常结束）。说明如果写进 `Session`，会污染 `sessions.messages_json`，
而且下一次恢复会再写一遍。改成「结论给标识 → `RunContext` 携带 → `PromptBuilder` 现算」后：

- 幂等：同一标识每次生成同一条消息，不累积；
- 零副作用：只影响发给模型的 `messages`，不碰历史、不碰审计、不触发工具；
- 保守：只有当**所有**缺失标识都被点名、且既有结果可靠时才补，否则保持 020 的兼容降级。

### 5. 配置指纹为什么自己拼串而不是序列化整个 Profile

直接对 `toString()` / JSON 取哈希会被字段顺序、集合迭代顺序、空值写法绑架，同一份配置重启后得到不同指纹 → 核对变成随机误报。
这里只取「换了它就会改变运行行为」的字段（Agent 名与主提示词摘要、provider / model / temperature、工具与渠道清单、发现 / 委派 / 记忆 / 重复失败开关），
按固定顺序 + 长度前缀拼串，集合先排序，再取 SHA-256。格式版本号在串里，将来加字段自然不相等。

## 数据模型

**无新表。** `run_checkpoints.payload_json` 的内容演进：

| 字段 | 057 | 058 |
| --- | --- | --- |
| `schemaVersion` | 1 | **2** |
| `configFingerprint` | —（无此字段） | 64 位小写 hex 或 `null` |

读侧对缺失字段宽容（`FAIL_ON_UNKNOWN_PROPERTIES=false` + 紧凑构造器补默认值），因此 058 读 057 的快照不会失败，只是该项 `SKIPPED`。

## 恢复流程（接入点）

```text
CLI: sableos run --resume <runId>
  └─ DefaultSingleRunService.executeResume
       └─ RunResumePlanner.plan(runId)
            └─ ResumePreflight.check(context)          ← 057 SPI，058 换成 VerifyingResumePreflight
                 └─ DefaultResumeVerifier.verify(context)
                      ├─ ResumeFactsCollector.collect    （只读：run / session / profile / grant / workspace / changes / orders / todos）
                      └─ 7 个 checker（短路）
            ├─ 拦下 → Rejected(reasonCode, detail)      → CLI 非零退出 + stderr 原因
            └─ 通过 → Planned(..., verdict)
       └─ drive(..., plan.unconfirmedToolCallIds(), ...)
            └─ RunContext.resumeNoticeToolCallIds(ids)
                 └─ AgentService.resumeFromCheckpoint(session, runId, ids)
                      └─ ReActLoop.resumeFromHistory
                           └─ PromptBuilder.toChatMessages → resumedPairing(...) → 补说明
```

## 复杂度跟踪

无。没有引入抽象层、缓存、并发原语或新依赖；所有新增类型都有一个明确职责，且都能在不启动 Spring 的情况下单测。
