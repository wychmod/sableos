# SableOS 018–034 串行开发待办

> 当前进度 **17 / 17 已完成开发验收**。17 个功能均已产出 Spec-Kit Plan。下方序号是执行顺序，PRD 编号用于定位规格。已有的 [017 显式新建会话](017-explicit-new-session/spec.md) 是本批的会话兼容基线。

## 1. 开发顺序

按序取第一条未完成事项。每项列出主要前置、迁移号和可演示结果。详细范围与完整验收断言以该项的规格和验收指南为准。

### 第一批 · 运行底座

- [x] **01 · 018 流式输出与运行进度** — 前置 017 · **V8**

  Web 对话在现有管理台的「会话」页和 Agent 详情的会话页签交付。在这两个入口演示真实模型正文增量、工具进度、取消和断线后的状态回查，确保唯一终态。对比原同步接口，并用两个共享同一 traceId 的运行验证审计按 runId 隔离。[实施计划](018-live-run-events/plan.md) · [验收指南](018-live-run-events/quickstart.md)
- [x] **02 · 019 长对话与大结果管理** — 前置 017、018 · **V9**

  演示长工具结果引用、原文授权回查、预算不足的明确失败和会话摘要续接。先用本地模型窗口配置或保守兜底，020 落地后接入统一能力注册表。[实施计划](019-context-budget/plan.md) · [验收指南](019-context-budget/quickstart.md)
- [x] **03 · 020 模型接入、消息表达与用量增强** — 前置 018、019 · **V10**

  跑通 Mock、OpenAI 兼容和 DashScope 三路的结构化工具往返，验收旧会话续接、能力预检和缓存用量记账。回归 018 的流式行为和 019 的工具调用配对。新协议按本项计划的条件准入。[实施计划](020-provider-message-capabilities/plan.md) · [验收指南](020-provider-message-capabilities/quickstart.md)
- [x] **04 · 021 工具按需发现、授权与只读并行** — 前置 018、019、020 · 复用 V8

  演示会话内发现、执行前重新授权、安全只读任务并发和写入屏障。验收越权、取消及预算耗尽时的行为与审计。[实施计划](021-tool-discovery-concurrency/plan.md) · [验收指南](021-tool-discovery-concurrency/quickstart.md)

### 第二批 · 交互、委派与文件安全

- [x] **05 · 026 CLI 与会话体验** — 前置 017、018、021 · 无新增迁移

  跑通按可见范围搜索、分页、选择和继续会话，以及 CLI 运行进度、终端问答与快捷命令权限。此项可独立于 Web 审批交付。[实施计划](026-cli-interactive-experience/plan.md) · [验收指南](026-cli-interactive-experience/quickstart.md) · [验收报告](026-cli-interactive-experience/acceptance-report.md)
- [x] **06 · 022 Web 提问与审批** — 前置 017、018、021 · **V11**

  在 018 接入的两个管理台入口交付 Agent 提问、用户答复和审批。演示提问挂起、答复后继续原运行、批准后执行前复检，以及拒绝、超时、重复决策和重启后的处理。[实施计划](022-web-interaction-approval/plan.md) · [验收指南](022-web-interaction-approval/quickstart.md)
- [x] **07 · 023 受控子 Agent 委派** — 前置 017、018、021、022 · **V12**

  先完成同一 Agent 的单层只读同步工单、独立子会话、父会话接收子运行交互和审计对账。跨 Agent、异步及并行写入按计划分别启用，其中并行写入等 025 的隔离工作区验收通过。[实施计划](023-controlled-agent-delegation/plan.md) · [验收指南](023-controlled-agent-delegation/quickstart.md) · [验收报告](023-controlled-agent-delegation/acceptance-report.md)
- [x] **08 · 024 任务清单与团队协作** — 前置 018、023 · **V13**

  演示 todo 持久化、依赖阻塞、领取权限和工单对账。回归并发更新、重复请求与跨会话隔离。[实施计划](024-persistent-team-tasks/plan.md) · [验收指南](024-persistent-team-tasks/quickstart.md) · [验收报告](024-persistent-team-tasks/acceptance-report.md)
- [x] **09 · 025 文件编辑保护、预览与回退** — 前置 021、022、023 · **V14**

  演示版本校验、变更预览、安全回退和任务目录隔离。用受控竞态验证从校验到提交的保护。Git worktree 按计划的配置和环境条件验收。[实施计划](025-safe-file-changes/plan.md) · [验收指南](025-safe-file-changes/quickstart.md) · [验收报告](025-safe-file-changes/acceptance-report.md)

### 第三批 · 记忆、依赖与试跑

- [x] **10 · 027 自动记忆候选与按需召回** — 前置 018、019 · **V15**

  演示异步候选、人工确认、按需召回及失效。验收重复确认、失败重试、重启对账和 Agent 隔离，核对提取失败时主运行终态仍可回查。[实施计划](027-memory-candidates-recall/plan.md) · [验收指南](027-memory-candidates-recall/quickstart.md) · [验收报告](027-memory-candidates-recall/acceptance-report.md)
- [x] **11 · 028 Skill 分发与远端 MCP** — 前置 018、021 · **V16**

  验收 Skill 包导入与绑定、引用中的删除保护、本地与远端 MCP 服务共存，以及撤权或失联后的工具限制。连接状态快照供 031 读取。[实施计划](028-skill-distribution-remote-mcp/plan.md) · [验收指南](028-skill-distribution-remote-mcp/quickstart.md) · [验收报告](028-skill-distribution-remote-mcp/acceptance-report.md)
- [x] **12 · 031 Agent 配置和依赖诊断** — 前置 018、020、021、028 · 无新增迁移

  对比两个 Agent 的实际配置，定位断开的 Skill、失联或未检查的 MCP。验收访问范围、脱敏及零模型调用。排在试跑之前，维护者可先定位配置问题。[实施计划](031-agent-config-diagnostics/plan.md) · [验收指南](031-agent-config-diagnostics/quickstart.md) · [验收报告](031-agent-config-diagnostics/acceptance-report.md)
- [x] **13 · 029 生命周期 Hook** — 前置 018、021、022 · **V17**

  验收前置阻断、审批后复检、后置失败和唯一终态。核对 Hook 的权限收窄、超时、脱敏与重复执行保护，并为 030 保留试跑外发限制。[实施计划](029-runtime-lifecycle-hooks/plan.md) · [验收指南](029-runtime-lifecycle-hooks/quickstart.md) · [验收报告](029-runtime-lifecycle-hooks/acceptance-report.md)
- [x] **14 · 030 Agent 上线前试跑** — 前置 018、021、027、029 · **V18**

  用现有天气日报跑通隔离会话与报告，核对预览正文、来源和渠道。隔离测试接收器收到一条，正式渠道和生产写入为零。复验失败、取消与部分报告。[实施计划](030-agent-preflight-run/plan.md) · [验收指南](030-agent-preflight-run/quickstart.md) · [验收报告](030-agent-preflight-run/acceptance-report.md)

### 第四批 · 恢复、脚本运行与清理

- [x] **15 · 032 模型故障按原因恢复** — 功能前置 018、019、020、022 · **V19，发布须等 V18**

  分别验收限流等待、上下文缩减和文本续写，以及超预算、取消、残缺工具调用拦截。核对已执行的副作用没有被恢复流程重放，每次模型尝试可独立对账。[实施计划](032-provider-failure-recovery/plan.md) · [验收指南](032-provider-failure-recovery/quickstart.md) · [验收报告](032-provider-failure-recovery/acceptance-report.md)
- [x] **16 · 033 CLI 非交互单次执行** — 前置 017、018、026、032 · 无新增迁移

  在无终端的脚本中运行 `sableos run`，核对标准输出、JSON/JSONL、退出码、无人值守拒答和运行审计。[实施计划](033-cli-single-run/plan.md) · [验收指南](033-cli-single-run/quickstart.md) · [验收报告](033-cli-single-run/acceptance-report.md)
- [x] **17 · 034 临时产物保留与清理** — 功能前置 017、018、019、025、030 · **V20，发布须等 V19**

  演示三类登记产物的预览与显式清理。用门闩验证清理资格与新增引用互斥，复验部分失败、重试、过期提示及原始记录回查。[实施计划](034-temporary-artifact-retention/plan.md) · [验收指南](034-temporary-artifact-retention/quickstart.md) · [验收报告](034-temporary-artifact-retention/acceptance-report.md)

## 2. 开工前核对的跨规格边界

- **预算与 Provider（019 → 020）**：019 先交付配置和兜底路径，020 接通统一模型能力后回归预算、工具配对、旧会话及流式输出。
- **只读委派与写入隔离（023 → 025）**：023 先用只读工单独立验收。025 提供任务工作区后，启用并行写入时回到 023 补跑适用断言，同时验证原有只读路径。
- **产物生成与清理（019、025、030 → 034）**：先交付工具结果引用、文件回退及试跑基础报告。034 接入派生缓存、快照和临时报告附件的登记、保护引用与清理，再逐条复验生产端的回查和过期语义。
- **双轨迁移**：SQLite 和 PostgreSQL 各自按 V8 至 V20 升序交付。V18、V19、V20 可以同批发布，顺序仍按版本号。021、026、031、033 无新增迁移。

## 3. 单项交付检查

1. **评审计划**。阅读目标 `spec.md`、`plan.md` 与相关契约，核对前置已交付的范围和本项条件项。人工评审通过后执行 `/speckit-checklist` 和 `/speckit-tasks`，在仓库规定的软停点核对 `tasks.md`，再做 `/speckit-analyze` 和实现。
2. **按用户故事实现**。每个故事交付可演示结果，结束时跑一致性分析，并按仓库规定提交。变更进入对应规格和计划，排期表记录受影响的顺序。
3. **按 Quickstart 验收**。跑该项必验用例与前序回归。用 `mvn -B clean verify` 和各规格指定的 integration 命令留证，检查实际测试数和同一提交对应的 CI 门禁。管理台源码有变更时，把构建产物纳入应用的验收。
4. **验收完再勾选**。在功能目录的 `acceptance-report.md` 记录 H0–H6、用例证据、适用条件与提交。全部必验项通过后更新对应 `spec.md` 状态，再勾选本页、更新顶部完成数并领取下一项。[仓库开发约定](../AGENTS.md) · [Spec-Kit 宪章](../.specify/memory/constitution.md)

安排单项时可以直接引用本页序号和 PRD，例如「按串行待办开始第 01 项（018），先核对计划和前置，再按该规格开发与验收」。
