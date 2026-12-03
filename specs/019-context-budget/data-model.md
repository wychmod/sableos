# Data Model: 长对话与大结果管理（`019-context-budget`）

> 本特性通过 Flyway 双轨迁移 **V9**（`V9__session_summaries_and_tool_refs.sql`）新增两张表：`tool_result_refs`（Phase 1 使用）与 `session_summaries`（Phase 2 使用）。表结构唯一权威是迁移脚本，严禁 `hibernate.ddl-auto` 修改表结构。所有既有表（`sessions`、`tool_invocations`、`llm_calls`、`memory_entries`）保持结构不变（本特性只读取 018 V8 在 `sessions` 与两张审计表上新增的列）。

## 1. Flyway 双轨迁移（V9）

### 1.1 SQLite 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/sqlite/V9__session_summaries_and_tool_refs.sql`

> 时间戳列统一采用 `INTEGER`（Unix 毫秒），与 `application.yaml` 的 `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP` 及 `V1`–`V8` 口径一致。

```sql
-- V9: 019-context-budget 上下文预算大结果引用与版本化会话摘要（SQLite 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS tool_result_refs (
    ref_id               TEXT    PRIMARY KEY,
    session_id           TEXT    NOT NULL,
    run_id               TEXT,
    tool_invocation_id   INTEGER,
    tool_call_id         TEXT,
    message_index        INTEGER NOT NULL,
    tool_name            TEXT    NOT NULL,
    original_chars       INTEGER NOT NULL,
    original_tokens_est  INTEGER NOT NULL,
    snippet_text         TEXT    NOT NULL,
    content_sha256       TEXT    NOT NULL,
    storage_kind         TEXT    NOT NULL,
    cached_content       TEXT,
    artifact_id          TEXT,
    status               TEXT    NOT NULL,
    created_at           INTEGER NOT NULL,
    expires_at           INTEGER,
    CONSTRAINT uq_tool_result_refs_session_msg UNIQUE (session_id, message_index)
);

CREATE INDEX IF NOT EXISTS idx_tool_result_refs_session_created
    ON tool_result_refs (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_run_id
    ON tool_result_refs (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_artifact_id
    ON tool_result_refs (artifact_id);

CREATE TABLE IF NOT EXISTS session_summaries (
    id                   INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id           TEXT    NOT NULL,
    summary_version      INTEGER NOT NULL,
    history_version      INTEGER NOT NULL,
    covered_until_index  INTEGER NOT NULL,
    covered_digest       TEXT    NOT NULL,
    summary_text         TEXT,
    summary_tokens       INTEGER NOT NULL,
    status               TEXT    NOT NULL,
    run_id               TEXT,
    llm_call_id          INTEGER,
    error_message        TEXT,
    created_at           INTEGER NOT NULL,
    updated_at           INTEGER NOT NULL,
    CONSTRAINT uq_session_summaries_session_ver UNIQUE (session_id, summary_version)
);

CREATE INDEX IF NOT EXISTS idx_session_summaries_session_status
    ON session_summaries (session_id, status, summary_version DESC);
CREATE INDEX IF NOT EXISTS idx_session_summaries_run_id
    ON session_summaries (run_id);
```

### 1.2 PostgreSQL 迁移脚本

路径：`sableos-storage/src/main/resources/db/migration/postgresql/V9__session_summaries_and_tool_refs.sql`

```sql
-- V9: 019-context-budget 上下文预算大结果引用与版本化会话摘要（PostgreSQL 档）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS tool_result_refs (
    ref_id               VARCHAR(64)  PRIMARY KEY,
    session_id           VARCHAR(255) NOT NULL,
    run_id               VARCHAR(64),
    tool_invocation_id   BIGINT,
    tool_call_id         VARCHAR(128),
    message_index        INTEGER      NOT NULL,
    tool_name            VARCHAR(128) NOT NULL,
    original_chars       INTEGER      NOT NULL,
    original_tokens_est  INTEGER      NOT NULL,
    snippet_text         TEXT         NOT NULL,
    content_sha256       VARCHAR(64)  NOT NULL,
    storage_kind         VARCHAR(32)  NOT NULL,
    cached_content       TEXT,
    artifact_id          VARCHAR(64),
    status               VARCHAR(32)  NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL,
    expires_at           TIMESTAMPTZ,
    CONSTRAINT uq_tool_result_refs_session_msg UNIQUE (session_id, message_index)
);

CREATE INDEX IF NOT EXISTS idx_tool_result_refs_session_created
    ON tool_result_refs (session_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_run_id
    ON tool_result_refs (run_id);
CREATE INDEX IF NOT EXISTS idx_tool_result_refs_artifact_id
    ON tool_result_refs (artifact_id);

CREATE TABLE IF NOT EXISTS session_summaries (
    id                   BIGSERIAL    PRIMARY KEY,
    session_id           VARCHAR(255) NOT NULL,
    summary_version      INTEGER      NOT NULL,
    history_version      BIGINT       NOT NULL,
    covered_until_index  INTEGER      NOT NULL,
    covered_digest       VARCHAR(64)  NOT NULL,
    summary_text         TEXT,
    summary_tokens       INTEGER      NOT NULL,
    status               VARCHAR(32)  NOT NULL,
    run_id               VARCHAR(64),
    llm_call_id          BIGINT,
    error_message        TEXT,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_session_summaries_session_ver UNIQUE (session_id, summary_version)
);

CREATE INDEX IF NOT EXISTS idx_session_summaries_session_status
    ON session_summaries (session_id, status, summary_version DESC);
CREATE INDEX IF NOT EXISTS idx_session_summaries_run_id
    ON session_summaries (run_id);
```

## 2. 实体关系总览

```mermaid
erDiagram
    sessions ||--o{ tool_result_refs : "session_id (1:N, 权限归属)"
    sessions ||--o{ session_summaries : "session_id + history_version (1:N)"
    runs ||--o{ tool_result_refs : "run_id (0..1:N)"
    runs ||--o{ session_summaries : "run_id (0..1:N)"
    tool_invocations ||--o| tool_result_refs : "tool_invocation_id / tool_call_id"
    llm_calls ||--o| session_summaries : "llm_call_id / run_id"
    temporary_artifacts ||--o| tool_result_refs : "artifact_id (034 派生缓存)"
```

> **重要隔离声明**：`session_summaries` 与 `memory_entries` / `.sableos/agents/<name>/MEMORY.md` 之间**没有任何外键或写入关系**；会话摘要绝不向长期记忆写数据。

## 3. 实体字段详解

### 3.1 `tool_result_refs`（JPA 实体：`com.sableos.storage.prompt.ToolResultRefEntity`）

实现 `Persistable<String>`（与 `SessionEntity` 相同，使用 `@Transient boolean insertPending` 避免赋值型主键静默 `merge`）。

| 列名 | Java 字段 | 类型（SQLite / PG） | 非空 | 说明 |
| --- | --- | --- | --- | --- |
| `ref_id` | `refId` | `TEXT` / `VARCHAR(64)` | 是 | 主键，格式 `tref_<16位hex>`（由 `TraceIds` 同类 `ThreadLocalRandom` 生成，防枚举与锁竞争） |
| `session_id` | `sessionId` | `TEXT` / `VARCHAR(255)` | 是 | 所属会话 ID，作为权限隔离硬边界 |
| `run_id` | `runId` | `TEXT` / `VARCHAR(64)` | 否 | 018 运行 ID（同步无 RunContext 路径允许为 null） |
| `tool_invocation_id` | `toolInvocationId` | `INTEGER` / `BIGINT` | 否 | 关联 `tool_invocations.id`（可用时填入） |
| `tool_call_id` | `toolCallId` | `TEXT` / `VARCHAR(128)` | 否 | 关联 018/020 的 `ToolCallRequest.id` |
| `message_index` | `messageIndex` | `INTEGER` | 是 | 该条工具结果在 `sessions.messages` 中的 0-based 下标；与 `session_id` 联合唯一，保证多轮 ReAct 幂等复用同一 `ref_id` |
| `tool_name` | `toolName` | `TEXT` / `VARCHAR(128)` | 是 | 产生该结果的工具名（如 `web_fetch`） |
| `original_chars` | `originalChars` | `INTEGER` | 是 | 上下文裁剪前工具实际返回字符串的字符数（遵循工具自身上限，如 `WebFetchTools` 2MB/`maxChars`） |
| `original_tokens_est` | `originalTokensEst` | `INTEGER` | 是 | 裁剪前的估算 token 数 |
| `snippet_text` | `snippetText` | `TEXT` | 是 | 注入模型上下文的受控摘要片段（首尾节选） |
| `content_sha256` | `contentSha256` | `TEXT` / `VARCHAR(64)` | 是 | 上下文裁剪前工具返回文本的 SHA-256 十六进制指纹，用于核对回查一致性 |
| `storage_kind` | `storageKind` | `TEXT` / `VARCHAR(32)` | 是 | `INLINE_CACHE`（缓存副本存 `cached_content`）\| `ARTIFACT_CACHE`（外置至 034 `temporary_artifacts`）\| `RAW_RECORD_ONLY`（无派生缓存，直接回查原文） |
| `cached_content` | `cachedContent` | `TEXT` | 否 | 派生缓存正文（当缓存清理或超阈值外置时置 `null`，原文仍存于 `sessions.messages_json` 与 `tool_invocations.result_json`） |
| `artifact_id` | `artifactId` | `TEXT` / `VARCHAR(64)` | 否 | 关联 034 `temporary_artifacts.artifact_id`（`ArtifactCategory.TOOL_RESULT_CACHE`） |
| `status` | `status` | `TEXT` / `VARCHAR(32)` | 是 | `AVAILABLE` \| `CACHE_EXPIRED` \| `EXPIRED` \| `UNAVAILABLE` |
| `created_at` | `createdAt` | `INTEGER` / `TIMESTAMPTZ` | 是 | 引用创建时间 |
| `expires_at` | `expiresAt` | `INTEGER` / `TIMESTAMPTZ` | 否 | 派生缓存到期时间（null 表示未设缓存过期）；到期仅使派生缓存失效，不影响原始会话历史与审计的可查性 |

### 3.2 `session_summaries`（JPA 实体：`com.sableos.storage.prompt.SessionSummaryEntity`）

| 列名 | Java 字段 | 类型（SQLite / PG） | 非空 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | `id` | `INTEGER` / `BIGSERIAL` | 是 | 自增代理主键 |
| `session_id` | `sessionId` | `TEXT` / `VARCHAR(255)` | 是 | 所属会话 ID |
| `summary_version` | `summaryVersion` | `INTEGER` | 是 | 会话内单调递增版本号（从 1 开始）；`(session_id, summary_version)` 联合唯一 |
| `history_version` | `historyVersion` | `INTEGER` / `BIGINT` | 是 | 生成本条摘要时观测到的 `sessions.history_version`（来自 018 V8） |
| `covered_until_index` | `coveredUntilIndex` | `INTEGER` | 是 | 摘要覆盖 `sessions.messages` 的半开上界 `[0, covered_until_index)`；必须对齐完整 `HistoryUnit` 边界 |
| `covered_digest` | `coveredDigest` | `TEXT` / `VARCHAR(64)` | 是 | 对 `[0, covered_until_index)` 原始消息序列计算的 SHA-256 指纹，重启续接时校验历史未被篡改或重置 |
| `summary_text` | `summaryText` | `TEXT` | 否 | 摘要正文；`ACTIVE` / `SUPERSEDED` 时非空，`FAILED` 时为 `null` |
| `summary_tokens` | `summaryTokens` | `INTEGER` | 是 | 摘要正文估算 token 数（`FAILED` 时为 `0`） |
| `status` | `status` | `TEXT` / `VARCHAR(32)` | 是 | `ACTIVE` \| `SUPERSEDED` \| `INVALIDATED` \| `FAILED` |
| `run_id` | `runId` | `TEXT` / `VARCHAR(64)` | 否 | 018 运行 ID，将摘要调用与触发它的实际运行绑定 |
| `llm_call_id` | `llmCallId` | `INTEGER` / `BIGINT` | 否 | 对应 `llm_calls.id`（可用时填入） |
| `error_message` | `errorMessage` | `TEXT` | 否 | `FAILED` 时的可读错误摘要（经敏感信息脱敏与 CRLF 净化） |
| `created_at` | `createdAt` | `INTEGER` / `TIMESTAMPTZ` | 是 | 创建时间 |
| `updated_at` | `updatedAt` | `INTEGER` / `TIMESTAMPTZ` | 是 | 最近状态更新时间 |

## 4. 状态流转

### 4.1 `ToolResultRef` 状态机

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE : 工具结果超单结果预算，创建引用与派生缓存
    AVAILABLE --> CACHE_EXPIRED : 到达 expires_at 或 034 清理派生缓存
    CACHE_EXPIRED --> UNAVAILABLE : 原会话历史与工具审计均不可访问或已按保留策略清理
    AVAILABLE --> EXPIRED : 显式按策略标记引用过期且源记录已清理
```

| 持久化 `status` | 回查解析顺序 | 对外返回状态（`ToolResultRefStatus`） | 说明 |
| --- | --- | --- | --- |
| `AVAILABLE` 且派生缓存未过期 | 直接读取 `cached_content` / 034 缓存 | `AVAILABLE` | 正常命中，校验 `content_sha256` |
| `AVAILABLE`（缓存已过期）或 `CACHE_EXPIRED` | 回退读 `sessions.messages[message_index]` → 再回退读 `tool_invocations` | `FALLBACK_RAW_RECORD` | 派生缓存失效但原始记录仍依既有权限和保留策略可查（FR-003） |
| 上述回退均查无原文或源记录已清除 | 不伪造空正文 | `EXPIRED`（到期所致）或 `UNAVAILABLE`（源不可访问） | 返回可读不可用原因，满足 Edge Case |

### 4.2 `SessionSummary` 状态机

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : 摘要 LLM 调用成功并落库（同事务将旧 ACTIVE 置 SUPERSEDED）
    [*] --> FAILED : 摘要 LLM 调用失败/超时/空响应（保留原 ACTIVE 不变）
    ACTIVE --> SUPERSEDED : 同会话产生更高 summary_version 的新 ACTIVE 摘要
    ACTIVE --> INVALIDATED : 重启或读取时检测到 history_version / covered_digest 不一致
```

**关键不变量**：

1. 同一 `session_id` 在任意时刻**至多有一条** `status = 'ACTIVE'` 的摘要行。
2. 写入 `FAILED` 记录时，**严禁**修改或覆盖既有 `ACTIVE` 摘要，也**严禁**修改 `sessions.messages_json`。
3. `covered_until_index` 必须满足 `0 < covered_until_index <= currentUserIndex`（`ACTIVE` 态），且对应的下标必须位于完整 `HistoryUnit` 边界（不得处于 `ASSISTANT(toolCalls)` 与其对应 `TOOL` 之间）。

## 5. 校验与数据完整性规则

1. **原始历史只增不改**：`sessions.messages_json` 与 `tool_invocations.result_json` 始终保存工具实际返回内容（受工具自身边界如 `WebFetchTools` 2MB/`maxChars` 及 `sandbox.tool_result_max_chars` 约束），上下文预算层只读不写这两处原文。
2. **引用权限绑定**：任何按 `ref_id` 的读取接口都必须携带并比对 `session_id`（`findBySessionIdAndRefId(sessionId, refId)`），严禁仅凭 `ref_id` 跨会话查询。
3. **摘要与长期记忆隔离**：`SessionSummaryStore` 与 `SessionSummarizer` 不得写入 `memory_entries`、`MEMORY.md` 或 027 `memory_candidates`；测试中通过断言长期记忆存储写次数为 0 予以钉死。
4. **字段长度与净化**：`error_message` 在落库和记日志前必须经 `SensitiveDataSanitizer` 脱敏及 `replaceAll("[\r\n]", "_")` 净化，最长截断至 1000 字符。
5. **SQLite 并发安全**：所有写操作复用 `application.yaml` 已开启的 WAL + `transaction_mode=IMMEDIATE` + `busy_timeout=5000`，且同会话串行由 `AgentService` 的 `ReentrantLock` 条纹锁保证，避免在锁内混用 `synchronized`。
