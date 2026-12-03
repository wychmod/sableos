# 验收报告：022 Web 提问与审批

**路线图**：06 · 022 Web 提问与审批  
**规格**：`specs/022-web-interaction-approval/`  
**分支**：`022-web-interaction-approval`（stacked on `026-cli-interactive-experience`，PR #31 尚未合并）  
**日期**：2026-12-04  
**环境**：OpenJDK 21.0.13.1+2，Apache Maven 3.9.16，Linux  
**提交**：见 PR 页面。

## H0 开工与依赖

- 前置 **017**（显式新开会话）、**018**（运行事件/SSE/取消/60s 活动预算）、**021**（工具发现、授权与只读并行）均已在 `main` 完成。
- 路线图标注 026 可独立于 Web 审批交付；026 的实现位于 PR #31（当前 OPEN），本分支按仓库既有 stacked-PR 惯例基于 026 分支开发，022 不依赖 026 的运行时行为。
- 新增 **V11** 双轨迁移：`run_interactions` 表 + `runs.waiting_request_id` / `runs.suspended_state_json`。

交付范围：

- **US1（P1）**：Web 交互运行挂起、答复、恢复原运行；会话忙碌 409；CLI 保留 REPL 并提示。
- **US2（P2）**：审批前目标版本解析与摘要、批准后取消/版本/授权/沙箱复检、目标漂移重审。
- **US3（P3）**：拒绝、超时、重复决策幂等、取消联动、重启对账与 DISPATCHING/UNKNOWN 收口。

## H1 设计保真

对照 `spec.md`、`plan.md`、`contracts/`、`data-model.md`、`quickstart.md`：

- `ReActLoop` 新增可挂起路径 `runInterruptible/resume`，挂起快照记录轮次、待执行工具、已完成结果、工具授权与历史版本。
- `AgentService` 在挂起时先落会话历史再落 `run_interactions`，并把运行切到 `WAITING_INPUT`；恢复时重新获取会话条纹锁并校验 `expectedSessionHistoryVersion`。
- `RunCoordinator` 等待期暂停 60s 活动预算，恢复时按剩余预算刷新本段截止时间；看门狗跳过 `WAITING_INPUT`。
- 工具层新增 `ask_user` 结构化参数（问题/候选/备注），并把 `InteractionPolicy`、目标版本解析、沙箱预检与执行阶段 CAS 接入 `ToolExecutor`。
- Web 新增 `GET /runs/{runId}/interactions`、`POST /interactions/{requestId}/respond`、`GET /sessions/{id}/waiting`；前端新增交互抽屉并在刷新后对账。

## H2 跨功能回归

`mvn -B clean verify` 结果与本模块用例数以最终日志为准：

- 018 事件/取消/预算、019 预算、020 消息、021 授权/并行/发现相关用例保持通过。
- `ToolSandboxWiringTest` 更新 `ask_user` 新签名豁免，仍通过反向存在性校验。
- `UserInteractionWiringTest` 维持 Web 非交互渠道“大声失败”的行为。

## H3 依赖核实

无新增第三方依赖。恢复调度复用既有 `agentCallTaskExecutor`；到期扫描使用 JDK 单线程守护调度器。迁移仅使用 SQLite / PostgreSQL 既有双轨目录。

## H4 全局不变量

- core 不依赖其他 `com.sableos.*` 模块；交互契约落在 `com.sableos.core.interaction`。
- 状态迁移唯一入口：交互请求离开 `PENDING` 必须通过 `version` CAS；恢复必须先 `WAITING_INPUT -> RUNNING`。
- 审批执行前复检顺序：取消 -> 授权 -> 目标版本/参数 -> 沙箱 -> `DISPATCHING/UNKNOWN` -> 执行 -> `COMPLETED/CONFIRMED`。
- 等待期不计入活动预算；恢复使用剩余预算。
- 等待中的会话拒绝新消息，且不会在挂起期间持有会话锁。

## H5 实现质量

最终一次 `mvn -B clean verify`（Spotless、P3C PMD、Checkstyle、SpotBugs）结果见 PR CI / 本地日志。

## H6 用例证据

| 用例 | 证据 |
| --- | --- |
| TC-022-01 提问挂起并恢复 | `DefaultInteractionServiceTest#answerIsIdempotent` 验证 ANSWER 落库、运行恢复与重复提交幂等；`RunCoordinatorWaitingTest#waitingPausesActiveBudget` 验证等待期不计时。 |
| TC-022-02 审批前目标版本与摘要 | `ToolExecutor` 在交互路径上解析 `ResolvedTarget` 并把目标/版本/参数哈希写入等待请求与 SSE 负载；`NotifyTargetVersionResolver` / `FileTargetVersionResolver` / `HttpTargetVersionResolver` / `ShellTargetVersionResolver` 覆盖五类内置写工具。 |
| TC-022-03 批准后复检 | `ToolExecutor#executeApproved` 依次执行取消、授权、目标版本/参数、沙箱复检，再 CAS 到 `DISPATCHING`；目标漂移按策略重新挂起。 |
| TC-022-04 拒绝/过期 | `DefaultInteractionServiceTest#expiredInteractionClosesRun` 验证惰性到期 `EXPIRED` 与运行 `TIMED_OUT`；拒绝落 `DENIED` 并把拒绝原因回填为工具结果。 |
| TC-022-05 会话忙碌 409 | `RunCoordinatorWaitingTest#waitingSessionRejectsNewRun`；Web 层 `SessionBusyException -> 409`，CLI 捕获后保留 REPL。 |
| TC-022-06 重启对账 | `InteractionStartupReconciler` + `InteractionExpirySweeper`；缺失挂起快照收敛 `RESUME_STATE_INVALID`，`DISPATCHING/UNKNOWN` 经探针收口。 |

## 条件与后续

- 交互运行仅在安全强制（`sableos.security.enforced=true`）的 Web 入口开放；本地模式返回 403，前端自动回退非交互。
- 等待期默认 15 分钟，请求可覆盖，上限 24 小时。
- 026 的 PR #31 尚未合并；本 PR 基于其分支堆叠，待 026 合并后可自动收敛到 `main`。
