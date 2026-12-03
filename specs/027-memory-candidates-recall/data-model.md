# Data Model: 自动记忆候选与按需召回

**Feature**: `027-memory-candidates-recall` | **Flyway Version**: `V15` | **Date**: 2026-12-03

> 表结构唯一权威为 Flyway 双轨迁移脚本（`sqlite/` 与 `postgresql/`），`ddl-auto=none` 严禁 Hibernate 自动改表。
> 时间戳列沿用仓库双轨约定：SQLite 存 `INTEGER`（epoch millis，对应 Java `Instant`），PostgreSQL 存 `TIMESTAMPTZ`。

---

## 1. 实体与关系概览

```text
sessions (V3 + V8) ◄─────────┐
runs (V8) ◄──────────────────┼─── (逻辑追溯，跨后端无强外键) ─── memory_candidates (V15 新表)
llm_calls (V1 + V8) ◄────────┘                                          │
                                                                        │ correlation_id (1:0..1 确认落地)
                                                                        ▼
                                                             memory_entries (V4 + V15 扩列)
                                                             / Markdown MEMORY.md / Mem0
```

- **不与 `sessions` 或 019 `session_summaries` 合并**：`memory_candidates` 与 `memory_entries` 严格独立于会话历史与会话摘要。
- **跨后端独立性**：即便当前部署运行在 `memory.backend=markdown` 或 `mem0`，`memory_candidates` 仍统一持久化在 SQLite/PostgreSQL 数据库中，提供跨重启的审核队列、两阶段提交状态与对账追踪。

---

## 2. 实体定义

### 2.1 `memory_entries`（V4 既有表 + V15 扩列）

既有 V4 列保持不变（`id`, `profile_name`, `scope`, `content`, `created_at`）；V15 追加 7 个可空列以保持既有行 100% 兼容：

| 列名 | SQLite 类型 | PostgreSQL 类型 | 可空 | 默认值 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `id` | `INTEGER PRIMARY KEY AUTOINCREMENT` | `BIGSERIAL PRIMARY KEY` | 否 | 自增 | 既有主键 |
| `profile_name` | `TEXT` | `TEXT` | 否 | — | 所属 Agent 名称（隔离键） |
| `scope` | `VARCHAR(16)` | `VARCHAR(16)` | 否 | — | `CORE` 或 `ARCHIVAL` |
| `content` | `TEXT` | `TEXT` | 否 | — | 长期记忆正文 |
| `created_at` | `INTEGER` | `TIMESTAMP` | 否 | — | 既有创建时间 |
| `source_run_id` *(V15)* | `TEXT` | `VARCHAR(64)` | 是 | `NULL` | 来源运行 ID（手工记忆可空） |
| `source_session_id` *(V15)* | `TEXT` | `TEXT` | 是 | `NULL` | 来源会话 ID（手工记忆可空） |
| `category` *(V15)* | `VARCHAR(32)` | `VARCHAR(32)` | 是 | `NULL` | 分类（`PREFERENCE` / `CONVENTION` / `FACT` / `CONSTRAINT` / `OTHER`） |
| `expires_at` *(V15)* | `INTEGER` | `TIMESTAMPTZ` | 是 | `NULL` | 有效期截止时刻；`NULL` 表示永不过期（兼容旧手工记忆） |
| `invalidated_at` *(V15)* | `INTEGER` | `TIMESTAMPTZ` | 是 | `NULL` | 授权作废时刻；非空表示已作废，不参与有效召回与注入 |
| `invalidated_by` *(V15)* | `TEXT` | `TEXT` | 是 | `NULL` | 执行作废的操作者 `Principal.id` |
| `correlation_id` *(V15)* | `VARCHAR(64)` | `VARCHAR(64)` | 是 | `NULL` | 候选确认写入的确定性 SHA-256 关联键；非空时全局唯一 |

**索引**：
- 既有：`idx_memory_profile_scope (profile_name, scope)`
- V15 新增：`uq_memory_entries_correlation_id UNIQUE (correlation_id) WHERE correlation_id IS NOT NULL`（部分唯一索引，库级兜底防重复写）
- V15 新增：`idx_memory_entries_profile_active (profile_name, scope, invalidated_at, expires_at)`（加速有效记忆加载与按需召回）

---

### 2.2 `memory_candidates`（V15 新表）

承载后台提取生成的待审核候选、来源鉴权快照、两阶段确认进度与确认审计记录：

| 列名 | SQLite 类型 | PostgreSQL 类型 | 可空 | 默认值 | 说明 |
| --- | --- | --- | --- | --- | --- |
| `id` | `TEXT PRIMARY KEY` | `VARCHAR(64) PRIMARY KEY` | 否 | — | 候选主键（如 `mc_<uuid/ulid>`） |
| `profile_name` | `TEXT` | `TEXT` | 否 | — | 归属 Agent 名称（严禁跨 Agent 可见） |
| `source_run_id` | `TEXT` | `VARCHAR(64)` | 是 | `NULL` | 触发提取的主运行 ID（关联 018 `runs.run_id`） |
| `source_session_id` | `TEXT` | `TEXT` | 否 | — | 来源会话 ID（关联 `sessions.id`） |
| `source_owner_principal_id` | `TEXT` | `TEXT` | 是 | `NULL` | 来源会话归属主体 ID 快照（018 鉴权兜底） |
| `source_visibility` | `VARCHAR(16)` | `VARCHAR(16)` | 否 | `'protected'` | 来源可见性快照（`protected` / `unprotected`） |
| `extraction_llm_call_id` | `INTEGER` | `BIGINT` | 是 | `NULL` | 独立提取调用对应的 `llm_calls.id` |
| `extraction_trace_id` | `VARCHAR(64)` | `VARCHAR(64)` | 是 | `NULL` | 提取链路 `traceId`（承接主运行 `traceId`） |
| `fact_summary` | `TEXT` | `TEXT` | 否 | — | 提取模型生成的建议事实原文（脱敏后） |
| `approved_content` | `TEXT` | `TEXT` | 是 | `NULL` | 管理员编辑并最终确认的事实内容 |
| `category` | `VARCHAR(32)` | `VARCHAR(32)` | 否 | `'FACT'` | 分类（`PREFERENCE` / `CONVENTION` / `FACT` / `CONSTRAINT` / `OTHER`） |
| `suggested_scope` | `VARCHAR(16)` | `VARCHAR(16)` | 否 | `'ARCHIVAL'` | 模型建议分区（仅展示参考，确认时必须由管理员显式选择） |
| `target_scope` | `VARCHAR(16)` | `VARCHAR(16)` | 是 | `NULL` | 管理员确认写入的显式分区（`CORE` / `ARCHIVAL`） |
| `fact_fingerprint` | `VARCHAR(64)` | `VARCHAR(64)` | 否 | — | 规范化事实指纹 SHA-256（去重索引） |
| `correlation_id` | `VARCHAR(64)` | `VARCHAR(64)` | 是 | `NULL` | `sha256(id + ":" + profile_name + ":" + target_scope)`；非空唯一 |
| `status` | `VARCHAR(32)` | `VARCHAR(32)` | 否 | `'PENDING'` | 状态机枚举（见 §4） |
| `write_stage` | `VARCHAR(32)` | `VARCHAR(32)` | 否 | `'NONE'` | 两阶段写入阶段（见 §4） |
| `written_entry_id` | `VARCHAR(128)` | `VARCHAR(128)` | 是 | `NULL` | 落地后的后端条目 ID（SQLite 行 ID / Markdown ID / Mem0 ID） |
| `sensitive_flagged` | `INTEGER` | `BOOLEAN` | 否 | `0` / `FALSE` | 是否命中敏感数据策略需管理员重点复核 |
| `status_reason` | `TEXT` | `TEXT` | 是 | `NULL` | 拒绝原因、敏感告警说明、去重复用说明或最近一次对账失败原因 |
| `attempt_count` | `INTEGER` | `INTEGER` | 否 | `0` | 确认写入尝试次数 |
| `suggested_expires_at` | `INTEGER` | `TIMESTAMPTZ` | 是 | `NULL` | 模型建议的事实有效期 |
| `expires_at` | `INTEGER` | `TIMESTAMPTZ` | 是 | `NULL` | 候选/事实当前生效的有效期（管理员可在批准时调整） |
| `reviewed_by` | `TEXT` | `TEXT` | 是 | `NULL` | 审核/确认操作者 `Principal.id` |
| `reviewed_at` | `INTEGER` | `TIMESTAMPTZ` | 是 | `NULL` | 审核/确认时间戳 |
| `created_at` | `INTEGER` | `TIMESTAMPTZ` | 否 | — | 候选创建时间 |
| `updated_at` | `INTEGER` | `TIMESTAMPTZ` | 否 | — | 最近更新时间 |

**索引**：
- `idx_memory_candidates_profile_status (profile_name, status, created_at DESC)` — 候选审核列表主查询
- `idx_memory_candidates_source_run (source_run_id)` — 按运行追溯生成状态与候选
- `idx_memory_candidates_profile_fp (profile_name, fact_fingerprint)` — 重复事实识别
- `uq_memory_candidates_correlation_id UNIQUE (correlation_id) WHERE correlation_id IS NOT NULL` — 关联键唯一保证
- `idx_memory_candidates_status_stage (status, write_stage)` — 启动期扫描遗留 `WRITING` / `PENDING_RECONCILIATION`

---

## 3. Flyway `V15` 双轨迁移 DDL

### 3.1 SQLite（`sableos-storage/src/main/resources/db/migration/sqlite/V15__memory_candidates_and_metadata.sql`）

> SQLite `ALTER TABLE` 仅追加可空或带默认值列，不使用 `DROP COLUMN` 或 `ADD CONSTRAINT`。

```sql
-- V15：自动记忆候选表与 memory_entries 元信息扩列（027-memory-candidates-recall）
ALTER TABLE memory_entries ADD COLUMN source_run_id     TEXT;
ALTER TABLE memory_entries ADD COLUMN source_session_id TEXT;
ALTER TABLE memory_entries ADD COLUMN category          VARCHAR(32);
ALTER TABLE memory_entries ADD COLUMN expires_at        INTEGER;
ALTER TABLE memory_entries ADD COLUMN invalidated_at    INTEGER;
ALTER TABLE memory_entries ADD COLUMN invalidated_by    TEXT;
ALTER TABLE memory_entries ADD COLUMN correlation_id    VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_entries_correlation_id
    ON memory_entries (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_entries_profile_active
    ON memory_entries (profile_name, scope, invalidated_at, expires_at);

CREATE TABLE IF NOT EXISTS memory_candidates (
    id                        TEXT        PRIMARY KEY,
    profile_name              TEXT        NOT NULL,
    source_run_id             TEXT,
    source_session_id         TEXT        NOT NULL,
    source_owner_principal_id TEXT,
    source_visibility         VARCHAR(16) NOT NULL DEFAULT 'protected',
    extraction_llm_call_id    INTEGER,
    extraction_trace_id       VARCHAR(64),
    fact_summary              TEXT        NOT NULL,
    approved_content          TEXT,
    category                  VARCHAR(32) NOT NULL DEFAULT 'FACT',
    suggested_scope           VARCHAR(16) NOT NULL DEFAULT 'ARCHIVAL',
    target_scope              VARCHAR(16),
    fact_fingerprint          VARCHAR(64) NOT NULL,
    correlation_id            VARCHAR(64),
    status                    VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    write_stage               VARCHAR(32) NOT NULL DEFAULT 'NONE',
    written_entry_id          VARCHAR(128),
    sensitive_flagged         INTEGER     NOT NULL DEFAULT 0,
    status_reason             TEXT,
    attempt_count             INTEGER     NOT NULL DEFAULT 0,
    suggested_expires_at      INTEGER,
    expires_at                INTEGER,
    reviewed_by               TEXT,
    reviewed_at               INTEGER,
    created_at                INTEGER     NOT NULL,
    updated_at                INTEGER     NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_status
    ON memory_candidates (profile_name, status, created_at);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_source_run
    ON memory_candidates (source_run_id);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_fp
    ON memory_candidates (profile_name, fact_fingerprint);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_candidates_correlation_id
    ON memory_candidates (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_candidates_status_stage
    ON memory_candidates (status, write_stage);
```

### 3.2 PostgreSQL（`sableos-storage/src/main/resources/db/migration/postgresql/V15__memory_candidates_and_metadata.sql`）

```sql
-- V15：自动记忆候选表与 memory_entries 元信息扩列（027-memory-candidates-recall）
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS source_run_id     VARCHAR(64);
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS source_session_id TEXT;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS category          VARCHAR(32);
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS expires_at        TIMESTAMPTZ;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS invalidated_at    TIMESTAMPTZ;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS invalidated_by    TEXT;
ALTER TABLE memory_entries ADD COLUMN IF NOT EXISTS correlation_id    VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_entries_correlation_id
    ON memory_entries (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_entries_profile_active
    ON memory_entries (profile_name, scope, invalidated_at, expires_at);

CREATE TABLE IF NOT EXISTS memory_candidates (
    id                        VARCHAR(64) PRIMARY KEY,
    profile_name              TEXT        NOT NULL,
    source_run_id             VARCHAR(64),
    source_session_id         TEXT        NOT NULL,
    source_owner_principal_id TEXT,
    source_visibility         VARCHAR(16) NOT NULL DEFAULT 'protected',
    extraction_llm_call_id    BIGINT,
    extraction_trace_id       VARCHAR(64),
    fact_summary              TEXT        NOT NULL,
    approved_content          TEXT,
    category                  VARCHAR(32) NOT NULL DEFAULT 'FACT',
    suggested_scope           VARCHAR(16) NOT NULL DEFAULT 'ARCHIVAL',
    target_scope              VARCHAR(16),
    fact_fingerprint          VARCHAR(64) NOT NULL,
    correlation_id            VARCHAR(64),
    status                    VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    write_stage               VARCHAR(32) NOT NULL DEFAULT 'NONE',
    written_entry_id          VARCHAR(128),
    sensitive_flagged         BOOLEAN     NOT NULL DEFAULT FALSE,
    status_reason             TEXT,
    attempt_count             INTEGER     NOT NULL DEFAULT 0,
    suggested_expires_at      TIMESTAMPTZ,
    expires_at                TIMESTAMPTZ,
    reviewed_by               TEXT,
    reviewed_at               TIMESTAMPTZ,
    created_at                TIMESTAMPTZ NOT NULL,
    updated_at                TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_status
    ON memory_candidates (profile_name, status, created_at);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_source_run
    ON memory_candidates (source_run_id);

CREATE INDEX IF NOT EXISTS idx_memory_candidates_profile_fp
    ON memory_candidates (profile_name, fact_fingerprint);

CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_candidates_correlation_id
    ON memory_candidates (correlation_id)
    WHERE correlation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_memory_candidates_status_stage
    ON memory_candidates (status, write_stage);
```

---

## 4. `CandidateStatus` 与 `CandidateWriteStage` 状态机

### 4.1 状态流转图

```text
                       ┌──────────────────────────┐
                       │         PENDING          │ (初始态：零后端写入)
                       └────┬───────┬────────┬────┘
                            │       │        │
            [管理员拒绝]     │       │        │ [expires_at <= now]
                            ▼       │        ▼
                       ┌────────┐   │   ┌─────────┐
                       │REJECTED│   │   │ EXPIRED │ (终态：零后端写入)
                       └────────┘   │   └─────────┘
                                    │
                  [管理员显式选 scope 批准 / 条件 CAS]
                                    ▼
                       ┌──────────────────────────┐
                       │         WRITING          │ (write_stage: PRE_SUBMIT -> SUBMITTING)
                       └──┬─────────┬──────────┬──┘
                          │         │          │
        [提交前确认未写入] │         │          │ [后端回执丢失 / SUBMITTING 时崩溃重启]
        (回退 PENDING +    │         │          ▼
         FAILED_RETRYABLE)│         │   ┌───────────────────────┐
                          │         │   │ PENDING_RECONCILIATION│ (write_stage: AMBIGUOUS)
                          │         │   └──┬─────────┬──────────┘
                          │         │      │         │
                          │   [写入成功]    │         ├── [probe = INDETERMINATE] -> 保留本态，严禁盲目追加
                          │   [或去重复用]  │         ├── [probe = NOT_FOUND]     -> 安全重试回 WRITING
                          │         │      │         └── [probe = FOUND(entryId)] ──┐
                          │         ▼      ▼                                        ▼
                          │   ┌──────────────────────────┐
                          │   │         APPROVED         │ (终态：单条正式记忆，重复批准幂等返回)
                          └──►└──────────────────────────┘
                         (回到 PENDING 仅允许安全重试)
```

### 4.2 合法迁移约束表

| 当前 `status` | 触发事件 | 目标 `status` | 目标 `write_stage` | 后端写入动作 |
| --- | --- | --- | --- | --- |
| `PENDING` | 过期检查命中 `expires_at <= now` | `EXPIRED` | `NONE` | 无 |
| `PENDING` | 管理员拒绝 | `REJECTED` | `NONE` | 无 |
| `PENDING` | 批准且命中同 Agent+Scope 未过期未作废重复事实 | `APPROVED` | `DEDUPLICATED`（入 `status_reason` / `RECONCILED` 或专用值） | 无（复用已有条目） |
| `PENDING` | 管理员批准（条件 CAS 占锁） | `WRITING` | `PRE_SUBMIT` → `SUBMITTING` | 准备并提交后端 |
| `WRITING` (`PRE_SUBMIT`) | 提交前失败 / 启动扫尾发现未发出 | `PENDING` | `FAILED_RETRYABLE` | 无 |
| `WRITING` (`SUBMITTING`) | 后端成功返回回执 | `APPROVED` | `CONFIRMED` | 已完成 1 次写入 |
| `WRITING` (`SUBMITTING`) | 回执丢失 / 超时 / 5xx 歧义 / 进程崩溃重启 | `PENDING_RECONCILIATION` | `AMBIGUOUS` | 停止写入，待对账 |
| `PENDING_RECONCILIATION` | 探针返回 `FOUND(entryId)` | `APPROVED` | `RECONCILED` | **零额外写入** |
| `PENDING_RECONCILIATION` | 探针权威返回 `NOT_FOUND` | `WRITING` | `PRE_SUBMIT` → `SUBMITTING` | 安全重试 1 次（同 `correlation_id`） |
| `PENDING_RECONCILIATION` | 探针返回 `INDETERMINATE` | `PENDING_RECONCILIATION` | `AMBIGUOUS` | **严禁追加** |
| `APPROVED` | 同 `targetScope` 重复批准 | `APPROVED` | 保持不变 | **零额外写入（幂等）** |
| `APPROVED` | 不同 `targetScope` 批准 | 拒绝（HTTP `409`） | 保持不变 | 无 |
| `REJECTED` / `EXPIRED` | 批准或对账 | 拒绝（HTTP `409`） | 保持不变 | 无 |

> 注：`CandidateWriteStage` 枚举涵盖 `NONE`, `PRE_SUBMIT`, `SUBMITTING`, `CONFIRMED`, `DEDUPLICATED`, `FAILED_RETRYABLE`, `AMBIGUOUS`, `RECONCILED`。

---

## 5. Markdown 与 Mem0 元信息格式

### 5.1 Markdown (`MEMORY.md`) 行格式

- **旧格式（100% 保留兼容）**：
  ```markdown
  ## 核心记忆
  - [2026-10-10] 用户偏好使用 Java 21
  ## 归档记忆
  - [2026-10-12] 项目发布窗口为每周二晚
  ```
  解析规则：无尾随 `<!-- sableos:mem ... -->` 注释时：
  - `entryId = "md_" + sha256Hex(profileName + ":" + scope + ":" + rawLine).substring(0, 16)`（稳定、可作废定位）
  - `expiresAt = null`、`invalidatedAt = null`、`correlationId = null`、`category = null`。

- **扩展格式（带单行紧凑 JSON 注释）**：
  ```markdown
  ## 核心记忆
  - [2026-12-03] 统一使用 ReentrantLock 替代 synchronized <!-- sableos:mem {"id":"md_01j9abc","cid":"3a7bd3e2...","cat":"CONVENTION","run":"run_01j...","sess":"web:u1:alpha","exp":"2027-03-03T00:00:00Z","by":"admin-1","at":"2026-12-03T04:00:00Z"} -->
  ```
  - **字段缩写**：`id`（条目 ID）、`cid`（`correlation_id`）、`cat`（分类）、`run`（`source_run_id`）、`sess`（`source_session_id`）、`exp`（`expires_at` ISO-8601）、`by`（`confirmed_by`）、`at`（`confirmed_at` ISO-8601）、`inv`（`invalidated_at` ISO-8601）、`invBy`（`invalidated_by`）。
  - **安全清洗**：写入正文中若含换行符或 `<!--` / `-->` 注释分隔符，正文先归一化单行并转义注释边界，防止注入破坏结构。
  - **提示词渲染**：`load(...)` / `recallByKeyword(...)` 输出时剥离尾随 `<!-- sableos:mem ... -->` 注释，保证送给 LLM 的文本简洁干净。

### 5.2 Mem0 `metadata` 载荷格式

`Mem0MemoryStore.appendWithMetadata(...)` 发送请求体（仍强制 `"infer": false`）：

```json
{
  "messages": [{"role": "user", "content": "统一使用 ReentrantLock 替代 synchronized"}],
  "user_id": "sableos:alpha",
  "infer": false,
  "metadata": {
    "scope": "CORE",
    "correlation_id": "3a7bd3e2...",
    "candidate_id": "mc_01j9...",
    "source_run_id": "run_01j...",
    "source_session_id": "web:u1:alpha",
    "category": "CONVENTION",
    "expires_at": "2027-03-03T00:00:00Z",
    "confirmed_by": "admin-1",
    "confirmed_at": "2026-12-03T04:00:00Z",
    "created_at": "2026-12-03T04:00:00Z"
  }
}
```

---

## 6. 校验规则

1. `fact_summary` / `approved_content`：去首尾空白后非空，长度 `1..2000` 字符；入库前经 `SensitiveDataSanitizer` 检查（敏感命中须脱敏或跳过）。
2. `profile_name`：必须与注册表内合法 Agent 名匹配（`[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`），防止路径穿越与跨 Agent 混写。
3. `target_scope`：批准时必填，仅接受 `CORE` 或 `ARCHIVAL`（大小写不敏感解析为标准枚举，空值直接拒绝 `400`）。
4. `expires_at`：可为 `null`（永不过期）；管理员批准或手工新建时若提供，必须为合法 ISO-8601 时间戳，且新建/批准时若已早于当前时间 `now` 则拒绝 `400`（允许测试夹具通过注入 `Clock` 推进时间验证到期行为）。
5. `correlation_id`：必须由 `MemoryCorrelationIds.forCandidate(candidateId, profileName, targetScope)` 确定性计算，严禁随机 UUID。
6. `status_reason`：长度上限 `500` 字符，写入前经 `SensitiveDataSanitizer.sanitizeForLog(...)` 净化，绝不含明文密钥或未净化 CRLF。
