# Quickstart & Verification Guide: 受控子 Agent 委派（023-controlled-agent-delegation）

> 本指南提供与 `spec.md` 中 4 个必验验收用例（`TC-023-01`–`TC-023-04`）严格 1-to-1 映射的自动化与端到端核验步骤、条件能力触发说明，以及全量 Maven 门禁命令。

---

## 1. 环境前置与默认范围说明

- **运行环境**：JDK 21、Maven 3.9+、隔离 `@TempDir` 工作区与独立 SQLite 测试库（自动执行 Flyway `V1`–`V12`，`ddl-auto=none`）。
- **首版默认交付范围**：同业务 Agent 只读同步委派（`depth = 1`）。
- **条件启用能力开关**（在测试夹具或部署配置中按需覆盖，并在 `acceptance-report.md` 写明触发条件与适用结果）：
  - 跨业务 Agent：`sableos.delegation.cross-agent-enabled=true` + 父 `AGENT.md` 配置 `delegation.allowed_targets`；
  - 异步工单：`sableos.delegation.async-enabled=true`；
  - 并行写入：`025-safe-file-changes` 的 `TaskWorkspace` 已装配 + `sableos.delegation.parallel-write-enabled=true`。

---

## 2. 验收用例 1-to-1 验证清单

### TC-023-01 · 两张只读工单及重放（FR-001、FR-002、FR-003、SC-001）

- **前置夹具**：
  - 认证主体 `user-a` 在粘性主会话 `web:user-a:researcher` 中已有 1 轮历史对话（记为 `H0`）；
  - `researcher` Profile 开启 `delegation.enabled: true`，`delegatable_tools: [read_file, grep_search]`；
  - 受控 Mock Provider 驱动同一父运行 `parentRunId`（共享同一 `traceId`）连续调用 `delegate_task` 派发两张只读工单：
    - 工单 T1（`idempotencyKey = "req-t1"`）
    - 工单 T2（`idempotencyKey = "req-t2"`）
    - 随后重放一次 T1（相同 `idempotencyKey = "req-t1"` 与相同请求参数）。
- **执行与断言**：
  1. 查询 `GET /api/v1/runs/{parentRunId}/work-orders`：仅返回 **2** 条工单（T1、T2），重放返回 T1 且 `deduplicated = true`，未产生第 3 个子会话或子运行。
  2. 检查 `sessions` 表：
     - 粘性主会话 `web:user-a:researcher` 身份保持不变，原历史 `H0` 完整保留；新增内容仅含工单引用（`workOrderId` / `childRunId` / `childSessionId`）、状态与脱敏摘要，**不含**子会话原始多轮消息；
     - 存在且仅存在两个独立子会话 `web:user-a:researcher:wo-<T1>` 与 `web:user-a:researcher:wo-<T2>`，均由 `SessionManager.sessionId` 生成且继承 `owner_principal_id = user-a`、`visibility = protected`。
  3. 分别查询 `GET /api/v1/runs/{parentRunId}/audit`、`GET /api/v1/work-orders/{T1}/audit`、`GET /api/v1/work-orders/{T2}/audit`：
     - 父审计仅记录父模型调用与 `delegate_task`；
     - T1 与 T2 各自的 `llm_calls`、`tool_invocations`、`activeDurationMs`、token 用量均按各自真实 `childRunId` 独立对账，**零串账**；
     - 两张子工单的 `runs.parent_run_id` 均精确等于 `parentRunId`。

---

### TC-023-02 · 授权交集与跨 Agent（FR-005、FR-006、SC-002）

- **前置夹具**：
  - 目标 Profile 同时声明只读工具 `read_file`（读 A）与写入工具 `write_file`（写 B）；
  - 父 Profile 自身 `tools` 含 `[read_file, write_file, delegate_task]`（父有直调写 B 权），但 `delegation.delegatable_tools` 仅含 `[read_file]`（父仅获准委派读 A）。
- **场景 A（首版必跑 — 同 Agent 权限交集）**：
  1. 父运行派发工单请求读 A，子运行内 Mock Provider 依次尝试调用 `read_file` 与 `write_file`。
  2. **断言**：
     - `read_file` 通过三方交集与 `sandbox.enforce` 正常执行；
     - `write_file` 被 021 `ToolAuthorizationService` 拦截（`RUN_GRANT_DENIED`），实际写入工具执行计数器恒为 **0**，且 `tool_invocations` 中存在归属 `childRunId` 的 `execution_mode = 'DENIED'` 审计记录；
     - 额外验证：父运行不因 `delegation.delegatable_tools` 获得未在父 `tools` 声明的直调权，也不因父自身 `tools` 含 `write_file` 而自动放行子运行写 B。
- **场景 B（条件适用 — 当交付/开启 `sableos.delegation.cross-agent-enabled=true` 时必跑）**：
  1. 父 `delegation.allowed_targets` 仅授权目标 `analyst`（`allowed_tools: [read_file]`，`allowed_data_fields: [topic]`），未授权目标 `secret-ops`。
  2. 向 `secret-ops` 派发工单 → 立即拒绝（`TARGET_AGENT_NOT_ALLOWED`），子运行创建数为 **0**。
  3. 向 `analyst` 派发工单，入参 `taskData` 携带 `{topic: "Q4", rawSecret: "should-strip"}` → 核对子运行 `task_input_json` 仅包含 `topic`（最小任务数据），不含 `rawSecret` 与父会话历史；核对子运行读写记忆落在 `agents/analyst/MEMORY.md`，与父 Agent 记忆严格隔离；`analyst` 自身多声明的 `write_file` 执行数为 **0**。

---

### TC-023-03 · 配额、预算与取消（FR-004、SC-002）

- **前置夹具**：
  - 配置 `sableos.delegation.max-concurrent-per-parent=1`、`max-work-orders-per-run=2`；
  - 注入可控 `Clock` 与工具同步门闩（`CountDownLatch`），设定父运行剩余活跃预算（如 `15s`）小于某慢工具夹具模拟耗时（如 `25s`）。
- **场景 A（首版必跑 — 并发槽位、超配额、同步共享预算与取消传播）**：
  1. **并发槽位 = 1**：两路并发尝试在同父运行派发工单 → 任意时刻活跃子运行峰值并发 ≤ 1；超额派发（第 3 张不同幂等键工单）被 `QUOTA_EXCEEDED` 拒绝，子运行与工具额外执行数为 **0**。
  2. **同步共享预算不超限**：在父运行剩余活跃预算 `15s` 时派发同步工单并推进可控时钟越过 `15s` → 子运行在预算耗尽点立即触发 `TIMED_OUT`，不继续启动后续步骤，同步预算未叠加放大。
  3. **父取消级联传播**：工单子运行阻塞在门闩上时调用 `POST /api/v1/runs/{parentRunId}/cancel` → 父运行立即停止派发新工单，受控子运行的 `CancellationToken` 被级联触发并收敛至唯一终态 `CANCELLED`，取消后的新模型/工具步骤数为 **0**；重复取消单工单 `POST /api/v1/work-orders/{id}/cancel` 幂等返回 `alreadyTerminal = true`。
  4. **深度 1 硬防线**：子运行内尝试再次调用 `delegate_task` → 被剥离与策略双防线拒绝，嵌套子工单创建数为 **0**。
- **场景 B（条件适用 — 当交付/开启异步或并行写入时必跑）**：
  - 异步模式（`async-enabled=true`）：核对异步工单使用独立 `budgetMs`，父运行先终结后子工单终态仍以子运行记录为准，主会话摘要通过串行锁追加不丢失。
  - 并行写入（025 `TaskWorkspace` 就绪 + `parallel-write-enabled=true`）：并发派发两张写入工单 W1、W2 → 核对各自绑定独立 `workspace_id` 与目录，跨目录访问被 `WhitelistSandbox` 拦截，写入次数为 **0**。

---

### TC-023-04 · 父会话答复子运行（FR-004、FR-007、SC-003）

- **前置夹具**：
  - 可控 `Clock`，父运行交互式 Web 入口（022 已启用，活跃预算 `60s`，等待期限 `120s`），`delegation.allow_interaction: true`；
  - 另准备一条无人值守定时入口（`entryPoint = "scheduler"`）的父运行。
- **场景 A（有人值守同步交互工单）**：
  1. 父运行活跃 `5s` 后派发同步工单；子运行活跃 `10s` 后调用 `ask_user` 提问。
  2. **等待期核对**：`WorkOrder`、子 `RunRecord`、父 `RunRecord` 均进入 `WAITING_INPUT`，`run_interactions` 行绑定真实 `run_id = childRunId`，父会话 SSE / 待处理互动视图展示该问题并标注 `workOrderId` 与 `childRunId`。
  3. 推进可控时钟 `90s`（超过 60 秒墙钟，仍在 120 秒等待期内），验证不会误触发活跃预算超时。
  4. 以**未授权身份**提交答复 → 返回 `403`；以**已授权身份**提交合法答复 → 决定落入 `childRunId` 一次并恢复子运行；立即**重放**同一答复 → 幂等不二次恢复；提交**冲突答复** → 返回 `409`。
  5. 子运行恢复后继续活跃 `15s` 完成，父运行活跃 `2s` 完成。
  6. **预算对账断言**：
     - 累计活跃预算精确计为 `5 + 10 + 15 + 2 = 32s`（同步委派活跃时间仅计一次，90s 等人墙钟未计入，恢复后剩余预算未重置）；
     - 若子运行恢复后故意消耗超过原剩余 `45s` 的活跃时间，则精准触发 `TIMED_OUT`。
- **场景 B（无人值守定时工单）**：
  1. 定时入口触发父运行派发工单，子运行内调用 `ask_user`。
  2. **断言**：子运行立即快速失败，**`run_interactions` 写入条数为 0**，不进入 `WAITING_INPUT`。

---

## 3. Maven 验证与门禁命令

在 `D:\idea\sableos` 根目录执行：

```powershell
# 1. 格式自动修复（提交前必跑）
mvn spotless:apply

# 2. 定向单元测试（按模块快速验证核心契约、双轨迁移、沙箱接线与 Web 鉴权）
mvn -B test -pl sableos-core -Dtest="*Delegation*,*WorkOrder*,*Profile*,*AgentLoader*,*SessionManager*"
mvn -B test -pl sableos-storage -Dtest="*WorkOrder*,*SessionManager*"
mvn -B test -pl sableos-tool -Dtest="ToolSandboxWiringTest,*DelegationTools*"
mvn -B test -pl sableos-web -Dtest="*WorkOrderApiController*"
mvn -B test -pl sableos-boot -Dtest="ArchitectureTest,*Delegation*"

# 3. 全量门禁构建（Spotless + Checkstyle + PMD/P3C + SpotBugs/FindSecBugs + 全量单测）
mvn -B clean verify

# 4. 必验 integration 用例单独实跑（对应 H5 门禁，确保报告实跑数 > 0）
mvn -B verify -DexcludedGroups= -Dgroups=integration -Dtest="*DelegationIntegrationTest"
```

---

## 4. H0–H6 验收留证提醒

- 实现完成后在同目录生成 `acceptance-report.md`，逐条记录 `TC-023-01`–`TC-023-04` 的测试类/方法名、实际命令、实跑通过数、环境信息与 commit SHA；
- 明确列出跨 Agent / 异步工单 / 并行写入三项条件门禁在当前交付版本中的启用状态（默认关闭或已启用）及对应验证结论；
- 核对前序回归（017 粘性会话、018 子 run 终态、021 工具授权、022 等待与答复归属）与 CI 独立 OWASP Dependency-Check 全绿。
