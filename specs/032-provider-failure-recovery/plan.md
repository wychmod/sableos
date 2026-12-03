# Implementation Plan: 模型故障按原因恢复（032-provider-failure-recovery）

**Branch**: `032-provider-failure-recovery` | **Date**: 2026-12-03 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/032-provider-failure-recovery/spec.md`, cross-feature architecture baseline (`018`–`034`), and finalized contracts from `018` (`live-run-events`), `019` (`context-budget`), `020` (`provider-message-capabilities`), `022` (`web-interaction-approval`).

## Summary

在保持底层 `ProviderService`「显式路由 + 单次尝试 + 禁用自动工具执行」基线不变的前提下，在 `sableos-core` 的 `ReActLoop` 模型步骤层引入受控的 **`ProviderRecoveryCoordinator`**，按确定性故障分类（`RATE_LIMIT`、`CONTEXT_TOO_LONG`、`OUTPUT_TRUNCATED`、`UNRECOVERABLE`）执行**每受影响模型步骤至多 1 次**（显式开启、可配置）有界恢复：

1. **故障分类（`ProviderErrorClassifier`）**：在 `sableos-provider` 为 OpenAI 兼容、DashScope 与 Mock 建立确定性 HTTP 状态码 / 错误码 / `FinishReason` 映射；鉴权（401/403）、参数/Schema 错误（400 非超长）、配额欠费、5xx 与未知/不可确认状态统一归 `UNRECOVERABLE` 并立即退出，**不做跨 Provider 自动切换**。
2. **受控限流等待（`RATE_LIMIT`）**：按安全优先级解析 `Retry-After` / 上游限流重置提示（缺失时遵循部署策略 `BOUNDED_WAIT` 或 `FAIL_FAST`），通过注入 `Clock` 校验「等待时长 + 最小执行余量 ≤ 剩余活动预算」与 `maxWait` 上限；超预算立即拒绝且 **0 等待、0 追加调用**。等待过程由基于 `ReentrantLock + Condition` 与 `CancellationToken` 的虚拟线程安全 `RecoverySleeper` 执行（严禁 `synchronized`），取消时即时唤醒并终止重试。
3. **上下文超长压缩（`CONTEXT_TOO_LONG`）**：复用 019 `PromptBuilder.buildWithBudget(session, profile, aggressivePolicy)` 执行一次有界激进裁剪（工具结果引用化 + 可选 `SessionSummarizer` 摘要，保留当前任务目标与完整工具调用配对、绝不写长期记忆）；若必需内容超窗或压缩未能严格缩小输入，立即报 `CONTEXT_BUDGET_EXCEEDED`，**重复发送超限输入次数严格为 0**。
4. **输出截断续写与残缺工具拦截（`OUTPUT_TRUNCATED`）**：仅对 `FinishReason.LENGTH` 且为**纯文本非空、零工具调用、无残缺工具片断**的响应执行至多一次步骤内续写，并通过 `ContinuationDeltaDeduplicator` 仅推送净新增流式文本，杜绝已流式展示内容重复；任何带 `FinishReason.LENGTH` 的工具调用或非法 JSON 参数一律拒绝执行（残缺工具调用执行数 = 0），无法安全恢复时以未完成终态（`partialOutputIncomplete = true`）收敛。
5. **步骤级作用域、逐次审计与唯一终态**：恢复严格限定在受影响的单个 ReAct 模型步骤内，复用 `Session` 中前序轮次已记录的工具结果，保证已完成的文件写入与通知投递严格只执行一次；每次模型尝试通过 Flyway `V19`（`llm_calls.failure_category` / `recovery_action`，联动 V8 `run_id`/`attempt_index` 与 V10 `finish_reason`）不可变落库；恢复进度以非终态 `RunEventType.RECOVERY_STAGE` 上报，整次运行始终只产出一条 018 `RUN_TERMINAL`。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）；源码语法同时遵守 PMD 6.55 `targetJdk=17` 约束（允许 `record`、`sealed` 与 `instanceof` 模式变量，禁用 Java 18–21 语法如 switch 模式匹配、record pattern、未命名变量 `_`）。

**Primary Dependencies**: Spring Boot `3.5.16`（EOL 锁版本，本特性不升级 Boot 4）、Spring AI `1.1.8`、Spring AI Alibaba `1.1.2.4-security-fix`、Spring Data JPA + Flyway、Jackson（`ObjectMapper` 用于工具参数 JSON 完整性校验）、SLF4J + Logback。**零新增第三方依赖**。

**Storage**: SQLite（默认，JDBC `3.53.4.0`）与 PostgreSQL（`42.7.12`）双轨迁移；`ddl-auto=none`。本特性占用跨功能基线分配的 Flyway **`V19__llm_calls_recovery.sql`**，在 `llm_calls` 表追加 2 个可空列 `failure_category` 与 `recovery_action`（与 V8 `run_id`/`attempt_index`、V10 `cache_read_tokens`/`cache_write_tokens`/`finish_reason` 协同）。

**迁移发布顺序**：两轨 V19 须在 [030 的 V18](../030-agent-preflight-run/data-model.md) 已部署或随同一版本部署时启用。032 的模型恢复逻辑可独立验收。

**Testing**: JUnit 5 + AssertJ + Mockito + 受控 `Clock`（可推进测试时钟）+ 本地 JDK `HttpServer` OpenAI/DashScope 协议桩 + 隔离 SQLite 临时数据库重启对账测试。集成冒烟与重启测试使用 `@Tag("integration")`。

**Target Platform**: Linux / Windows / macOS 单机（单二进制 fat JAR + 虚拟线程运行时）。

**Project Type**: Maven 多模块单体（沿用既有 9 模块，**不新增 Maven 模块**）。

**Performance Goals**:
- 故障分类与策略判定为纯内存确定性计算（< 1ms），不产生额外 I/O；
- 限流等待通过 `Condition.awaitNanos` + `CancellationToken` 回调实现，取消唤醒延迟 < 10ms，绝不钉住 JDK 21 虚拟线程载体；
- `ContinuationDeltaDeduplicator` 仅缓冲不超过 `maxOverlapChars`（默认 128 字符）的前缀重叠窗口，稳态零额外延迟。

**Constraints**:
- `ArchitectureTest` 红线：`com.sableos.core..` 不得反向依赖 `provider` / `storage` / `memory` / `tool` / `web` / `cli` / `channel.cli` / `boot`；所有跨模块契约定义于 `com.sableos.core.recovery` / `com.sableos.core.provider`，由 `sableos-provider` / `sableos-storage` 实现（依赖倒置）；模块切片 `com.sableos.(*)..` 无环；禁止 `java.util.logging`。
- **Spring AI 只用一半（原则 III）**：`ProviderChatModelFactory` 保持 `RetryTemplate.maxAttempts(1)` 与 `internalToolExecutionEnabled(false)`；`ToolSchemaAdapter.call()` 继续无条件抛 `IllegalStateException`；恢复与重试完全由 `sableos-core` 编排。
- **并发与上下文传播（AGENTS §5.2）**：严禁在 `synchronized` 内执行等待、HTTP/LLM、JDBC 或文件 I/O；严禁使用 `InheritableThreadLocal` 或依赖 Logback MDC 继承；`ProviderAttemptContext` 采用普通 `ThreadLocal` 并由 `try-with-resources` 恢复原值；全容器仅保留 `ObservabilityConfig` 唯一一个 `TaskDecorator`。
- **日志与事件卫生（AGENTS §5.3）**：所有写入 `error_message`、`RECOVERY_STAGE` 载荷及日志的上游错误文本必须经 `SensitiveDataSanitizer` 脱敏并保持 `String.replaceAll("[\r\n]", "_")` 形态通过 findsecbugs；不改动 5 字段 `ApiResponse` 信封。
- **零回归默认开关**：`sableos.provider.recovery.enabled` 默认 `false`（显式 opt-in 开启，满足 FR-001「受明确开启条件约束」且对既有 001–031 单次尝试回归用例零破坏）；开启后默认 `max-recoveries-per-step = 1`。

**Scale/Scope**:
- 新增 `com.sableos.core.recovery` 包（核心值对象、策略、分类 SPI、等待 SPI、去重过滤器、协调器）；
- `sableos-provider` 新增 `SpringAiProviderErrorClassifier` 并在 `SpringAiProviderServiceImpl` 接入失败/截断分类与逐次审计；
- `sableos-storage` 新增 Flyway `V19` 双轨迁移脚本并扩展 `LlmCall` / `JpaLlmCallAuditor` / `JpaRunAuditReader`；
- `sableos-boot` 新增 `ProviderRecoveryProperties` 并在 `ProviderConfiguration` / `ReactConfiguration` 完成装配；
- 无新增 Web 端点或前端页面（直接复用 018 SSE 事件流 `RECOVERY_STAGE` 与 `GET /api/v1/runs/{runId}` / 审计对账视图）。

## Constitution Check

*GATE: Evaluated before Phase 0 research and re-checked after Phase 1 design.*

| 原则 | Phase 0 前置判定 | Phase 1 复核判定 | 依据与设计落点 |
| --- | :---: | :---: | --- |
| I. JDK 21 + Spring Boot 3.x 单体 | ✅ PASS | ✅ PASS | 锁定 JDK 21 + Boot 3.5.16，遵循 PMD `targetJdk=17` 语法边界；不新增 Maven 模块，不引入外部中间件；等待逻辑用 `ReentrantLock + Condition` 适配虚拟线程 |
| II. 自实现 ReAct 循环 | ✅ PASS | ✅ PASS | 恢复与重试完全由 `sableos-core` 的 `ReActLoop` + `ProviderRecoveryCoordinator` 控制，不依赖 Spring AI Agent 抽象或隐式 `RetryTemplate`；模型步骤内消息与工具累积完全可控可审计 |
| III. Spring AI 只用一半 | ✅ PASS | ✅ PASS | `ProviderChatModelFactory` 保持 `maxAttempts=1` 与 `internalToolExecutionEnabled(false)`；`ToolExecutor` 仍是唯一工具调度口；`OUTPUT_TRUNCATED` 残缺工具调用在进入 `ToolExecutor` 前即被拦截（0 次执行） |
| IV. Provider 显式映射 | ✅ PASS | ✅ PASS | `ProviderChatModelFactory` 显式 `name -> ChatModel` 映射表与 `ProvidersProperties` 白名单原封不动；故障恢复严格针对当前选定 Provider 重试，**不做跨 Provider 自动切换**，无类型扫描 |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | ✅ PASS | 不触碰 `sableos-tool` 模块拆分，不引入新工具模块；恢复核心全部落于 `sableos-core` |
| VI. 审计 day one 落库 | ✅ PASS | ✅ PASS | 每次原尝试、摘要辅助尝试与恢复尝试均独立 append-only 写入 `llm_calls`（含 `run_id`、`attempt_index`、`finish_reason`、`failure_category`、`recovery_action`、`usage`、`duration_ms`），重启后按 `run_id` 可精确对账 |
| VII. Sandbox 接口先行 | ✅ PASS | ✅ PASS | 不绕过 `Sandbox`；且步骤级恢复绝不重放已通过沙箱执行完成的历史工具动作 |
| VIII. 范围收敛：核心运行时内核 | ✅ PASS | ✅ PASS | 聚焦单步受控故障恢复；跨 Provider 自动切换、定时任务整次重跑、外部动作重试及企业治理均明确排除在 032 之外；`ProviderErrorClassifier` 位于 `sableos-core` 满足依赖倒置 |
| IX. 每个 US 可演示 | ✅ PASS | ✅ PASS | US1（`TC-032-01` / `TC-032-02`）与 US2（`TC-032-03` / `TC-032-04`）均具备受控时钟 + 协议桩 + 隔离 SQLite 的独立可复现自动化验收与 Demo 流程 |

**Verdict**: **PASS**（全部 9 项原则前后两次门禁均通过，无未解决偏离）。

## Project Structure

### Documentation (this feature)

```text
specs/032-provider-failure-recovery/
├── spec.md                                 # 已定稿需求规格（只读，不修改）
├── plan.md                                 # 本文件（实施计划与门禁核查）
├── research.md                             # Phase 0 决策记录（D-01 ~ D-08）
├── data-model.md                           # V19 双轨迁移、实体与恢复状态机
├── quickstart.md                           # TC-032-01 ~ TC-032-04 实跑与验证指南
└── contracts/
    ├── recovery-core.md                    # com.sableos.core.recovery.*、审计、事件与配置契约
    └── provider-error-mapping.md           # OpenAI / DashScope / Mock 故障映射、Retry-After 与截断安全契约
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── recovery/                               # 新增包：核心恢复抽象、策略与协调器（零外部框架/模块依赖）
│   ├── package-info.java
│   ├── FailureCategory.java                # RATE_LIMIT | CONTEXT_TOO_LONG | OUTPUT_TRUNCATED | UNRECOVERABLE
│   ├── RecoveryAction.java                 # NONE | RETRY_AFTER_BACKOFF | COMPRESS_AND_RETRY | SUMMARY_COMPRESSION | CONTINUE_TRUNCATED | ABORT
│   ├── RecoveryReasonCode.java             # 确定性原因码常量/枚举（事件、决策、终态原因对齐）
│   ├── ClassifiedProviderFailure.java      # 可序列化不可变分类结果（category, httpStatus, providerErrorCode, retryAfter, safeToContinue, reasonCode, safeMessage）
│   ├── ProviderErrorClassifier.java        # SPI 接口：分类异常与截断响应（由 sableos-provider 实现）
│   ├── RecoveryPolicy.java                 # 不可变配置策略（enabled, maxRecoveriesPerStep, rateLimit, contextTooLong, outputTruncated）
│   ├── RecoveryDecision.java               # 单次恢复评估决策快照（分类、剩余预算、尝试次数、动作、等待时长、原因码）
│   ├── RecoverySleeper.java                # 可取消有界等待 SPI（生产用 ReentrantLock+Condition，测试用可控时钟推进）
│   ├── InterruptibleRecoverySleeper.java   # JDK 21 虚拟线程安全实现（ReentrantLock + Condition + CancellationToken.onCancel）
│   ├── ProviderAttemptContext.java         # 普通 ThreadLocal 传递 attemptIndex / recoveryAction（严禁 InheritableThreadLocal）
│   ├── ContinuationDeltaDeduplicator.java  # OUTPUT_TRUNCATED 流式净新增文本过滤器（防已展示前缀重复）
│   ├── ProviderRecoveryAbortException.java # 恢复显式终止异常（携 FailureCategory、RecoveryReasonCode、partialOutputIncomplete 语义）
│   └── ProviderRecoveryCoordinator.java    # 步骤级恢复编排器（限流等待、019 激进压缩、纯文本安全续写、RECOVERY_STAGE 事件）
├── provider/
│   ├── ProviderFailureException.java       # 修改：保留 2 参构造，追加 3 参构造与 classifiedFailure() 访问器
│   ├── LlmCallAuditEntry.java              # 修改（018 引入）：兼容扩展 finishReason / failureCategory / recoveryAction 字段
│   └── LlmCallAuditor.java                 # 保持 7 参签名为底，复用 018 default record(LlmCallAuditEntry)
├── react/
│   └── ReActLoop.java                      # 修改：模型步骤经 ProviderRecoveryCoordinator 执行，严格维持工具单次调度与步骤作用域
└── run/
    └── RunAuditReader.java                 # 修改（018 引入）：LlmCallAuditRecord 补齐 failureCategory / recoveryAction 只读视图

sableos-provider/src/main/java/com/sableos/provider/
├── SpringAiProviderErrorClassifier.java    # 新增：OpenAI / DashScope / Mock 确定性错误与 Retry-After / FinishReason 分类器
├── ToolCallCompletenessValidator.java      # 新增：Jackson 严格校验 ToolCallRequest JSON 对象完整性，拦截残缺工具调用
└── SpringAiProviderServiceImpl.java        # 修改：保持 maxAttempts=1；接入分类器、ProviderAttemptContext、逐次审计与截断工具校验

sableos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V19__llm_calls_recovery.sql      # 新增：llm_calls 增加可空 failure_category、recovery_action
│   └── postgresql/V19__llm_calls_recovery.sql  # 新增：PostgreSQL 对称迁移
└── java/com/sableos/storage/
    ├── LlmCall.java                        # 修改：映射可空 failureCategory / recoveryAction 列
    ├── JpaLlmCallAuditor.java              # 修改：落库 failure_category / recovery_action（含 V8 run_id/attempt_index 与 V10 finish_reason）
    └── JpaRunAuditReader.java              # 修改（018 引入）：回读 failure_category / recovery_action 支撑按 runId 重启对账

sableos-boot/src/main/java/com/sableos/boot/
├── provider/
│   ├── ProviderRecoveryProperties.java     # 新增：@ConfigurationProperties("sableos.provider.recovery") + fail-fast validate()
│   └── ProviderConfiguration.java          # 修改：装配 ProviderErrorClassifier、ToolCallCompletenessValidator 并注入 SpringAiProviderServiceImpl
└── react/
    └── ReactConfiguration.java             # 修改：装配 RecoveryPolicy、RecoverySleeper、ProviderRecoveryCoordinator 并注入 ReActLoop

# 对应测试路径（单元测试 + @Tag("integration") 验收测试）
sableos-core/src/test/java/com/sableos/core/recovery/
├── ProviderRecoveryCoordinatorTest.java    # 覆盖 TC-032-01/02/03/04 核心编排与边界矩阵
├── InterruptibleRecoverySleeperTest.java   # 虚拟线程可取消等待与 deadline 边界
└── ContinuationDeltaDeduplicatorTest.java  # 重叠去重、短前缀、无重叠实时透传
sableos-provider/src/test/java/com/sableos/provider/
├── SpringAiProviderErrorClassifierTest.java # OpenAI / DashScope / Mock 全量错误码与 Retry-After 解析矩阵
├── ToolCallCompletenessValidatorTest.java  # 截断 JSON / 空白参数 / 合法对象边界
└── ProviderFailureRecoveryHttpIT.java      # @Tag("integration") 本地 HttpServer 协议桩 429 / 401 / 上下文超长 / 截断流式端到端
sableos-storage/src/test/java/com/sableos/storage/
└── LlmCallRecoveryMigrationIT.java         # @Tag("integration") V19 SQLite 迁移 + 重启后按 runId 独立审计对账（防历史串账）
sableos-boot/src/test/java/com/sableos/boot/recovery/
└── ProviderFailureRecoveryAcceptanceIT.java # @Tag("integration") 全链路 TC-032-01 ~ TC-032-04 端到端回归
```

**Structure Decision**: 严格沿用现有 9 模块结构，不新增模块。所有故障恢复策略、协调编排与可取消等待抽象位于 `sableos-core/recovery`，实现与协议细节通过 `ProviderErrorClassifier` 倒置到 `sableos-provider`，持久化增量严格收口在 `sableos-storage` 的 `V19` 迁移与 JPA 映射，配置绑定与装配在 `sableos-boot` 完成。`sableos-core` 对 `provider`/`storage`/`boot` 保持零依赖，完全满足 `ArchitectureTest`。

## Complexity Tracking

| Design Trade-off | Why Needed | Simpler Alternative Rejected Because |
| --- | --- | --- |
| 引入 `ProviderAttemptContext`（普通 `ThreadLocal`）传递 `attemptIndex` / `recoveryAction` | 保持 `ProviderService.chat(...)` / `chatStream(...)` 既有签名 100% 向后兼容，同时让 `SpringAiProviderServiceImpl` 在单次尝试结束瞬间 append-only 写入精确的 `attempt_index` 与 `recovery_action`，无需事后 `UPDATE llm_calls` | 修改 `ProviderService` 全部方法签名会破坏 001–031 几十处单测与外部契约；而事后 `UPDATE llm_calls` 会破坏审计表只追加不可变属性并在并发或重启时产生不一致窗口 |
| 抽象 `RecoverySleeper` SPI（生产 `ReentrantLock + Condition`，测试时钟推进） | `TC-032-01` / `TC-032-02` 要求在受控时钟下验证「2 秒限流等待、5 秒剩余预算、等待中取消」；同时 JDK 21 虚拟线程严禁 `synchronized` 阻塞 | 直接调用 `Thread.sleep` 会导致测试耗时且在 CI 高负载下产生时序抖动（flaky），也无法在收到 `CancellationToken.cancel()` 时脱离线程中断机制可靠唤醒 |
| `sableos.provider.recovery.enabled` 默认 `false`（显式 opt-in） | 符合 FR-001「受明确开启条件约束」与 TC-032-02「禁用恢复」组要求，并确保既有 001–031 测试套件（如期望 429/400 直接抛异常的单次调用断言）零破坏回归 | 默认开启会导致未声明启用恢复的旧集成测试与生产调用突然发生隐式等待/续写，违背「显式可控」定位 |
| 在 `sableos-provider` 内做 `ToolCallCompletenessValidator` 严格 JSON 校验 | Spring AI 流式聚合或部分 OpenAI 兼容端点在 `finish_reason=length` 时可能产出不闭合的工具参数 JSON 或半截 `ToolCall`；必须在返回 `ReActLoop` 之前就地阻断，确保残缺工具调用 0 次进入 `ToolExecutor` | 仅在 `ToolExecutor` 内部靠 JSON 反序列化失败兜底会导致残缺工具调用先发 `TOOL_STARTED`、记错误审计或污染 `Session` 历史 |
