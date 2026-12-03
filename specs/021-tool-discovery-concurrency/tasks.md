# Tasks: 工具按需发现、授权与只读并行（021）

**Input**: Design documents from `/specs/021-tool-discovery-concurrency/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md

**Tests**: 规格 H5 与 TC-021-01～04 要求每个可由机器判定的必验断言都有自动化测试。本清单包含这些测试。

**Organization**: 按三个用户故事拆分。US1（P1）执行期授权交集与 DENIED 审计；US2（P2）按需发现与会话隔离；US3（P3）只读并行、写入屏障与取消门禁。

## Format: `[ID] [P?] [Story] Description`

## Phase 1: Setup

- [X] T001 核对 018/019/020 基线：`RunContext` 五份上下文快照、`ToolExecutor` 唯一执行出口、`Session.appendToolResult(toolCallId, ...)`、V8 `tool_invocations` 三列已存在
- [X] T002 确认 `com.sableos.core..` 不依赖其他模块；全部新契约落 `com.sableos.core.tool` / `com.sableos.core.profile`

## Phase 2: Foundational

- [X] T003 [P] `SideEffectClass`、`ToolExecutionAttributes`（构造不变量）、`ToolAttributes` 注解、`SableTool.executionAttributes()` 默认 UNKNOWN
- [X] T004 [P] `ToolGrant`（三权分离 + `fromProfile`/`effectiveFor`/`narrowDirect`/`revoke`）、`ToolDenialReason`、`ToolAuthorizationDecision`、`EffectiveToolScope`
- [X] T005 [P] `ToolCatalog.isAvailable` / `findAll` 默认方法；`ToolRegistry` 运行期 `setAvailable` / `unregister`
- [X] T006 [P] `SessionToolDiscoveryState`（按 sessionId 分桶、容量上限、无 synchronized）
- [X] T007 [P] `ToolInvocationAuditor` 十参默认方法 + `JpaToolInvocationAuditor` 覆写（复用 V8 三列）

## Phase 3: User Story 1 - 执行权限交集（P1）

- [X] T008 `ToolAuthorizationService` 接口与 `DefaultToolAuthorizationService`（固定判定顺序、三权分离、发现不赋执行权）
- [X] T009 `ToolExecutor` 执行前授权裁决：拒绝零调用、`execution_mode=DENIED`、`[DENIED:<reason>]` 原因码；旧两参/三参构造保留
- [X] T010 `RunContext.toolGrant` / `narrowToolGrant`（AtomicReference，运行期撤权原子收窄）
- [X] T011 `AgentLoader` 解析可选 `tool_discovery` 段（缺省消失、enabled=false 忽略、去重保序、常用优先）
- [X] T012 boot 装配：`ToolAuthorizationService`、`SessionToolDiscoveryState` bean，`ToolExecutor` 注入授权
- [X] T013 [P] `ToolAuthorizationServiceTest`：UNKNOWN_TOOL / PROFILE_NOT_DECLARED / RUN_GRANT_DENIED / TOOL_REVOKED / TOOL_UNAVAILABLE 与放行
- [X] T014 [P] `ToolAuthorizationEndToEndTest`：真实装配下未声明工具零执行 + DENIED 审计
- [X] T015 [P] `ToolInvocationAuthorizationAuditTest`：十参契约 DENIED 与旧七参兼容
- [X] T016 [P] `AgentLoaderToolDiscoveryTest`：frontmatter 四种情形

## Phase 4: User Story 2 - 按需发现（P2）

- [X] T017 `DiscoveryTools`（`discover_tools`）：授权过滤候选、名称/描述匹配、limit 钳制、只写当前会话
- [X] T018 `PromptBuilder` 可见工具过滤（`visibleToolsForPrompt`，未启用发现时保原序）
- [X] T019 `ToolRegistry.registerAnnotated` 反射解析 `@ToolAttributes`
- [X] T020 [P] `DiscoveryToolsTest`：名称/描述命中、未授权零泄露、会话隔离、非法入参
- [X] T021 [P] `ToolAttributesClassificationTest`：全量 17+1 工具分类、MCP 默认 UNKNOWN、构造不变量
- [X] T022 [P] `MemoryToolsAttributesTest`（`sableos-memory`）：recall 只读并行 / save 写串行
- [X] T023 `ToolSandboxWiringTest` EXEMPTIONS 补录 `DiscoveryTools.discoverTools` 与方法数下限 13

## Phase 5: User Story 3 - 只读并行（P3）

- [X] T024 `ToolBatchPlan`：连续只读合并并行批、写/未知/不可用串行屏障、孤立只读退化串行
- [X] T025 `ParallelToolDispatcher`：有界 Semaphore + 虚拟线程、三道门禁检查、RuntimeContextSnapshot 显式传播、原序回填、取消唤醒
- [X] T026 `ReActLoop` 接入调度器：结果按原序 `appendToolResult`、haltedEarly 时不再发起下一轮
- [X] T027 `ToolParallelProperties`（`sableos.tool.parallel.max-concurrency`，默认 4，启动期校验）+ application.yaml
- [X] T028 boot 装配 `ParallelToolDispatcher` 并注入 `ReActLoop`
- [X] T029 [P] `ParallelToolDispatcherTest`：CountDownLatch 真实重叠、屏障顺序、取消后第 3 项零启动
- [X] T030 [P] `ParallelDispatcherWiringTest`：ReActLoop 回填 toolCallId、取消后不再发起下一轮

## Phase 6: Polish

- [X] T031 [P] 全量 `mvn spotless:apply` + `mvn -B clean verify` 全绿
- [X] T032 回填 `acceptance-report.md` 并更新 `spec.md` 状态与 `ROADMAP-018-034.md` 勾选
- [X] T033 更新 `AGENTS.md` §10 B 索引与 C 硬约定（授权交集、发现、并行屏障、门禁）
