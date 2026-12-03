# Quickstart & Verification Guide: Web 提问与审批（022-web-interaction-approval）

> 本文为 `022-web-interaction-approval` 提供与 `spec.md` 中 **全部 6 项必验用例（`TC-022-01` ~ `TC-022-06`）** 逐一对应的可执行验证步骤、门闩并发与重启恢复夹具说明，以及 Maven / 前端验收命令。所有自动化测试均运行在隔离 `@TempDir` / 测试 SQLite 数据库、可控 `MutableClock` 与受控假 Provider / 假接收器下，不依赖外网。

## 1. 测试前置与环境准备

1. **JDK & 工具链确认**：
   ```powershell
   java -version   # 必须为 JDK 21
   mvn -version
   ```
2. **测试公共夹具约定**：
   - **可控时钟**：注入可变 `Clock`（测试夹具 `MutableClock`），用于零等待推进 10s / 15s / 40s / 90s 模拟时间，避免真实 `Thread.sleep`。
   - **认证主体夹具**（复用 018 `sableos.security.mode=enforced` + 静态 Bearer Token）：
     - `user-a`（`USER`，持有 `token-user-a`，会话归属者 / 提问答复者，无审批角色）；
     - `user-b`（`USER`，持有 `token-user-b`，无关已认证用户，无权访问或答复 `user-a` 的运行）；
     - `approver-1`（`USER` + 角色 `APPROVER`，持有 `token-approver-1`，合法审批者）；
     - 匿名调用方（无 `Authorization` 头，验证 `401`）。
   - **假外部接收器**：本地 `HttpServer` 或可计数的 `NotifyChannelAdapter` 双实例：
     - 接收器 A（`http://127.0.0.1:<portA>/hook-a`，记录 `AtomicInteger countA`）；
     - 接收器 B（`http://127.0.0.1:<portB>/hook-b`，记录 `AtomicInteger countB`）；
     - 两者初始均登记在 `WhitelistSandbox` 的 HTTP 白名单内；通知渠道 `ops` 初始指向接收器 A。

## 2. 六项必验用例逐条验证场景

### TC-022-01 · 结构化提问、停等与继续（FR-001、FR-002、FR-003、SC-001）

- **目标测试类**：`WebInteractionResumeIntegrationTest#tc022_01_structuredQuestionWaitExceeds60sAndResumes` + 浏览器端到端检查。
- **夹具配置**：
  - 准备 `user-a` 的两条会话 `session-1`、`session-2`；
  - 交互等待期限 `default-wait-timeout = 180s`（> 90s），活跃执行预算 `default-timeout = 60s`；
  - 假 Provider 针对 `session-1` 首轮模拟活跃耗时 10s（通过 `MutableClock.advance(10s)`）并返回调用 `ask_user(question="请选择发布范围", options=["staging","production"], allowNote=true)`；第二轮（恢复后）模拟活跃耗时 15s 并返回最终回复 `"已按 production 完成汇总"`。
- **执行步骤**：
  1. `user-a` 调用 `POST /api/v1/sessions/{session-1}/runs/stream`，请求体 `{"content":"生成今日发布汇总","interactive":true}`；
  2. 捕获 SSE `RUN_ACCEPTED(runId)` 与 `RUN_WAITING(requestId)`，确认流式响应及后台工作线程已退出/释放；
  3. 调用 `MutableClock.advance(Duration.ofSeconds(90))`（墙钟跨越 60s，仍在 180s 等待期内）；
  4. **等待期并行验证**：
     - `user-a` 调用 `GET /api/v1/sessions/{session-1}` → 断言 `200 OK` 可读历史；
     - `user-a` 向 `session-1` 发起新流式运行 `POST /api/v1/sessions/{session-1}/runs/stream` → 断言 `409 Conflict`（5 字段信封）；
     - `user-a` 向 `session-2` 发送消息/运行 → 断言正常完成 `COMPLETED`（证明条纹会话写入锁已释放）；
     - `user-b` 尝试向 `requestId` 提交答复 → 断言 `403 Forbidden`；
  5. `user-a` 调用 `POST /api/v1/interactions/{requestId}/respond`（`decision: "ANSWER", selectedOption: "production", note: "含灰度"`）→ 断言 `200 OK`, `idempotentReplay = false`；
  6. `user-a` 再次发送完全相同的答复 → 断言 `200 OK`, `idempotentReplay = true`；
  7. `user-a` 提交不同答案（`selectedOption: "staging"`）→ 断言 `409 Conflict`；
  8. 轮询/消费原 `runId` 至终态。
- **通过判据**：
  - 原 `runId` 仅恢复一次并进入唯一终态 `COMPLETED`，`activeElapsedMs == 25_000`（10s + 15s，不含 90s 等待）；
  - `session-1` 历史包含完整问答与最终回复，且无多余运行行。

### TC-022-02 · 拒绝、批准及实际目标校验（FR-004、FR-005、FR-006、SC-002）

- **目标测试类**：`ApprovalSecurityAndTargetDriftTest#tc022_02_*`（拆分子用例覆盖全部 5 条子路径）。
- **前置**：渠道 `ops` 指向接收器 A（带敏感 token 参数如 `?token=SECRET_XYZ_999` 测试脱敏）；A、B 均在 HTTP 白名单内。
- **执行步骤与通过判据**：
  1. **未认证与无权提交**：触发 `notify(channel="ops", content="上线通知")` 挂起审批 → 检查 `GET /api/v1/runs/{runId}/interactions` 返回的 `resolvedTarget` 与 `paramsSummary` 不含 `SECRET_XYZ_999`；匿名调用 `respond` → `401`；`user-a`（无审批角色）与 `user-b` 调用 `respond(APPROVE)` → `403`；`countA == 0`。
  2. **正常批准**：`approver-1` 提交 `APPROVE` → 运行恢复并向接收器 A 发送 **1 次**（`countA == 1, countB == 0`），`run_interactions.execution_outcome == CONFIRMED` 且绑定 `execution_tool_invocation_id`。
  3. **显式拒绝**：新运行触发审批，`approver-1` 提交 `DENY(note="暂缓发送")` → `countA == 0`，`tool_invocations` 记 `execution_mode = DENIED`，拒绝反馈给模型后在剩余预算内正常返回说明。
  4. **批准后只换绑渠道目标（A → B，参数不变，B 仍在白名单）**：使用恢复前门闩暂停在 `PRE_EXEC`；`approver-1` 批准针对 A 的请求后，调用 `NotifyChannelStore.save(...)` 将 `ops` 的 URL 改为 B 并推进 `updatedAt`；放行门闩 → 复核门禁检出 `targetVersion` 变化，原审批失效（`invalidation_reason = TARGET_VERSION_CHANGED`，写 `DENIED` 审计）并重新挂起生成指向 B 的新 `PENDING` 请求（或直接拒绝）；断言 **`countA == 0` 且 `countB == 0`**。
  5. **参数篡改与撤销白名单**：模拟恢复快照内参数与 `paramsHash` 不匹配 → 拒绝并 `countA == 0`；在批准后执行前移除接收器 A 的沙箱白名单 → `Sandbox` 预检失败拒绝（`invalidation_reason = SANDBOX_DENIED`），`countA == 0`。

### TC-022-03 · 同一请求上的决定竞争（FR-004、FR-007、SC-002）

- **目标测试类**：`InteractionConcurrencyRaceTest#tc022_03_*`（使用 `CountDownLatch` / `CyclicBarrier` 精准编排竞争顺序）。
- **执行步骤与通过判据**：
  1. **不同决定竞争（`APPROVE` vs `DENY`）**：双线程在 `CyclicBarrier` 同步撞击同一 `requestId` → 仅一条返回 `200 OK`，另一条返回 `409 Conflict`；若 `DENY` 胜出，外部动作执行 **0 次**；若 `APPROVE` 胜出，动作最多执行 **1 次**。
  2. **取消先成立 vs 批准**：门闩控制 `POST /api/v1/runs/{runId}/cancel` 先赢得 CAS → 交互状态 `CANCELLED`、运行终态 `CANCELLED`；随后到达的 `APPROVE` 返回 `409 Conflict`，动作执行 **0 次**。
  3. **到期先成立 vs 批准**：推进 `MutableClock` 越过 `expiresAt`，触发到期清扫或惰性过期先成立 → 交互状态 `EXPIRED`、运行终态 `TIMED_OUT`；到达的 `APPROVE` 返回 `409 Conflict`，动作执行 **0 次**。
  4. **批准先成立且工具已开始 + 相冲决定**：门闩停在外部接收器处理中（已进入 `DISPATCHING`），提交 `DENY` → 返回 `409 Conflict`，不覆盖 `APPROVED`，不触发第二次执行；放行门闩后动作累计执行 **1 次**。
  5. **批准先成立 + 执行前取消（对照）**：门闩停在 `APPROVE` 落库后、`PRE_EXEC` 进入 `DISPATCHING` 之前，调用 `POST /api/v1/runs/{runId}/cancel` → 运行进入 `CANCELLED`，放行门闩后恢复线程在门禁 1 立即中止（`invalidation_reason = CANCELLED_BEFORE_EXECUTION`），动作执行 **0 次**。

### TC-022-04 · 超预算及无人值守回归（FR-001、FR-003、FR-007、SC-001）

- **目标测试类**：`ActiveBudgetAndUnattendedRegressionTest#tc022_04_*`。
- **执行步骤与通过判据**：
  1. **累计活跃超预算**：交互运行活跃阶段 1 推进 `MutableClock` 40s 后挂起提问 → 等待阶段推进 50s（不计入活跃预算）→ 答复恢复 → 活跃阶段 2 推进超过剩余 20s（如 21s）→ 运行以 `TIMED_OUT(ACTIVE_BUDGET_EXCEEDED)` 结束，不重置 60s 预算。
  2. **旧同步 HTTP 入口**：调用 `POST /api/v1/sessions/{id}/messages` 触发 `ask_user` 或需审批动作 → 立即返回不支持/拒绝结果，保持 5 字段信封与 60s/`504` 契约，数据库 `run_interactions` 行数为 **0**。
  3. **定时任务（无人值守）入口**：通过 `AgentScheduler` 触发执行 `ask_user` 或需审批动作 → 明确快速失败/拒绝，数据库 `run_interactions` 行数为 **0**。
  4. **CLI 控制台问答回归**：通过 `CliChannel` + 注入 `ConsoleUserInteraction` 脚本化输入触发 `ask_user` → 终端正常输出问题、读取回答并完成任务。

### TC-022-05 · 旧入口与同会话等待（FR-001、FR-002、SC-001）

- **目标测试类**：`CrossEntrySessionBusyIntegrationTest#tc022_05_*`。
- **前置**：准备普通 Web 会话 `s-web`、管理台固定会话 `s-admin`、另一独立会话 `s-other`，让 `s-web` 与 `s-admin` 分别进入 `WAITING_INPUT`。
- **执行步骤与通过判据**：
  1. 对 `s-web` 调用旧同步 `POST /api/v1/sessions/{s-web}/messages` → `HTTP 409`，5 字段 `ApiResponse`；查询 `runs` 与 `sessions` 确认**未新增运行行、未追加消息**。
  2. 对 `s-admin` 调用固定会话同步 `POST /api/v1/agents/{name}/session/messages` 与流式 `POST /api/v1/agents/{name}/session/runs/stream` → 均返回 `HTTP 409`，5 字段 `ApiResponse`，零新增运行/消息。
  3. 使用 `CliChannel` 以 `--session s-web` 打开该会话并输入一条用户消息 → 输出明确忙碌提示（含 `runId`/`requestId`），**保持 REPL 交互循环**（随后输入 `/quit` 正常退出），零新增运行/消息。
  4. 调用 `GET /api/v1/sessions/{s-web}`、`GET /api/v1/agents/{name}/session` → `200 OK` 正常读历史；向 `s-other` 发消息 → 正常执行完成。

### TC-022-06 · 等待重启及未知执行结果（FR-002、FR-004、FR-007、SC-002）

- **目标测试类**：`InteractionRestartRecoveryIntegrationTest#tc022_06_*`（使用真实持久化 SQLite 文件，销毁并重建运行时/Spring 上下文模拟进程重启）。
- **执行步骤与通过判据**：
  1. **第一组（重启 + 017 软归档 + 合法恢复与重复答复）**：
     - 创建交互运行进入 `WAITING_INPUT`（未过期）；
     - 重启运行时上下文，验证 `InteractionStartupReconciler` 保留 `WAITING_INPUT` 与 `PENDING`；
     - 调用 `DELETE /api/v1/sessions/{id}` 对该会话软归档（验证归档不取消等待）；
     - 在有效期内由合法主体提交答复 → `200 OK` 恢复原 `runId` 完成；重复提交相同答复 → `200 OK(idempotentReplay=true)`，仅恢复执行一次，会话保持 `archived` 状态不变，审计归属原 `runId`。
  2. **第二组（批准动作已达接收器但结果未落库即崩溃重启）**：
     - 通过钩子/门闩让已批准的 `notify` 落盘 `execution_phase = DISPATCHING, execution_outcome = UNKNOWN` 并成功发往假接收器 A（`countA == 1`）后，在写入 `tool_invocations` 与 `CONFIRMED` 前模拟崩溃中断（不执行后续落库）；
     - 重启运行时上下文，触发 `InteractionStartupReconciler`：
       - 无可核验证据场景：运行收敛为 `FAILED(EXTERNAL_ACTION_OUTCOME_UNKNOWN)`，`run_interactions.execution_outcome == UNKNOWN`、`execution_phase == RECONCILED_UNKNOWN`；
       - 可核验证据场景（注入返回已确认回执的 `ActionReconciliationProbe`）：对账为 `CONFIRMED` 不重放；
     - 断言假接收器 A 累计接收次数严格为 **`1`**（绝不二次执行），且所有交互、运行与对账审计均归属原 `runId`。

## 3. 构建、质量门禁与前端验证命令

```powershell
# 1. 代码格式化（修改 Java 后必跑）
mvn spotless:apply

# 2. 运行本特性定向单元与并发测试（示例命令，实施阶段按实际测试类名执行）
mvn -B test -pl sableos-core,sableos-tool,sableos-storage,sableos-web,sableos-channel-cli,sableos-boot `
  -Dtest="*Interaction*,*Approval*,*SessionBusy*,ToolSandboxWiringTest,ArchitectureTest"

# 3. 运行含真实 SQLite 重启恢复与跨入口联调的 integration 用例
mvn -B verify -DexcludedGroups= -Dgroups=integration -Dtest="*Interaction*IntegrationTest,*SessionBusy*IntegrationTest"

# 4. 全量质量门禁（Spotless + P3C PMD + Checkstyle + SpotBugs + 全部单测 + 017/018/021 跨功能回归）
mvn -B clean verify

# 5. 管理台前端类型检查与构建（产出至 sableos-web/src/main/resources/static/admin/）
Push-Location D:\idea\sableos\sableos-web\src\main\frontend
npm ci
npm run build
Pop-Location
```

## 4. H2 跨功能回归与 H4 不变量自检清单

- **017 回归**：`SessionManager` 明确 `sessionId`、软归档保留行且可读、归档不破坏既有等待运行。
- **018 回归**：流式非交互默认兼容、唯一终态（单条 `RUN_TERMINAL`）、旧同步 60s/`504` 与 5 字段信封、`401`/`403` 认证授权。
- **021 回归**：工具执行前实时授权交集校验（Profile ∩ RunGrant ∩ Registry）、拒绝写 `tool_invocations(execution_mode=DENIED)`。
- **既有 CLI 回归**：`sableos chat` 的 `ConsoleUserInteraction` 终端问答正常工作。
- **全局不变量（H4）**：`ArchitectureTest` 绿灯、`ToolSandboxWiringTest` 绿灯、零 `synchronized` 包裹阻塞调用、全容器唯一 `TaskDecorator`、等待期释放虚拟线程与条纹会话锁、批准不放宽沙箱。
