# Implementation Plan: Web 提问与审批（022-web-interaction-approval）

**Branch**: `022-web-interaction-approval` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/022-web-interaction-approval/spec.md`

## Summary

在 018（流式运行与可信身份底座）和 021（工具授权交集与并发调度）的基础上，为**显式启用交互**的 Web 运行落地「人类在环（Human-in-the-Loop）提问与动作审批」机制：当运行遇到 `ask_user` 结构化提问或需人工审批的写入/外发动作时，**协作式挂起**同一运行（将最小可恢复循环状态快照持久化到 `runs.suspended_state_json` 并落 `run_interactions`），立即**释放虚拟工作线程与 `AgentService` 会话写入锁**，推进运行状态 `RUNNING → WAITING_INPUT` 并发布 `RUN_WAITING` 事件。

等待期间采用**双时钟预算会计**：排队、活跃执行与到达下一等待点前累计消耗默认 60 秒活动预算（恢复绝不重置），已持久化的等人阶段不计入活动预算而按独立可配置等待期限计时；同会话的旧同步 HTTP、管理台固定会话、新 Web 流式入口一律以 `409 Conflict`（沿用 5 字段 `ApiResponse`）拒绝新发消息，CLI `--session <id>` 明确提示同口径忙碌并保持终端交互，且所有拒绝均不建运行、不写消息，同时保留读历史与独立会话执行。审批请求强制通过 `TargetVersionResolver` 绑定经解析的实际目标、配置/资源版本（如 `NotifyChannelView.url + updatedAt` 哈希）、规范化参数哈希与不含秘密的参数摘要；批准后真正执行前再次实时复核取消状态、目标及版本、021 授权与沙箱白名单，任何实质漂移立即令原审批失效并拒绝或发起新审批；同一 `requestId` 上的决定/幂等重放/冲突决定/到期/取消及批准后执行前取消通过乐观锁 CAS + `ReentrantLock` 收敛到唯一结果；重启后保留未到期等待、兼容 017 软归档会话恢复，并对已发往外部但结果未记录的批准动作先做可核验对账、无法确认时标记 `ExecutionOutcome.UNKNOWN` 并停止盲目重放。原同步 HTTP、定时任务等无人值守入口与 CLI 控制台问答完全保持既有契约。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`），受 PMD 6.55 `targetJdk=17` 语法解析约束——允许 Java 17 的 `record` / `sealed`，避免 Java 18–21 新语法（如 record pattern / pattern switch）。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 终版，本特性不升级 Boot 4）、Spring AI `1.1.8` / Spring AI Alibaba `1.1.2.4-security-fix`（只用 Provider 抽象、协议转换与 `@Tool` schema，禁用自动 tool 执行）、Spring Data JPA + Flyway、SQLite JDBC `3.53.4.0`、PostgreSQL `42.7.12`、Picocli `4.7.7`、springdoc `2.8.17` / swagger-ui `5.32.13`、Vue `3.5` + Vite `6` + TypeScript `5.7`（管理台手工执行 `npm ci && npm run build` 产出至 `sableos-web/src/main/resources/static/admin/`）。零新增第三方依赖。

**Storage**: Flyway 双轨迁移 **`V11__run_interactions.sql`**（SQLite + PostgreSQL，承接 018 的 `V8`、019 的 `V9`、020 的 `V10`；`ddl-auto=none`）：新增 `run_interactions` 表（含 `version` 乐观锁与 `execution_outcome` 对账字段），并为 `runs` 扩列 `waiting_request_id`、`suspended_state_json`。SQLite `ALTER TABLE` 仅新增可空列，不使用 `DROP COLUMN` / `ADD CONSTRAINT`。

**Testing**: JUnit 5 + AssertJ + Mockito + `MockMvcBuilders.standaloneSetup` / `@SpringBootTest` + 可注入 `java.time.Clock` + `CountDownLatch`/`CyclicBarrier` 并发竞争门闩 + 真实 SQLite 持久化重启恢复测试 + 假外部通知接收器计数；前端构建检查与浏览器验收。集成用例沿用 `@Tag("integration")`。

**Target Platform**: Linux / Windows / macOS 单机单体部署（fat JAR + 内嵌 Vue 管理台 SPA）。

**Project Type**: Maven 9 模块单体应用（不新增模块）+ 内嵌前端 SPA。

**Performance Goals**:
- 挂起后工作线程与 `AgentService` 条纹会话锁在毫秒级释放，等待中的运行占用零工作线程、零条纹锁。
- 交互提交（`respond`）CAS 判定与状态落库在单机 SQLite WAL 下 P95 ≤ 50ms（不含后续异步 LLM 恢复耗时）。
- 到期清扫器（可配置间隔 + 请求时惰性检查）只扫描 `status='PENDING' AND expires_at <= now` 索引行，零全表扫描。

**Constraints**:
- **`ArchitectureTest` 红线**：`com.sableos.core..` 绝不反向依赖 `provider`/`storage`/`memory`/`tool`/`web`/`cli`/`channel.cli`/`boot`；`InteractionStore`、`TargetVersionResolver`、`InteractionSandboxChecker`、`ActionReconciliationProbe` 等跨模块能力全部以接口落 `sableos-core`（依赖倒置）。
- **唯一 `TaskDecorator`**：继续唯一由 `sableos-boot` 的 `ObservabilityConfig` 注册 `TraceTaskDecorator`（已升级为 `RuntimeContextSnapshot` 传播），不新增第二个 `TaskDecorator`；恢复调度使用 `RuntimeContextSnapshot` 显式跨线程传播 `TraceContext`/`ProfileContext`/`ToolExecutionContext`/`PrincipalContext`/`RunContext`，绝不使用 `InheritableThreadLocal`。
- **JDK 21 虚拟线程锁纪律**：绝不在 `synchronized` 内做 JDBC / HTTP / LLM / 文件 / 门闩等阻塞调用；状态协调与会话写入统一使用条纹 `ReentrantLock`。
- **唯一 JPA 扫描根**：`SableOsRuntime`（`sableos-cli`）继续唯一持有 `@EnableJpaRepositories("com.sableos.storage")` 与 `@EntityScan("com.sableos.storage")`。
- **5 字段响应信封与安全卫生**：全部新增 REST 端点（含 `401`/`403`/`409`）严格输出 5 字段 `ApiResponse`（无 `@JsonInclude(NON_NULL)`）；日志中所有用户可控文本先走 `SensitiveDataSanitizer.sanitizeForLog(...)`（末尾保持 `String.replaceAll("[\r\n]", "_")` 形态通过 findsecbugs）；审批摘要绝不泄露密钥/凭据。
- **沙箱不变量**：批准绝不扩大或绕过 `Sandbox`；`ToolSandboxWiringTest` 保持全部内置涉外 `@Tool` 首行 `sandbox.enforce(...)` 纪律（若扩展 `InteractionTools.askUser` 签名须同步更新 `EXEMPTIONS` 精确签名）。

**Scale/Scope**: 新增 1 组 Flyway `V11` 双轨脚本 + 1 张表 + 2 个 `runs` 列；`sableos-core` 新增 `com.sableos.core.interaction` 包与 `ReActLoop`/`AgentService`/`RunCoordinator` 挂起恢复协作；`sableos-tool` 新增 Web 感知交互分派、通知/涉外目标版本解析器与工具审批前置钩子；`sableos-web` 新增 2 个交互 REST 端点、流式显式开关与全入口 `409` 忙碌语义；`sableos-channel-cli` 接入同会话忙碌提示；前端新增会话内 Q&A 与审批抽屉组件。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

### Phase 0 前置核查（Pre-Design）

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ | 锁定 JDK 21 + Spring Boot 3.5.16，沿用现有 9 模块不新增模块，恢复异步执行走虚拟线程，严格遵守 PMD `targetJdk=17` 语法边界 |
| II. 自实现 ReAct | ✅ | 挂起检查点、状态快照 `SuspendedRunState` 与从检查点恢复循环全部由 `sableos-core` 的 `ReActLoop` 自实现，不依赖 Spring AI Agent 抽象 |
| III. Spring AI 只用一半 | ✅ | 继续保持 `internalToolExecutionEnabled(false)` 与 `ToolSchemaAdapter.call()` 拒绝执行；所有工具（含经批准工具）唯一由 `ReActLoop` + `ToolExecutor` 调度 |
| IV. Provider 显式映射 | ✅ | 恢复运行时仍按 `ProfileRegistry` + 显式 provider 映射调用 `ProviderService`，无任何类型扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ | 不拆分 `sableos-tool`；交互工具扩展、目标版本解析适配器均落在既有 `sableos-tool`，领域契约落 `sableos-core` |
| VI. 审计 day one 落库 | ✅ | 问题、审批请求、操作者、决定、目标版本与执行结果落库 `run_interactions`，实际模型/工具执行及拒绝仍落 `llm_calls` / `tool_invocations` 并关联原 `run_id` |
| VII. Sandbox 接口先行 | ✅ | 批准后执行前再次核对沙箱策略，工具方法体首行 `sandbox.enforce(...)` 原封不动；批准绝不放宽白名单，不使用 `SecurityManager` |
| VIII. 范围收敛 | ✅ | 仅实现单次运行内的提问与单人授权审批；组织审批流、多级会签、代理审批、租户治理均明确排除在外（仅预留 `eligible_roles_json` 扩展字段） |
| IX. 每个 US 可演示 | ✅ | US-1（跨 60 秒壁钟答复继续原运行 + 跨入口 409 忙碌）与 US-2（审批/拒绝/目标漂移失效/并发竞争/重启与未知结果对账）均有独立可运行验收用例 |

### Phase 1 详细设计复核（Post-Design）

| 核查项 | 复核结论 | 依据 |
| --- | --- | --- |
| Memory 是否与 Session 合并？ | ✅ 未合并 | `SuspendedRunState` 仅存运行循环控制帧与待处理工具调用，`sessions` 沿用 017/018 历史结构，`MemoryService` / `MEMORY.md` 零改动 |
| Tool 是否被拆成多模块？ | ✅ 未拆分 | 仍唯一为 `sableos-tool`；新增 `RunAwareUserInteraction` 与内置 `TargetVersionResolver` 实现均在 `sableos-tool` 内 |
| Agent 目录是否被当成 Tool？ | ✅ 未混淆 | `ContextLoader` / `AgentLoader` 不受影响；恢复前实时重查 `ProfileRegistry` |
| 是否启用了 Spring AI 自动 tool 执行？ | ✅ 已禁用 | 审批拦截与批准后重检均在 `ReActLoop` / `ToolExecutor` 控制平面完成，Provider 层零工具执行权 |
| 挂起是否释放了虚拟线程与会话锁？ | ✅ 已释放 | 挂起通过持久化 `runs.suspended_state_json` + 立即退出 `ReActLoop` 释放线程与 `AgentService` 条纹锁；恢复由新虚拟线程重入锁并延续写入次序 |
| 审批是否可能绕过沙箱或覆盖目标变更？ | ✅ 已阻断 | 批准后执行前强制顺序核验：取消状态 → `TargetVersionResolver` 实际目标/版本/参数哈希 → 021 `ToolAuthorizationService` → `Sandbox` 预检与工具首行 `sandbox.enforce` |
| 扩展 `InteractionTools.askUser` 是否破坏 `ToolSandboxWiringTest`？ | ⚠️ 需同步维护 | `InteractionTools.askUser` 增加可选参数 `options` / `allowNote` 时，须同步更新 `ToolSandboxWiringTest.EXEMPTIONS` 中的精确方法签名（见 Complexity Tracking） |

**Verdict**: PASS（无宪章违背；唯一需注意的既有测试豁免同步与 018 最小权限扩展说明均已登记于 Complexity Tracking）。

## Project Structure

### Documentation (this feature)

```text
specs/022-web-interaction-approval/
├── spec.md                              # 已存在（本阶段只读）
├── plan.md                              # 本文件
├── research.md                          # Phase 0 技术决策（D-01 ~ D-09）
├── data-model.md                        # Flyway V11 双轨 DDL、实体、状态机与审计关联
├── quickstart.md                        # TC-022-01 ~ TC-022-06、并发门闩与重启验收手册
└── contracts/
    ├── interaction-core.md              # com.sableos.core.interaction.*、ReActLoop 挂起恢复与事件负载契约
    └── web-interaction-api.md           # REST/SSE 交互端点、409 忙碌契约、401/403 审批权限与 Vue 抽屉契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── interaction/
│   ├── InteractionType.java             # 新增：QUESTION / APPROVAL
│   ├── InteractionStatus.java           # 新增：PENDING / ANSWERED / APPROVED / DENIED / EXPIRED / CANCELLED
│   ├── ExecutionOutcome.java            # 新增：NONE / CONFIRMED / UNKNOWN
│   ├── InteractionDecisionType.java     # 新增：ANSWER / APPROVE / DENY
│   ├── InteractionQuestionPayload.java  # 新增：结构化问题（prompt / options / allowNote / noteLabel）
│   ├── ResolvedTarget.java              # 新增：解析后的实际目标、版本、规范化参数哈希与无密摘要
│   ├── TargetVersionResolver.java       # 新增：SPI 接口（按工具名与入参实时解析实际目标与配置/资源版本）
│   ├── CompositeTargetVersionResolver.java # 新增：按工具名路由具体解析器并提供安全兜底哈希
│   ├── InteractionSandboxChecker.java   # 新增：执行前沙箱预检接口（由 sableos-tool 桥接 Sandbox）
│   ├── ActionReconciliationProbe.java   # 新增：重启后已发往外部动作的可核验证据对账接口
│   ├── RunInteraction.java              # 新增：等待请求与决定聚合不可变 record（含 version 乐观锁与执行阶段）
│   ├── InteractionDecision.java         # 新增：提交决定请求值对象（decision / selectedOption / answerText / note）
│   ├── InteractionRespondResult.java    # 新增：提交结果（interaction / idempotentReplay / runStatus / resumed）
│   ├── InteractionPolicy.java           # 新增：需审批工具集合、等待时限、目标漂移策略、审批角色策略
│   ├── InteractionStore.java            # 新增：核心持久化契约（含乐观锁 CAS、到期查询、重启对账查询）
│   ├── InteractionService.java          # 新增：挂起建单、鉴权与 CAS 决定、到期清扫、取消联动、重启恢复协调
│   ├── SuspendedRunState.java           # 新增：runs.suspended_state_json 序列化模型（迭代位/待执行工具/累计活跃时长/Grant快照）
│   ├── RunSuspendSignal.java            # 新增：协作式挂起控制信号（由 ToolExecutor 透传至 ReActLoop）
│   ├── SessionBusyException.java        # 新增：会话处于 WAITING_INPUT 忙碌异常（Web -> 409，CLI -> 提示不退出）
│   └── InteractionConflictException.java # 新增：决定冲突 / 已过期 / 已取消冲突异常（Web -> 409）
├── security/
│   └── AccessAuthorizer.java            # 修改：扩展 requireInteractionRespondAccess(...)（校验运行可见性 + 可答复/可审批身份）
├── run/
│   ├── RunRecord.java                   # 修改：追加 waitingRequestId / suspendedStateJson（保留兼容构造重载）
│   ├── RunStore.java                    # 修改：追加 markWaiting / resumeFromWaiting / findWaitingBySessionId / findRunningWithUnknownOutcome
│   ├── RunContext.java                  # 修改：追加 interactiveEnabled / activeElapsedMs / interactionPolicy（兼容既有入口默认为 false）
│   └── RunCoordinator.java              # 修改：集成双时钟活动预算（暂停/续算不重置）、同会话忙碌检查、挂起释放与恢复调度、取消联动关闭 PENDING
├── react/
│   └── ReActLoop.java                   # 修改：支持协作式挂起返回 SuspendedRunState 与 resume(...) 从检查点续跑（执行前复核目标版本/021授权/沙箱/取消）
├── tool/
│   └── ToolExecutor.java                # 修改：透传 RunSuspendSignal；交互模式下对需审批工具触发审批拦截；提供批准后重检与 DISPATCHING/CONFIRMED 执行闭环
└── agent/
    └── AgentService.java                # 修改：锁内校验 SessionBusyGuard；支持挂起态落库后立即释放条纹锁；支持 resume(...) 沿用同一会话条纹锁次序

sableos-tool/src/main/java/com/sableos/tool/
├── interaction/
│   ├── UserInteraction.java             # 修改：追加 default askStructured(prompt, options, allowNote) 兼容既有 ask(String)
│   ├── ConsoleUserInteraction.java      # 修改：覆写 askStructured 在终端展示选项并继续读行（CLI 回归零破坏）
│   ├── UnsupportedUserInteraction.java  # 保持：无人值守入口快速抛 UnsupportedOperationException
│   └── RunAwareUserInteraction.java     # 新增：Servlet Web 装配——交互运行抛 RunSuspendSignal，非交互入口委托 UnsupportedUserInteraction 快速失败
├── builtin/
│   └── InteractionTools.java            # 修改：ask_user 扩展可选 options / allowNote 参数并路由 askStructured
└── approval/
    ├── NotifyTargetVersionResolver.java # 新增：读取 live NotifyChannelStore 解析实际 URL 与 updatedAt+config 哈希
    ├── HttpTargetVersionResolver.java   # 新增：解析 http_post/http_get/web_fetch 目标与参数哈希
    ├── FileTargetVersionResolver.java   # 新增：解析 write_file/edit_file 路径与文件版本哈希
    ├── ShellTargetVersionResolver.java  # 新增：解析 shell_exec 工作目录与命令哈希
    └── SandboxInteractionChecker.java   # 新增：实现 core 的 InteractionSandboxChecker，对批准动作做执行前沙箱预检

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V11__run_interactions.sql     # 新增：run_interactions 表 + ALTER TABLE runs (waiting_request_id, suspended_state_json)
│   └── postgresql/V11__run_interactions.sql # 新增：PostgreSQL 等价 DDL
└── java/com/sableos/storage/
    ├── RunEntity.java                   # 修改：映射 waiting_request_id / suspended_state_json
    ├── RunRepository.java               # 修改：追加条件 CAS（RUNNING->WAITING_INPUT、WAITING_INPUT->RUNNING）与按 sessionId 查等待运行
    ├── JpaRunStore.java                 # 修改：实现 RunStore 新增方法
    └── interaction/
        ├── RunInteractionEntity.java    # 新增：run_interactions 表 JPA 映射（Persistable<String> + version 列）
        ├── RunInteractionRepository.java # 新增：乐观锁 CAS UPDATE、按 runId/status/expiresAt 查询、执行阶段更新
        └── JpaInteractionStore.java     # 新增：InteractionStore 实现

sableos-web/src/main/java/com/sableos/web/
├── GlobalExceptionHandler.java          # 修改：新增 SessionBusyException(409) 与 InteractionConflictException(409) 统一 5 字段信封映射
└── api/
    ├── RunApiController.java            # 修改：StartRunRequest 增加 interactive 显式开关；新增 GET /api/v1/runs/{runId}/interactions 与 POST /api/v1/interactions/{requestId}/respond
    ├── SessionApiController.java        # 修改：旧同步 POST /{id}/messages 在等待期返回 409（不建运行、不写消息）；读历史保持可用
    ├── AgentApiController.java          # 修改：固定管理台会话 POST /{name}/session/messages 在等待期返回 409；读固定会话保持可用
    ├── AgentCallExecutor.java           # 修改：进入同步执行前与锁内透传 SessionBusyException（不吞为 500/504）
    └── dto/
        ├── StartRunRequest.java         # 修改：追加可选 Boolean interactive（默认 false）与可选 Integer waitTimeoutSeconds
        ├── RunInteractionView.java      # 新增：问题/审批请求对外视图（含无密摘要、解析后目标、版本、状态、到期时间）
        ├── RespondInteractionRequest.java # 新增：提交答复/批准/拒绝请求体
        └── RespondInteractionView.java  # 新增：提交结果视图（含 idempotentReplay 与 runStatus）

sableos-channel-cli/src/main/java/com/sableos/channel/cli/
└── CliChannel.java                      # 修改：捕获 SessionBusyException，输出同口径忙碌原因并保持 REPL 交互（不新建运行/消息）

sableos-boot/src/main/java/com/sableos/boot/
├── tool/ToolConfiguration.java          # 修改：Servlet Web 装配 RunAwareUserInteraction；注册各内置 TargetVersionResolver 与 SandboxInteractionChecker
├── interaction/InteractionProperties.java # 新增：sableos.interaction.* 配置绑定（default-wait-timeout / max-wait-timeout / approval-required-tools / approver-roles / reprompt-on-target-drift / expiry-sweep-interval）
├── interaction/InteractionConfiguration.java # 新增：装配 InteractionStore / InteractionService / InteractionExpiryScheduler / InteractionStartupReconciler
└── resources/application.yaml           # 修改：新增 sableos.interaction.* 默认配置

sableos-web/src/main/frontend/src/
├── api/endpoints.ts                     # 修改：+listRunInteractions / respondInteraction；stream* 支持 interactive 参数
├── api/sse.ts                           # 修改：识别 RUN_WAITING / RUN_RESUMED 事件，更新交互等待态与恢复态
├── types/api.ts                         # 修改：+RunInteractionView / RespondInteractionRequest / RespondInteractionView
├── components/InteractionDrawer.vue     # 新增：结构化提问（单选/补充说明）与动作审批（目标/版本/无密摘要/批准/拒绝）交互面板
├── pages/SessionsPage.vue               # 修改：增加交互模式显式开关、等待中禁用同会话重复发送（展示 409 提示）、接入 InteractionDrawer
└── pages/AgentDetailPage.vue            # 修改：固定会话页签接入交互开关、忙碌提示与 InteractionDrawer
sableos-web/src/main/resources/static/admin/** # 前端手工构建产物入库
```

**Structure Decision**: 严格保持既有 9 个 Maven 模块不扩容，遵循依赖倒置原则：`sableos-core` 承载纯 Java 交互状态机、双时钟预算、挂起快照与 SPI 接口（零 Spring Web / JPA / tool 依赖）；`sableos-tool` 负责 `ask_user` 扩展、渠道感知分派与实际目标版本解析（读取 `NotifyChannelStore` 与 `Sandbox`）；`sableos-storage` 承接 Flyway `V11` 与乐观锁 CAS 存储；`sableos-web` 与 `sableos-channel-cli` 分别承担 REST/SSE/Vue 交互交付与终端忙碌提示；`sableos-boot` 负责统一配置与装配，并保持 `SableOsRuntime` 唯一 JPA 扫描所有权及 `ObservabilityConfig` 唯一 `TaskDecorator`。

## Complexity Tracking

| Violation | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| 持久化挂起快照 `runs.suspended_state_json` + 异步重新调度恢复（而非在虚拟线程中 `CompletableFuture.get()` 阻塞等待） | `spec.md` FR-002 / TC-022-01 / TC-022-06 强制要求：等待期间释放同步请求与会话写入锁（让其他会话正常执行），且进程重启后未过期等待可继续恢复 | 阻塞虚拟线程等待会长期占用 `AgentService` 条纹锁（冻结同条纹 1/64 的其他会话），且 JVM 重启后内存栈与 Future 全部丢失，无法满足重启恢复判据 |
| 同步更新 `ToolSandboxWiringTest.EXEMPTIONS` 中的 `InteractionTools.askUser` 方法签名 | FR-001 要求结构化问题支持选项与补充说明；`ask_user` 本身不产生文件/进程/网络动作，仍无需过 `Sandbox`，但 `ToolSandboxWiringTest` 以完整字节码方法签名精确匹配豁免表 | 另建第二个工具 `ask_user_structured` 会割裂 CLI 与 Web 的工具词表，增加模型误选成本，并破坏 `ask_user` 统一语义 |
| 执行外部批准动作前落中间态 `execution_outcome = 'UNKNOWN'` + 启动期可核验对账 | FR-007 / TC-022-06 强制要求：进程在批准动作已发出但结果未落库时崩溃重启，绝不能盲目二次执行，必须对账或在无法确认时报告结果未知 | 仅在执行完成后写单条审计行无法区分「崩溃在发送前」与「崩溃在发送后」，重启时要么漏执行要么重复发送外部通知 |
