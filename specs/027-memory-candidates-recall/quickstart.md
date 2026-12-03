# Quickstart & Verification Guide: 自动记忆候选与按需召回

**Feature**: `027-memory-candidates-recall` | **Date**: 2026-12-03

> 本指南提供与 `spec.md` 全部 5 条必验用例（`TC-027-01`–`TC-027-05`）及 H2/H4/H5 门禁一一对应的可运行验证方案与 Maven 命令。所有自动化验证均使用隔离 `@TempDir`、内存/临时 SQLite 数据库与受控 Provider / Mem0 测试夹具，不依赖外部网络。

---

## 1. 前置配置样例

### 1.1 启用提取的 Agent A（`.sableos/agents/agent-a/AGENT.md`）

```markdown
---
name: agent-a
description: 启用自动记忆候选提取的测试 Agent
provider:
  name: mock
  model: mock-chat
tools:
  - save_memory
  - recall_memory
memory_extraction:
  enabled: true
  default_ttl_days: 90
  max_candidates_per_run: 5
  sensitive_policy: FLAG_FOR_REVIEW
---
你是项目工程助手，协助记录长期项目约定与偏好。
```

### 1.2 未启用提取的 Agent B（`.sableos/agents/agent-b/AGENT.md`）

省略 `memory_extraction` 段（或显式设置 `enabled: false`）。

### 1.3 应用配置片段

```yaml
sableos:
  memory:
    extraction:
      enabled: true
      max-concurrency: 4
      queue-capacity: 128
      timeout: 30s
    reconciliation:
      on-startup: true
      probe-enabled: true
    recall:
      max-archival-entries: 8
      max-archival-chars: 2000
      min-score: 0.15
```

---

## 2. 端到端验收场景（映射 `TC-027-01`–`TC-027-05`）

### TC-027-01 · 候选异步生成与来源（FR-001、FR-002、SC-001）

- **测试类**：`LlmMemoryExtractorTest` + `MemoryAdminApiControllerTest`
- **夹具**：
  - 已启用 `memory_extraction` 的 `agent-a`、未启用的 `agent-b`、以及一次以 `RunMode.PREFLIGHT` 执行的 `agent-a` 试验运行；
  - 对话包含一条长期项目偏好（「统一使用 ReentrantLock」）与一条一次性请求（「帮我把下面 3 行日志排个序」）；
  - 提取模型桩持有一个 `CountDownLatch` 门闩，可精确控制提取完成时机。
- **执行步骤与断言**：
  1. 分别运行 `agent-a` 正常会话、`agent-b` 正常会话、`agent-a` `PREFLIGHT` 会话；
  2. **门闩未释放时**：验证 `agent-a` 主运行已进入 `COMPLETED` 终态并返回回复（主运行不等待提取）；
  3. 释放提取门闩并等待后台任务结束；
  4. 查询数据库 `memory_candidates` 与 `llm_calls`：
     - `agent-a` 正常会话仅生成持久偏好候选（不含一次性请求），附 `sourceRunId`、`sourceSessionId`、`category=CONVENTION`、`suggestedExpiresAt`、`extractionLlmCallId`、`extractionTraceId == 主运行 traceId`；
     - `llm_calls` 中存在与主运行调用分离的独立提取审计行；
     - `agent-b` 与 `PREFLIGHT` 运行的候选数为 `0`；
  5. 以无权查看 `agent-a` 源 `protected` 会话的用户调用 `GET /api/v1/agents/agent-a/memory/candidates` → 返回空或 `403`，不泄露任何候选内容；以获准管理员调用 → 返回完整候选与来源。
  6. 额外反向断言：让提取模型桩抛异常，验证 `agent-a` 主运行终态仍恒为 `COMPLETED`，回复与会话历史零污染。

### TC-027-02 · 确认、重复与失败重试（FR-003、FR-004、SC-001）

- **测试类**：`MemoryConfirmationServiceTest` + `MemoryAdminApiControllerTest`
- **夹具**：
  - 为 `agent-a` 预置 4 条 `PENDING` 候选：待确认项 `C1`、拟拒绝项 `C2`、已到期项 `C3`（`expiresAt < clock.now()`）、与 `C1` 同规范内容的重复项 `C4`；另预置可注入一次「提交前连接拒绝」失败的候选 `C5`。
- **执行步骤与断言**：
  1. 确认前核对后端记忆库：正式写入数 = `0`；
  2. 拒绝 `C2`（`POST .../C2/reject`）→ 状态 `REJECTED`，正式写入数仍 = `0`；
  3. 尝试批准已到期的 `C3` → 返回 `409 Conflict`（状态切换 `EXPIRED`），正式写入数仍 = `0`；
  4. 编辑 `C1` 正文并显式指定 `scope=CORE` 批准 → 状态 `APPROVED`，正式写入数 = `1`，核对目标 `scope=CORE`、`reviewedBy`、`reviewedAt` 与编辑后正文；
  5. 以相同 `scope=CORE` 重复提交 `C1` 批准 → 幂等返回 `200`，正式写入数仍 = `1`；
  6. 批准与 `C1` 内容重复的 `C4`（`scope=CORE`）→ 去重复用既有条目，正式写入数仍 = `1`；
  7. 批准 `C5` 时注入提交前失败 → 返回 `503`，状态安全回退 `PENDING`（`FAILED_RETRYABLE`），写入数未增加；解除故障后重试 `C5` → 状态 `APPROVED`，正式写入总数为 `2`（`C1` 与 `C5` 各 1 条）。

### TC-027-03 · 有效期和 Agent 隔离（FR-005、FR-006、SC-002）

- **测试类**：`MemoryRecallScoringTest` + `MemoryAdminApiControllerTest`
- **夹具**：
  - `agent-a` 拥有：1 条与任务相关的有效 `ARCHIVAL` 事实、1 条已过期 `ARCHIVAL` 事实、1 条已过期 `CORE` 事实；
  - `agent-b` 拥有：1 条与同一任务高度相关的私有 `ARCHIVAL` 事实。
- **执行步骤与断言**：
  1. 构造 `agent-a` 固定任务查询，执行 `MemoryProvider.memorySection(profileA, query)` 与 `PromptBuilder.buildWithBudget(...)`：
     - 有效相关 `ARCHIVAL` 事实成功注入；
     - 已过期 `ARCHIVAL` 事实**未**注入；
     - `agent-b` 的私有事实**未**注入；
     - 已过期 `CORE` 事实**原文完整保留**在核心段，且明确附带 `[已过期·待复核]` 失效标记与非当前有效提示；
  2. 以未认证身份调用 `DELETE /api/v1/agents/agent-a/memory/entries/{id}` → 返回 `401`；
  3. 以普通无管理权用户调用 `DELETE /api/v1/agents/agent-a/memory/entries/{id}` → 返回 `403`，目标条目保持未作废；
  4. 以 `agent-b` 管理员尝试作废 `agent-a` 条目 ID → 返回 `403`/`404`，`agent-a` 条目不受影响；
  5. 额外回归：触发 019 `SessionSummarizer`，验证摘要只落 `session_summaries`，不会写入 `memory_candidates` 或 `memory_entries`。

### TC-027-04 · 手动记忆及三档后端对照（FR-006、SC-002）

- **测试类**：`ThreeBackendCompatibilityTest`
- **夹具**：
  - 分别初始化三档后端，各预先写入一组不含 027 元信息与有效期的旧格式记录：
    - **Markdown**：`@TempDir` 下预写旧格式 `agents/agent-a/MEMORY.md`；
    - **SQLite**：真实 SQLite + Flyway `V1..V15` 迁移后插入新列全 `NULL` 的旧行；
    - **Mem0**：受控本地 HTTP 桩（MockServer / `MockRestServiceServer`）预置不含 `expires_at` / `correlation_id` 的旧 JSON 条目。
- **执行步骤与断言（对三档逐一执行）**：
  1. 通过既有 `MemoryTools` 执行 `save_memory` 与 `recall_memory`：旧记录与新手工记录均正常读写，`MemoryStoreContractTest` 四契约全绿；
  2. 确认一条带来源与有效期的候选写入目标后端 → 核对来源（`sourceRunId` / `sourceSessionId`）、时间与 `correlationId` 可查；
  3. 重建后端实例模拟重启 → 再次读取，确认旧记录、手工记录与已确认记录全部保留且元信息不丢失；
  4. 以授权管理员作废指定一条已确认记录 → 该记录从有效加载/召回消失，其余未作废记录与旧记录完好无损。

### TC-027-05 · 提交后回执丢失及重启对账（FR-003、FR-004、SC-001）

- **测试类**：`MemoryConfirmationServiceTest` + `ThreeBackendCompatibilityTest`
- **夹具**：
  - **远程 Mem0 夹具**：收到 `POST /memories`（或 `/v3/memories/add/`）后先持久化到内存列表，再主动断开连接 / 返回 `SocketTimeoutException` 模拟回执丢失；通过开关控制是否允许 `GET /memories` 回查；
  - **本地夹具（SQLite & Markdown）**：在 `LongTermMemoryStore.appendWithMetadata` 实际写完数据后、`MemoryCandidateStore.markApproved` 执行前注入崩溃中断（保留 `status=WRITING, write_stage=SUBMITTING`）。
- **执行步骤与断言**：
  1. **分支 A（远程 Mem0 回执丢失 + 允许回查）**：
     - 首次 `approve` 后捕获断链，候选进入 `PENDING_RECONCILIATION`；
     - 重建服务模拟重启，执行启动对账或重复 `approve` → 探针按 `correlation_id` 返回 `FOUND(entryId)` → 候选恢复为 `APPROVED`（`writeStage=RECONCILED`）；
     - 核对 Mem0 桩真实条数 = `1`（零额外追加）。
  2. **分支 B（远程 Mem0 回执丢失 + 禁止回查 / `probe-enabled=false` 或查询接口返回 503）**：
     - 重启后执行对账或重复 `approve` → 探针返回 `INDETERMINATE`；
     - 候选**保持 `PENDING_RECONCILIATION`** 且可读显示原因；
     - 核对 Mem0 桩真实条数 = `1`（**严禁盲目追加**）。
  3. **分支 C（本地 SQLite / Markdown 写入后、确认状态更新前模拟重启）**：
     - 重启后 `StartupMemoryReconciler` 扫描 `WRITING/SUBMITTING` → 转 `PENDING_RECONCILIATION` → 调用探针命中本地 `correlation_id` → 收敛为 `APPROVED`；
     - 再次重复 `approve` → 幂等返回 `APPROVED`，SQLite 行数 / `MEMORY.md` 行数恒为 `1`。

---

## 3. 验证与门禁命令

在仓库根目录 `D:\idea\sableos` 执行：

```powershell
# 1. 仅跑 027 相关核心、存储、记忆与 Web 单元测试
mvn -B test -pl sableos-core,sableos-storage,sableos-memory,sableos-web `
  -Dtest="MemoryCorrelationIdsTest,AgentLoaderMemoryExtractionTest,JpaMemoryCandidateStoreTest,LlmMemoryExtractorTest,MemoryConfirmationServiceTest,MemoryRecallScoringTest,ThreeBackendCompatibilityTest,MemoryAdminApiControllerTest"

# 2. H2 跨功能回归（必留证：既往契约测试 + 019 摘要隔离）
mvn -B test -pl sableos-memory,sableos-core `
  -Dtest="MemoryStoreContractTest,MemoryToolsTest,MemoryServiceImplTest,MarkdownMemoryStoreTest,SqliteMemoryStoreTest,Mem0MemoryStoreTest,PromptBuilderTest"

# 3. 架构红线检查（确认 core 零反向依赖、无环、单 TaskDecorator）
mvn -B test -pl sableos-boot -Dtest="ArchitectureTest,ObservabilityConfigTest,MemoryConfigurationTest"

# 4. 代码格式化 + 全量质量门禁（Spotless / P3C / Checkstyle / SpotBugs + 全量单测）
mvn spotless:apply
mvn -B clean verify

# 5. 如含 @Tag("integration") 的必验集成用例，显式放开并核对实跑数
mvn -B test -pl sableos-memory,sableos-storage `
  -DexcludedGroups= -Dgroups=integration `
  -Dtest="ThreeBackendCompatibilityTest"
```
