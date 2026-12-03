# Quickstart & 验收剧本：`019-context-budget`（长对话与大结果管理）

> 目标：将 `spec.md` 中的 4 个必验用例（`TC-019-01` ~ `TC-019-04`）映射为可执行、可复验、无需外部公网 LLM Key 的隔离自动化验证剧本，并明确两期分阶段验收留证口径与 H0–H6 门禁命令。

## 1. 环境前置

- JDK 21（`java -version` 为 `21.x`）与 Maven 3.9+。
- 全部测试默认使用隔离临时目录（`@TempDir`）与独立 SQLite 测试库（自动执行 Flyway `V1`–`V9` 迁移），不触碰仓库 `.sableos/`，不依赖外部网络或真实模型 API Key。
- 涉及 PostgreSQL 迁移校验时，使用仓库既有 Flyway PostgreSQL 语法/容器测试或 CI 校验。

## 2. 两期验收留证规则（严格遵循 `spec.md` Assumptions 与 H6）

| 阶段 | 覆盖需求 | 必验用例 | 验收记录口径 | PRD 完成状态 |
| --- | --- | --- | --- | --- |
| **第一期（Phase 1）** | `FR-001` ~ `FR-004`、`SC-001`、部分 `SC-002` | `TC-019-01`、`TC-019-02`、`TC-019-03` | 在 `acceptance-report.md` 回填上述 3 个用例的实跑结果、测试类/方法、命令与提交号，注明**「第一期已验收」** | **待实现**（第二期落地前不得标已完成） |
| **第二期（Phase 2）** | `FR-005`、`FR-006`、完整 `SC-002` | `TC-019-04` + Phase 1 全量回归 | 在 `acceptance-report.md` 补齐 `TC-019-04` 实跑证据、H0–H6 全检与 CI/OWASP 记录 | 两期必验全绿且 H0–H6 齐备后方可标为**已完成（Implemented）** |

## 3. 验收用例剧本（1-to-1 映射 `spec.md`）

### 3.1 `TC-019-01` · 长网页和工具配对（Phase 1 · P1）

- **追溯**：`FR-001`、`FR-002`、`FR-003`、`SC-001`
- **对应测试类**：
  - 单元测试：`sableos-core/.../PromptBuilderBudgetTest#longWebPages_preserveToolPairsAndStayWithinWindow`
  - 集成测试：`sableos-boot/.../ContextBudgetIntegrationTest#tc019_01_longWebPagesAndToolPairing`（`@Tag("integration")`）
- **前置与夹具**：
  - 构造日报 Agent Profile（含系统指令、Agent 正文与非空不可截断核心记忆 `MEMORY.md` 中的固定标记 `CORE_MEM_MARKER_019`）。
  - 配置小窗口捕获型 Mock Provider：`contextWindowTokens = 2048`、`reserveOutputTokens = 256`、`perToolResultMaxTokens = 200`。
  - Mock `web_fetch` 返回两份带不同唯一标记的长网页正文（`PAGE_A_HEAD ... PAGE_A_MID_SECRET ... PAGE_A_TAIL` 与 `PAGE_B_HEAD ... PAGE_B_MID_SECRET ... PAGE_B_TAIL`，各约 12,000 字符，均在 `WebFetchTools` 20,000 字符上限内）。
- **执行步骤**：
  1. 发起一次日报组稿运行：Mock Provider 第 1 轮请求调用两次 `web_fetch`，第 2 轮基于工具结果输出最终日报。
  2. 捕获每次发给 Mock Provider 的 `ProviderRequest` 与 `BudgetBreakdown`。
  3. 查询落库的 `tool_result_refs`、`sessions.messages_json` 与 `tool_invocations.result_json`。
- **通过判据**：
  - 每次请求的 `breakdown.totalWithReservedOutput() <= 2048`（`estimatedInput + 256 <= 2048`）；
  - 第 2 轮请求中完整保留：系统指令、核心记忆 `CORE_MEM_MARKER_019`、当前任务、以及完整的 `ASSISTANT(toolCalls=[web_fetch, web_fetch])` + 两条对应 `TOOL[web_fetch]` 配对（顺序一致、无孤儿消息）；
  - 两条超预算工具结果在发往模型的文本中均替换为带唯一 `ref_id` 的受控片段；
  - 通过两个 `ref_id` 分别回查，与两份上下文裁剪前工具实际返回内容（含 `PAGE_A_MID_SECRET` 与 `PAGE_B_MID_SECRET` 及 `content_sha256`）逐条完全相符。

### 3.2 `TC-019-02` · 必需输入已超限（Phase 1 · P1）

- **追溯**：`FR-001`、`FR-004`、`SC-001`
- **对应测试类**：
  - 单元测试：`sableos-core/.../PromptBuilderBudgetTest#mandatoryInputBoundary_exactPassesAndOverflowFailsFastWithZeroCalls`
  - 集成测试：`sableos-boot/.../ContextBudgetIntegrationTest#tc019_02_mandatoryInputExceededAndUnknownUsageFallback`（`@Tag("integration")`）
- **前置与夹具**：
  - 准备带精确调用计数器的 Mock Provider。
  - 样本 1（等于上限）：精确构造必需输入 `M` 与预留输出 `R`，使 `M + R == W`（`F == 0`）。
  - 样本 2（超过上限）：增大当前任务或核心记忆，使 `M + R > W`（如超限 120 tokens）。
  - 样本 3（缺失真实用量）：配置未知模型名且 Mock 返回 `Usage = null`，验证保守估算与配置窗口兜底。
- **执行步骤**：
  1. 分别对三个样本发起一次运行（同步与 018 RunCoordinator 路径均覆盖）。
  2. 检查 Mock 调用次数、异常/运行终态字段与 `BudgetBreakdown`。
- **通过判据**：
  - 样本 1（`M + R == W`）：成功发送，Mock 调用次数 = `1`，请求成功完成；
  - 样本 2（`M + R > W`）：抛出 `BudgetExceededException`，Mock 调用次数严格 = `0`；同步入口返回 HTTP `400` 且 5 字段 `ApiResponse` 完好，018 运行进入唯一终态 `RunStatus.FAILED`（`errorCode = CONTEXT_BUDGET_EXCEEDED`），消息明确点名超限来源（如 `currentTask` / `coreMemory` / `systemPrompt`）；
  - 样本 3（无真实 `Usage`）：估算未崩坏、不污染校准倍率，估算输入加预留输出稳定落在保守配置窗口内。

### 3.3 `TC-019-03` · 引用隔离和原始历史（Phase 1 · P1）

- **追溯**：`FR-003`、`SC-002`
- **对应测试类**：
  - Web 鉴权测试：`sableos-web/.../ToolRefApiControllerTest#crossSessionAndUnauthorizedAccessRejectedWithoutLeak`
  - 内置工具测试：`sableos-tool/.../ToolResultRefToolsTest#readToolResult_enforcesCurrentSessionBoundary`
  - 集成测试：`sableos-boot/.../ContextBudgetIntegrationTest#tc019_03_refIsolationRawHistoryAndCacheExpiryFallback`（`@Tag("integration")`）
- **前置与夹具**：
  - 主体 A 拥有受保护会话 A，会话 A 内产生两个大结果引用 `refA1`、`refA2`；主体 B 拥有会话 B，对会话 A 无读取授权；另准备未认证调用方。
- **执行步骤**：
  1. 主体 A 调用 `GET /api/v1/sessions/{sessionA}/tool-refs/{refA1}` 与 `{refA2}`，以及在会话 A 内由模型调用 `read_tool_result(refA1)`。
  2. 未认证调用方访问上述端点；主体 B 分别尝试 `GET /api/v1/sessions/{sessionA}/tool-refs/{refA1}` 与 `GET /api/v1/sessions/{sessionB}/tool-refs/{refA1}`，并在会话 B 内调用 `read_tool_result(refA1)`。
  3. 模拟 034 清理 `refA1` 的派生缓存（调用 `markCacheExpiredByArtifactId`），主体 A 再次回查 `refA1`；随后模拟原文也不可访问时再次回查。
  4. 查询会话 A 的原始历史（`GET /api/v1/sessions/{sessionA}` / `SessionRepository`）与工具审计表（`ToolInvocationRepository`）。
- **通过判据**：
  - 主体 A 完整回查两份原文，内容与裁剪前完全一致；
  - 未认证调用返回 `401`；主体 B 跨会话访问会话 A 返回 `403`，借会话 B 探测 `refA1` 返回 `404`；会话 B 内调用 `read_tool_result(refA1)` 被拒绝；所有拒绝响应均**零内容泄露**；
  - 派生缓存失效后，主体 A 仍能通过原文回退读到完整记录（`status = FALLBACK_RAW_RECORD`）；当源记录不可访问时，返回明确可识别的 `EXPIRED` / `UNAVAILABLE` 状态；
  - `sessions.messages_json` 与 `tool_invocations.result_json` 均保存完整原文，**未被替换**为受控片段文本。

### 3.4 `TC-019-04` · 摘要续接和异常回退（Phase 2 · P1）

- **追溯**：`FR-005`、`FR-006`、`SC-002`
- **对应测试类**：
  - 单元测试：`sableos-core/.../SessionSummarizerTest#summaryLifecycleVersionBindingAndFailureFallback`
  - 存储测试：`sableos-storage/.../JpaSessionSummaryStoreTest#persistAndRestoreAcrossRestart`
  - 集成测试：`sableos-boot/.../ContextBudgetIntegrationTest#tc019_04_summaryRestartContinuationAndFailureFallback`（`@Tag("integration")`）
- **前置与夹具**：
  - 同一会话使用独立 SQLite 文件库（允许关闭并重建 Spring 上下文 / 存储层模拟进程重启）。
  - 启用 `sableos.context.summary.enabled=true`，配置较低摘要触发阈值（如 `minUnitsToSummarize=4`、`keepRecentUnits=2`）。
  - 注入可控 Mock Provider（可切换「摘要成功返回含旧决定标记 `DECISION_ALPHA_2026`」与「摘要调用抛出 `ProviderFailureException`」两态）。
  - 记录测试前 Agent 长期记忆（`MEMORY.md` 与 `memory_entries`）快照。
- **执行步骤**：
  1. 在会话中执行多轮对话：早期轮次包含固定决定 `DECISION_ALPHA_2026`，近期轮次包含唯一标记 `RECENT_TASK_BETA` 与完整工具对，触发一次成功摘要并落库。
  2. **模拟重启**：关闭并重建内存态 `SessionManager` / `PromptBuilder` / `JpaSessionSummaryStore`（指向同一 SQLite 文件），在原会话继续发起新一轮提问，捕获发送给 Mock Provider 的上下文。
  3. 继续积累新消息触发第二次摘要，但将摘要 Mock 切为失败模式；发起下一轮运行。
  4. 查询 `session_summaries`、`llm_calls`、`sessions.messages_json` 与长期记忆存储。
- **通过判据**：
  - 重启后续接时，最新 `ACTIVE` 摘要的 `history_version`、`covered_until_index`（对齐完整 `HistoryUnit` 边界）与 `covered_digest` 校验通过；发往模型的上下文同时包含摘要中的旧决定 `DECISION_ALPHA_2026` 与原样近期消息 `RECENT_TASK_BETA`；
  - 摘要失败时，运行通过沿用最近有效 `ACTIVE` 摘要 + 有界裁剪正常完成（不崩、不改写 `sessions.messages_json` 原文，原有 `ACTIVE` 摘要保持完好）；
  - `session_summaries` 与 `llm_calls` 中均留存本次摘要**成功与失败**记录，且均携带该 `session_id` 与对应的 018 `run_id`；
  - `MEMORY.md` 与 `memory_entries` 的条目数与内容与测试前完全一致（**长期记忆零新增**）。

## 4. 自动化校验与门禁命令

> 所有命令在仓库根目录 `D:\idea\sableos` 执行（Windows PowerShell 5.1 请使用 `;` 分隔命令，勿用 `&&`）。

### 4.1 格式化与分模块快跑

```powershell
# 1. 格式自动修复（Spotless）
mvn spotless:apply

# 2. Phase 1 核心 + 存储 + 工具 + Web 定向单测
mvn -B test -pl sableos-core -Dtest=CalibratingTokenEstimatorTest,PromptBuilderBudgetTest
mvn -B test -pl sableos-storage -Dtest=JpaToolResultRefStoreTest
mvn -B test -pl sableos-tool -Dtest=ToolResultRefToolsTest,ToolSandboxWiringTest
mvn -B test -pl sableos-web -Dtest=ToolRefApiControllerTest

# 3. Phase 2 摘要定向单测
mvn -B test -pl sableos-core -Dtest=SessionSummarizerTest
mvn -B test -pl sableos-storage -Dtest=JpaSessionSummaryStoreTest
```

### 4.2 必验集成用例（显式取消默认排除，核对实跑数）

```powershell
# 单独运行 @Tag("integration") 验收用例（必须核对 Tests run > 0 且 Failures/Errors/Skipped = 0）
mvn -B test -pl sableos-boot -DexcludedGroups= -Dgroups=integration -Dtest=ContextBudgetIntegrationTest
```

### 4.3 跨功能回归与全仓库质量门禁（H2 + H5）

```powershell
# 架构红线与全仓库 Spotless + P3C + Checkstyle + SpotBugs + 全部单测
mvn -B clean verify

# 若需核对 017 / 018 回归用例
mvn -B test -pl sableos-boot -Dtest=ArchitectureTest
```

> **CI 门禁提醒**：本地 `mvn -B clean verify` 默认带 `-Dowasp.skip=true`；最终合入前必须核对同一提交关联的 GitHub Actions CI（`mvn verify` 质量门禁 + 独立 OWASP Dependency-Check job）全部绿灯，并将证据写入 `specs/019-context-budget/acceptance-report.md`。
