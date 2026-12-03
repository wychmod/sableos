# Quickstart & Verification Guide: 生命周期 Hook（`029-runtime-lifecycle-hooks`）

> 本文档给出 `029-runtime-lifecycle-hooks` 的端到端验证场景（1 对 1 覆盖 `spec.md` 全部 4 个必验验收用例 `TC-029-01`–`TC-029-04`）、管理 API 手工复核命令及 Maven 门禁与跨功能回归命令。默认自动化验证使用隔离工作区、SQLite 测试数据库和受控测试夹具，不依赖真实外部 LLM Key 或生产网络。

---

## 1. 前置环境

```bash
java -version   # 必须为 JDK 21
mvn -v          # Maven 3.9+
```

---

## 2. 自动化验收用例映射（`TC-029-01` – `TC-029-04`）

### 2.1 `TC-029-01` · 前置允许、拒绝与超时（P1 / 状态、权限）

- **追溯**：FR-001、FR-002、SC-001
- **测试类**：`com.sableos.core.hook.PreToolHookPipelineTest`
- **场景构造**：
  - 为一个已获准且可计数的受控工具 `counting_action` 配置两条有序 `PRE_TOOL` 规则：`rule-first`（`priority=10`）与 `rule-second`（`priority=20`），配置硬时限 `timeoutMs=250`；
  - 依次运行 4 组样本：
    1. **允许样本**：`rule-first=ALLOW` + `rule-second=ALLOW`；
    2. **拒绝样本**：`rule-first=ALLOW` + `rule-second=DENY("禁止目标环境")`；
    3. **超时样本**：`rule-first=ALLOW` + `rule-second` 阻塞在门闩上超出 `250ms`；
    4. **缺失/非法决定样本**：`rule-first=ALLOW` + `rule-second` 返回 `null`（或抛出 `RuntimeException`）。
- **通过判据**：
  - 仅样本 1 真实执行 `counting_action`（累计执行计数 = `1`）；样本 2/3/4 实际执行计数均为 `0`；
  - `hook_executions` 中 4 组样本的 `execution_order` 均严格证明先 `rule-first(1)` 后 `rule-second(2)`；
  - 样本 2/3/4 各自落库清晰的状态（`DENIED` / `TIMEOUT` / `INVALID_DECISION`）与可读拒绝原因，且同步写入 `tool_invocations(execution_mode='DENIED')`；
  - 样本 3 在约 `250ms` 内超时中止并返回，不长期挂起。

### 2.2 `TC-029-02` · 审批与执行时复检（P1 / 权限、并发）

- **追溯**：FR-003、SC-001
- **测试类**：`com.sableos.core.hook.PreToolReCheckConcurrencyTest`
- **场景构造**：
  - 使用一个需 022 审批且可计数的受控工具（如绑定 `ops` 渠道的外发计数工具），并配置一个带确定性 `CountDownLatch`（`hookEnteredLatch` / `releaseHookLatch`）的 `PRE_TOOL` Hook；
  - 执行 3 组样本：
    1. **未批准样本**：直接调用该需审批工具；
    2. **批准后撤权样本**：022 审批通过 → 进入 `PRE_TOOL` 并在 `hookEnteredLatch` 暂停 → 另一线程在当前运行的 021 实时 `ToolGrant` 中撤销该工具权限 → 放行 `releaseHookLatch`（Hook 返回 `ALLOW`）；
    3. **批准后目标版本变更样本**：022 审批通过（锁定渠道 `ops` 指向接收器 A 与 `version=v1`）→ 进入 `PRE_TOOL` 并暂停 → 另一线程把 `ops` 渠道目标更新为仍在白名单内的接收器 B（`version=v2`），保持工具入参 `channel="ops"` 不变 → 放行 `releaseHookLatch`（Hook 返回 `ALLOW`）。
- **通过判据**：
  - 样本 1 在步骤 (2) 即被阻断，**零次触发 `PRE_TOOL` Hook**，真实工具计数 = `0`；
  - 样本 2 尽管 `PRE_TOOL` 记录了 `ALLOW`，但在步骤 (4a) 实时授权复检中被拦截，真实工具计数 = `0`，`tool_invocations` 记 `execution_mode='DENIED'` 且原因含 `TOOL_REVOKED`，可通过同 `run_id` + `tool_call_id` 与 `hook_executions` 对账；
  - 样本 3 在步骤 (4b) 检测到已批准目标版本由 `v1` 变为 `v2`，原审批失效并触发重审或拒绝，接收器 A 与 B 的实际接收计数均为 `0`，审计可完整对账。

### 2.3 `TC-029-03` · 后置失败和终态（P1 / 集成、审计）

- **追溯**：FR-004、FR-005、SC-002
- **测试类**：`com.sableos.core.hook.PostAndRunEndHookIsolationTest`
- **场景构造**：
  - 分别配置两条 `POST_TOOL` 规则和两条 `RUN_END` 规则：每组包含一个超时处理（`timeoutMs=200`，阻塞超出上限）和一个健康处理（`AUDIT_LOG` / 可计数测试处理器）；
  - 运行两轮完整任务：
    1. **轮次 A（工具成功 → 运行 `COMPLETED`）**；
    2. **轮次 B（工具执行返回失败 → 运行最终收敛为预期终态，或模拟模型失败进入 `FAILED`）**。
- **通过判据**：
  - 两轮原运行在 `runs` 表和 018 事件流中各自**有且仅有一个真实终态**（`RUN_TERMINAL` 条数恒为 `1`）；
  - 轮次 A 的工具返回给会话/模型的实际结果保持成功，轮次 B 的工具失败结果保持原样，均未被后置超时篡改；
  - 健康 `POST_TOOL` 与健康 `RUN_END` 处理全部完成（`status='SUCCEEDED'`），超时处理在 `hook_executions` 中独立记为 `status='TIMEOUT'`；
  - 同次事件的健康记录、超时记录与 018 `TOOL_FINISHED` / `RUN_TERMINAL` 持有**完全相同的 `event_id`**，并准确关联 `run_id`、`tool_call_id` 与 `trace_id`。

### 2.4 `TC-029-04` · 输入净化及重复处理（P1 / 数据、权限）

- **追溯**：FR-004、FR-006、SC-002
- **测试类**：
  - `com.sableos.core.hook.HookSanitizationAndDedupTest`
  - `com.sableos.storage.hook.JpaHookPersistenceAndDedupTest`
  - `com.sableos.tool.notify.SandboxCheckedHookNotifyDispatcherTest`
- **场景构造**：
  - 在工具参数与返回结果中植入：
    - 假凭据：`sk-test-secret-999999`、`Bearer tok-fake-abc`（含已配置密钥字面量与正则模式）；
    - 不可见字段：`__internal_token`、`_session_cookie`、`password` 及未列入规则 `allowedInputFields` 的业务字段；
    - 注入换行：`line1\r\nFAKE_LOG_ENTRY=admin`；
  - 配置匹配范围限定的 `POST_TOOL` / `RUN_END` 通知 Hook（指向可计数假接收端）；
  - 触发一次事件后，携带**完全相同的 `event_id`** 再次重放（串行重放 + 多线程并发重放）；
  - 额外验证 `RunMode.PREFLIGHT` 试跑模式下触发同一外发 `NOTIFY_CHANNEL` Hook，以及目标 URL 不在 `WhitelistSandbox` 白名单内的外发场景。
- **通过判据**：
  - 捕获到的 `HookContext`、`hook_executions.input_summary_json`、SLF4J 日志与测试接收端收到的消息中，**假凭据出现次数严格为 `0`**，不可见字段与未授权字段全部被剔除，所有 `\r` / `\n` 均已净化为 `_`；
  - 携带同一 `event_id` 的重放（含并发重放）被 `UNIQUE (hook_id, event_id)` 拦截，测试接收端实际接收计数严格为 `1`（零重复外发）；
  - 未命中 `scope`（其他 Profile 或其他工具）的调用不触发该 Hook；
  - `RunMode.PREFLIGHT` 下外发 Hook 记 `status='SIMULATED'`（或 `SKIPPED`），真实接收端计数 = `0`；
  - 域名不在白名单时，`SandboxCheckedHookNotifyDispatcher` 先调 `Sandbox.enforce` 拒绝并记 `status='SANDBOX_DENIED'`，真实 HTTP 请求计数 = `0`。

---

## 3. 管理 API 快速验证（手工 / 本地联调）

> 假设已按 018 配置管理员 Token `ADMIN_TOKEN` 与普通用户 Token `USER_TOKEN` 启动服务（端口 `8080`）。

```bash
# 1. 未认证访问必须 401（5 字段 ApiResponse）
curl -s -i http://localhost:8080/api/v1/hooks

# 2. 非管理员访问必须 403
curl -s -i -H "Authorization: Bearer $USER_TOKEN" \
  http://localhost:8080/api/v1/hooks

# 3. 管理员创建 PRE_TOOL 校验规则（立即生效，无需重启）
curl -s -X POST http://localhost:8080/api/v1/hooks \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "deny-prod-channel",
    "description": "拦截直接向 prod-all 发送通知",
    "hookPoint": "PRE_TOOL",
    "priority": 10,
    "enabled": true,
    "scope": { "profileNames": ["daily-report"], "toolNames": ["notify"] },
    "allowedInputFields": ["channel"],
    "actionType": "RULE_VALIDATE",
    "actionConfig": {
      "fieldDenylist": { "channel": ["prod-all"] },
      "denyMessage": "部署策略禁止直发 prod-all"
    },
    "allowExternalSideEffect": false,
    "timeoutMs": 1500
  }' | jq .

# 4. 管理员校验外发通知未确认 allowExternalSideEffect=true 必须返回 400
curl -s -o /dev/null -w '%{http_code}\n' -X POST http://localhost:8080/api/v1/hooks \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "unconfirmed-notify",
    "hookPoint": "RUN_END",
    "actionType": "NOTIFY_CHANNEL",
    "actionConfig": { "channelName": "ops" },
    "allowExternalSideEffect": false
  }'   # 期望 400

# 5. 查询某次运行的 Hook 执行审计（归属者或管理员可查，他人 403）
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://localhost:8080/api/v1/runs/${RUN_ID}/hooks" | jq '.data[] | {hookName, hookPoint, eventId, decision, status, executionMode, durationMs}'
```

---

## 4. Maven 验证与跨功能回归命令（对应 H2 / H5 门禁）

### 4.1 针对 029 新增测试类的精准运行

```bash
# 核心 Hook 引擎与 TC-029-01..04 单测
mvn -B -pl sableos-core -Dtest="PreToolHookPipelineTest,PreToolReCheckConcurrencyTest,PostAndRunEndHookIsolationTest,HookSanitizationAndDedupTest" test

# Flyway V17 双轨持久化与 UNIQUE (hook_id, event_id) 并发去重
mvn -B -pl sableos-storage -Dtest="JpaHookPersistenceAndDedupTest" test

# 外发通知 Hook 沙箱强序校验
mvn -B -pl sableos-tool -Dtest="SandboxCheckedHookNotifyDispatcherTest" test

# 管理 API 鉴权（401/403）、校验（400/409）与 5 字段信封
mvn -B -pl sableos-web -Dtest="HookApiControllerTest" test
```

### 4.2 H2 重点跨功能回归留证

```bash
# 既有沙箱审计与接线守卫 + 架构红线 + 唯一 TaskDecorator 守卫
mvn -B -pl sableos-tool -Dtest="SandboxViolationAuditTest,ToolSandboxWiringTest" test
mvn -B -pl sableos-boot -Dtest="ArchitectureTest,ObservabilityConfigTest" test

# 018 终态、021 工具授权、022 审批时序回归（实现落地后按实际测试类名全量跑通）
mvn -B -pl sableos-core,sableos-web -Dtest="*Run*,*ToolAuthorization*,*Interaction*" test
```

### 4.3 全量工程质量门槛（Spotless / P3C / Checkstyle / SpotBugs / 全量测试）

```bash
mvn spotless:apply
mvn -B clean verify
```

> 若包含 `@Tag("integration")` 必验用例（如 Flyway + 完整容器联调），按 H5 门禁追加实跑并核对 Surefire 实跑数：
> ```bash
> mvn -B -pl sableos-boot -DexcludedGroups= -Dgroups=integration -Dtest="*Hook*IntegrationTest" test
> ```
