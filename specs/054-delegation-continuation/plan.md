# Implementation Plan: 让只读子会话接着工作（续派工单）

**Branch**: `wychmod/spec-054` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/054-delegation-continuation/spec.md`

## Summary

在 023 的委派链路上补「同一子会话多张工单」：

1. **结构（V21 双轨）**：去掉 `work_orders.child_session_id` 的唯一约束、保留 `child_run_id UNIQUE`、
   新增可空的 `source_work_order_id` 与两条索引。SQLite 走表重建（`DROP TABLE IF EXISTS` 临时表 →
   新表 → `INSERT ... SELECT` → 改名 → 重建索引），PostgreSQL 走
   `DROP CONSTRAINT IF EXISTS` + `ADD COLUMN IF NOT EXISTS`。不回填历史行。
2. **入口（续派）**：`WorkOrderRequest.sourceWorkOrderId` 与 `delegate_task.sourceWorkOrderId`。
   `DefaultDelegationServiceImpl.dispatch` 在幂等重放判定之后分支：
   `resolveContinuation(...)` 校验来源工单（存在性 → 父会话归属 → 主体 → 终态 → 只读 →
   本轮授权覆盖 → 目标一致 → 子会话可用），通过则复用 `source.childSessionId()` 组工单，
   `runWithPermit` 后 `openChildRun` 走 `reopenContinuationSession`（`sessionManager.get(childSessionId)`），
   再由 `AgentService.process(现存子会话, 追问)` 在会话锁内串行追加。
3. **查询（索引 + 端点）**：`DelegationContinuationIndex` 端口由编排服务实现；
   `listContinuationCandidates` 始终以 `workOrderStore.findByParentSessionId` 为事实源，
   运行期 `ConcurrentHashMap<parentSessionId, ContinuationView>` 只做缓存（终态路径维护、512 条上限、启动不预热）；
   Web 端点 `GET /api/v1/sessions/{sessionId}/delegations/continuations`。

**双轨迁移是唯一的存储结构改动；零新增依赖、零新增内置工具。**

## Technical Context

**Language/Version**: JDK 21（源码与字节码锁定 21；不用 record pattern / pattern switch，PMD 6.55 按 17 级解析）

**Primary Dependencies**: 无新增。续派校验与候选派生都是既有类型上的纯内存逻辑

**Storage**: Flyway **V21**（`sqlite/` 与 `postgresql/` 双轨），`ddl-auto=none`，结构唯一权威是迁移脚本

**Testing**: JUnit 5 + AssertJ + Mockito；真实 `AgentService` / `ReActLoop` / `PromptBuilder` / `ToolExecutor`
+ 假 `ProviderService`（记录 messages）；真 SQLite + 真 Flyway 验证 V21

**Target Platform**: 单二进制 fat JAR，Windows / Linux 开发机

**Project Type**: Maven 多模块单体后端（本规格不触碰前端）

**Performance Goals**: 续派只多一次 `work_orders.findById` 与一次会话载入；候选查询为一次
`(parent_session_id)` 索引扫描，索引命中时同量级；无新增网络 / 模型调用

**Constraints**:
- `child_session_id` 去唯一后**必须**保留 `child_run_id` 与 `(parent_run_id, idempotency_key)` 的唯一性
- 并发追问**必须**复用 `AgentService` 的会话锁，禁止第二把会话锁
- 跨线程仍一律 `RuntimeContextSnapshot`；禁 `InheritableThreadLocal`、禁第二个 `TaskDecorator`
- core 不 import tool 类型（`ArchitectureTest` 红线）；工具数量不变
- 不改 023 的三方交集公式、只读硬过滤、配额 / 深度 / 写入门禁；不改 022 交互路由

**Scale/Scope**: 4 个用户故事；1 条迁移 ×2 轨；core 5 个文件（2 新 3 改）+ storage 3 个文件 + tool 1 个 + web 2 个

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章条款 | 本规格的符合性 |
| --- | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ 只用 JDK 21 既有 API（record、`ConcurrentHashMap`、`ReentrantLock` 语义由既有锁提供） |
| II. 自实现 ReAct | ✅ 不触碰 `ReActLoop` / `PromptBuilder` / `ToolExecutor`；续派仍走 `AgentService.process` → 自实现循环 |
| III. Spring AI 只用一半 | ✅ 只给既有 `@Tool` 加一个参数；不引入自动 tool 执行 |
| IV. Provider 显式映射 | ✅ 不涉及 |
| V. Tool 三档且只有一个模块 | ✅ 改动在 `sableos-tool` 既有 `DelegationTools` 内，工具数量不变 |
| VI. 审计 day one 落库 | ✅ 续派子运行按子 `runId` 继续落 `llm_calls` / `tool_invocations`；工单链落 `work_orders` |
| VII. Sandbox 接口先行 | ✅ 续派不绕开沙箱；仍有 023 授权链与 24 节 `Sandbox.enforce` |
| VIII. 范围收敛 | ✅ 只做「同 Agent、只读、已完成工单的追问」，跨 Agent / 异步仍受 023 门禁 |
| IX. 每个 user story 可演示 | ✅ 4 个故事各有独立自动化验收（US1/US2/US3/US4） |

**判定：通过。** 无宪章冲突，Complexity Tracking 为空。

## Project Structure

### Documentation (this feature)

```text
specs/054-delegation-continuation/
├── spec.md              # 本规格
├── plan.md              # 本文件
├── tasks.md             # 任务拆分
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

（不单独产出 `research.md` / `data-model.md` / `contracts/`：不新增独立实体，数据形状只在
`work_orders` 上增一列 `source_work_order_id`，说明写在 spec 的「关键实体」与下表。）

### Source Code (repository root)

```text
sableos-storage/src/main/resources/db/migration/
├── sqlite/V21__work_order_continuations.sql       # 新增：表重建 + 新列 + 新索引
└── postgresql/V21__work_order_continuations.sql   # 新增：DROP CONSTRAINT + ADD COLUMN + 新索引

sableos-core/src/main/java/com/sableos/core/delegation/
├── ContinuationRejectionReason.java   # 新增：续派专用拒绝原因
├── DelegationContinuationIndex.java   # 新增：候选查询端口 + ContinuationView
├── DelegationConflictException.java   # 改：携带续派原因 detail
├── DelegationRejectionReason.java     # 改：新增 CONTINUATION_NOT_ELIGIBLE
├── WorkOrder.java                     # 改：新增 sourceWorkOrderId + 29 参兼容构造
├── WorkOrderRequest.java              # 改：新增 sourceWorkOrderId + 8 参兼容构造 + isContinuation()
├── WorkOrderStore.java                # 改：新增 findByParentSessionId / findByChildSessionId
└── DefaultDelegationServiceImpl.java  # 改：续派分支、复用子会话、候选查询与索引

sableos-storage/src/main/java/com/sableos/storage/
├── WorkOrderEntity.java               # 改：新增 source_work_order_id 列映射
├── WorkOrderRepository.java           # 改：新增两个按会话查询
└── JpaWorkOrderStore.java             # 改：实现新端口方法 + 映射新列

sableos-tool/src/main/java/com/sableos/tool/builtin/
└── DelegationTools.java               # 改：delegate_task 新增可选 sourceWorkOrderId 与描述

sableos-boot/src/main/java/com/sableos/boot/delegation/
└── DelegationConfiguration.java       # 改：把编排实例按续派端口再暴露一次

sableos-web/src/main/java/com/sableos/web/api/
├── WorkOrderApiController.java        # 改：新增续派候选只读端点
└── dto/{ContinuationViewDto,ContinuationListView}.java  # 新增：只读视图

sableos-core/src/test/java/com/sableos/core/delegation/
├── DelegationContinuationTest.java    # 新增：US1~US4 的 9 条端到端用例
└── MemoryWorkOrderStore.java          # 改：实现新查询并保留 sourceWorkOrderId

sableos-storage/src/test/java/com/sableos/storage/
└── WorkOrderContinuationMigrationTest.java # 新增：V21 7 条（含 PG 静态核对）

sableos-tool/src/test/java/com/sableos/tool/builtin/
└── DelegationToolsTest.java           # 改：续派参数 + 描述契约

sableos-web/src/test/java/com/sableos/web/api/
└── WorkOrderApiControllerTest.java    # 改：续派候选端点 200 / 403

sableos-tool/src/test/java/com/sableos/tool/sandbox/
└── ToolSandboxWiringTest.java         # 改：豁免签名随参数更新
```

## 数据形状

```sql
-- V21 之后
work_orders(
  work_order_id        TEXT PRIMARY KEY,
  parent_run_id        TEXT NOT NULL,
  parent_session_id    TEXT NOT NULL,
  child_run_id         TEXT NOT NULL UNIQUE,   -- 保留：每张工单的子运行唯一
  child_session_id     TEXT NOT NULL,          -- 去唯一：同一子会话可对应多张工单
  source_work_order_id TEXT,                   -- 新增：续派来源（首次为 NULL，不回填历史）
  ...
  CONSTRAINT uq_work_orders_parent_idempotency UNIQUE (parent_run_id, idempotency_key)
)
INDEX idx_work_orders_parent_child_session (parent_session_id, child_session_id)
INDEX idx_work_orders_source               (source_work_order_id)
```

一次「首派 + 追问」的行形态：

| work_order_id | child_session_id | child_run_id | source_work_order_id | status |
| --- | --- | --- | --- | --- |
| `wo_A` | `web:u1:agent:wo-wo_A` | `run_1` | NULL | COMPLETED |
| `wo_B` | `web:u1:agent:wo-wo_A`（同） | `run_2`（新） | `wo_A` | COMPLETED |

## 续派口径

```text
dispatch(request):
  requireParentContext / requireEnabled / requireDepth / requireMode   ← 023 不变
  plan = 023 的三方交集授权（interactive / workspace 能力）
  if 幂等键命中 → replay（零副作用）                                    ← 023 不变
  continuation = request.sourceWorkOrderId == null
                   ? null
                   : resolveContinuation(request, parentSession, plan)
       ├ 找不到                       → SOURCE_NOT_FOUND
       ├ parentSessionId 不等         → SOURCE_SESSION_MISMATCH
       ├ 属主不一致                   → SOURCE_OWNER_MISMATCH
       ├ 状态 != COMPLETED            → SOURCE_NOT_COMPLETED
       ├ 快照含非只读工具             → SOURCE_NOT_READ_ONLY
       ├ 本轮交集 ⊉ 来源快照          → SOURCE_GRANT_REVOKED
       ├ 目标 Agent 不一致            → TARGET_PROFILE_MISMATCH
       └ 子会话缺失 / 已归档          → CHILD_SESSION_UNUSABLE
  workspace = continuation == null ? allocateWorkspace(...) : null
  candidate.childSessionId = continuation == null ? 派生 : continuation.childSessionId
  candidate.sourceWorkOrderId = continuation?.sourceWorkOrderId
  createOrGetExisting → runWithPermit → openChildRun
       continuation == null ? createChildSession(...) : sessionManager.get(childSessionId)
  childContext.toolGrant(本轮 effectiveTools)          ← 绝不复用上次快照
  agentService.process(现存子会话, 追问 + 052 模板)     ← 会话锁内 refreshFromStore 后串行追加
```

**为什么续派不分配任务工作区**：来源工单必须是只读的（FR-009），只读工单在 023 里本就不分配工作区；
若并行写入门禁开启，续派同样只允许只读来源，因此「无工作区」与「无写工具」一致，不产生隔离缺口。

## 风险与回退

| 风险 | 处置 |
| --- | --- |
| SQLite 表重建把数据写丢 | 迁移前 `INSERT ... SELECT` 显式列出全部 29 列；`WorkOrderContinuationMigrationTest` 用真 Flyway 从 V20 跑上来并读回历史行（`source` 为 NULL） |
| PostgreSQL 约束名与预期不同 | 用 `DROP CONSTRAINT IF EXISTS`；验收报告写明「不同名需人工核对」的部署前提 |
| 续派把别人历史带进来 | 四道归属校验（父会话 / 主体 / 子会话 / 目标）+ 撤权覆盖校验，全部 fail-closed，用例逐条覆盖 |
| 并发追问丢历史 | 复用 `AgentService` 会话锁；用例用 120ms 慢模型放大覆盖窗口 |
| 候选索引与库不一致 | 查询始终以库视图为准，索引只缓存；用例用「新实例、空索引」证明重启后正确 |
| 旧测试的 `WorkOrder` 29 参构造被破坏 | 保留 29 参重载；`MemoryWorkOrderStore` / 各测试夹具零改动即可编译 |

## 回滚影响

V21 是「去约束 + 加列」的前向迁移：回退代码而不回退库时，旧代码仍能读写 `work_orders`
（多出的 `source_work_order_id` 与两条索引不被引用）；回退库需反向脚本（不在本规格范围，
部署侧按 Flyway 版本回退流程处理）。历史行 `source_work_order_id` 保持 NULL，语义即「首次派工」。
