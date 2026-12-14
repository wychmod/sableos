# Tasks — 恢复前核对现场与结果不明的操作（058-run-resume-verification）

**Status**: 已完成

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-017 拆分。设计取舍见 [plan.md](./plan.md)。
> 三个用户故事共享同一个核对器与同一条「中断说明」链路，因此按 US1（核对）→ US2（说明）→ US3（入口）串行推进；
> 每个阶段都能单独跑：`mvn -B -pl sableos-core test -Dtest='ResumeVerification*'`。

## 1. 开工与基线（H0）

- [x] T001 核对基线：本分支提交 `56eb369`（057 已合入，V22 已存在）；确认 **058 不加迁移**、**零新依赖**、
      `ResumePreflight` 是 057 留给 058 的 SPI（不是另立契约）、`PromptBuilder.toChatMessages` 是唯一的历史转换点。
- [x] T002 记录基线测试数（按 `target/surefire-reports/TEST-*.xml` 的 `tests` 累计 + Failsafe），作为验收下限。

## 2. 核对端口与结论（阻塞后续全部任务）

- [x] T003 [P] `sableos-core/.../checkpoint/verify/ResumeVerdict.java`：`sealed interface` + `Pass`（明细、待核对数、已核实调用、缺结果标识）/
      `Blocked`（原因码、解释、影响范围、核对方法、明细、待核对数）+ `composedDetail()`。
- [x] T004 [P] `ResumeBlockage`（四段固定短语）、`ResumeReasonCodes`（稳定原因码，前三个沿用 057 默认校验）、`VerifierCheck`（`PASS` / `BLOCKED` / `SKIPPED`）。
- [x] T005 [P] `CheckOutcome`（通过 / 跳过 / 拦下 + 已核实调用）、`VerificationChecker`（`name()` + `check(facts)`）、`ResumeVerifier`（端口）。
- [x] T006 `VerificationFacts`：运行记录、会话、Profile、工作区、授权、变更记录、子工单、待办 + **五个「是否装配」标记**（区分「端口缺席」与「现场丢了」）。
- [x] T007 `ResumeFactsCollector`（端口）+ `DefaultResumeFactsCollector`（生产实现：各端口可选，缺失只影响对应标记）。
- [x] T008 `DefaultResumeVerifier`：顺序执行 + 首个拦截短路 + 采集 / 检查异常一律 fail-closed（`BLOCKED_VERIFIER_ERROR`）；
      `standard(...)` 固定七项检查的生产顺序。

## 3. US1 — 七项现场核对（P1，FR-004 ~ FR-011）

- [x] T009 [US1] `SnapshotIntegrityChecker`：快照存在、`runId` / `sessionId` 一贯、可恢复状态、载荷可解析、会话存在且属主与运行一致。
- [x] T010 [US1] `PermissionChecker` + `ResumeTargetGuard` + `MinimizedArgs`：对「结果未知或仍待执行」的调用核对执行权；
      写 / 命令 / HTTP 目标经窄端口查沙箱白名单（从 048 最小化摘要里取 `path` / `executable` + `arguments` / `url`）。
- [x] T011 [US1] `ConfigFingerprint` + `ConfigFingerprintChecker`：只取「换了会改变运行行为」的字段，固定顺序 + 长度前缀 + 排序集合 → SHA-256；
      旧快照无指纹时**跳过**。
- [x] T012 [US1] `WorkspaceChecker`：工作区存在、`ACTIVE`、归属与 `runId` 一致；快照无 `workspaceId` 时无事可做。
- [x] T013 [US1] `SubtaskChecker`：父运行下不得有非终结子工单。
- [x] T014 [US1] `TodoStateChecker`：快照里有未完成待办时，现场必须仍有这些内容（允许被标成完成，不允许整表消失）。
- [x] T015 [US1] `ToolActionChecker`（核心）：结果未知的写入用 025 变更记录的 `postVersion` 与现盘比对——一致即「已生效、不重放」；
      通知 / 脚本 / 未知副作用一律拦下；已确认写入的现盘必须仍等于快照记录（否则 `BLOCKED_WORKTREE_CHANGED`）。
- [x] T016 [US1] `ToolActionSideEffect.of(toolName, attributes)`：先按工具名识别 `shell` / `notify`，再回落属性；`RunCheckpointCollector.toolAction` 改用它。

## 4. US2 — 中断说明（P2，FR-012 ~ FR-014）

- [x] T017 [US2] `CheckpointPayload`：新增 `configFingerprint`、`schemaVersion` 1 → 2、14 参兼容构造；`CheckpointPayloadCodec.normalize` 透传。
- [x] T018 [US2] `RunCheckpointCollector.collect(..., configFingerprint)` 重载；`RunCheckpointService.writeSnapshot` 从 `ProfileContext` 取当前 Profile 计算指纹。
- [x] T019 [US2] `RunContext.resumeNoticeToolCallIds`：一次性、运行作用域内、不落库（与 051 `selectedSkills` 同范式）。
- [x] T020 [US2] `PromptBuilder`：`RESUME_INTERRUPTED_NOTICE` + `resumedPairing(...)` —— 只在「配对不完整且缺失标识全被点名」时补，
      其余保持 020 的兼容降级；只影响本次请求的 `messages`。
- [x] T021 [US2] `AgentService.resumeFromCheckpoint(session, runId, noticeIds)`（旧 2 参重载委托，空集）：
      在打开运行上下文后立即写入标识。
- [x] T022 [US2] `ResumePreflight.Decision` + `verdict`、`pass(...)` / `blocked(...)` 工厂；`RunResumePlanner.Planned` + `verdict`、
      `unconfirmedToolCallIds()`；`DefaultSingleRunService.drive(...)` 增加 `resumeNoticeIds`，恢复路径传核对结论，普通路径传空集。

## 5. US3 — 入口与只读端点（P3，FR-015 ~ FR-017）

- [x] T023 [US3] `VerifyingResumePreflight`：实现 057 的 `ResumePreflight`，把核对结论翻译成既有 `Decision`（签名零改动）；
      没有核对器时如实拒绝 `RESUME_UNAVAILABLE`。
- [x] T024 [US3] `CheckpointConfiguration`：`resumePreflight` 只在**全部**读取口齐备时装配真实现，缺一个整体回落 057 默认校验；
      首先生效上层自定义的 `ResumeVerifier`。`SandboxResumeTargetGuard` 用真实 `Sandbox.enforce` 作答，只读。
- [x] T025 [US3] `ResumeVerificationView` + `RunApiController.GET /api/v1/runs/{runId}/resume-verification`：
      与既有运行端点同口径鉴权；核对器缺席 / 抛异常都 fail-closed；不含载荷原文。
- [x] T026 [US3] CLI 拒绝路径确认：`--resume` 被拦下时经既有 `Rejected` → `RESUME_BLOCKED`（message 含原因码与「影响范围 / 核对方法」），
      退出码 2，且不产生运行行（`RunResumePlannerVerificationTest` 钉住 planner 侧，`RunCommandResumeTest` 钉住 CLI 侧）。

## 6. 测试

- [x] T027 `ResumeVerificationTest`（21）：四类拦截（写入结果丢失有 / 无证据、通知回执丢失、同一提交下手改、权限收回）、
      对照放行（纯只读 + 现场一致）、其余现场检查（会话归属 / 快照不一致 / 配置变化 / 旧快照跳过 / 工作区清理 / 子工单 / 待办）、
      其余副作用（脚本 / 未知）、短路与 fail-closed。
- [x] T028 `PromptBuilderResumeNoticeTest`（5）：同轮两个同名调用只缺第二个、重复恢复不重复、无点名时保持兼容降级、未点名不补、说明为固定短语且不触发执行。
- [x] T029 `ResumeVerificationIdempotencyTest`（3）：多次核对不写快照 / 变更记录、工具零执行（逐字节比对）；
      `VerifyingResumePreflight` 的通过 / 拦截翻译；无核对器如实拒绝。
- [x] T030 `ResumeVerificationApiTest`（6）：通过投影、拦截投影（HTTP 200）、重复调用只读、未装核对器、核对器异常 fail-closed、401 / 404。
- [x] T031 `RunResumePlannerVerificationTest`（3）：拦截 → `Rejected`（原因码 + 影响范围 + 核对方法）、通过 → 计划携带缺结果标识、无核对器时行为不变。
- [x] T032 `ConfigFingerprintTest`（5）：稳定性、对行为字段敏感、null Profile、快照写入带指纹、无上下文时留空。
- [x] T033 既有测试适配：`DefaultSingleRunServiceResumeTest` 改用 3 参 `resumeFromCheckpoint` 桩（行为不变）。

## 7. 收尾

- [x] T034 `mvn -q -B spotless:apply` + `mvn -q -B verify -Dowasp.skip=true` 全绿（PMD 的 `MethodTooLongRule` 由 `execute` 拆分出 `prepare` 修正）。
- [x] T035 写入 `acceptance-report.md`：结论表、交付物清单、测试数（读 `TEST-*.xml`）、「以代码为准」的差异与遗留。
- [x] T036 确认 **零新增 Flyway 迁移**、**零新增依赖**、未改 `AGENTS.md` / `docs/reports/` / `static/admin/**` / `frontend/`。
