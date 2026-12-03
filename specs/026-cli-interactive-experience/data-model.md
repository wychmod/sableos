# Data Model: CLI 与会话体验（026-cli-interactive-experience）

> **零新增 Flyway 迁移、零新增表/列**。持久化层完全复用既有 V3 `sessions` 表与 018（V8）新增的 `owner_principal_id`、`visibility`、`history_version` 列及组合索引 `idx_sessions_owner_profile_status_active`。
> 表结构唯一权威仍是 Flyway 双轨脚本（`db/migration/{sqlite,postgresql}/V3__sessions.sql` 与 `V8__runs_and_audit_run_id.sql`），严禁 `ddl-auto` 改结构。

---

## 1. 核心领域值对象（`sableos-core`）

### 1.1 会话搜索与分页模型（`com.sableos.core.session`）

```mermaid
classDiagram
    class SessionQuery {
        +String keyword
        +String profileName
        +String status
        +Instant activeAfter
        +Instant activeBefore
        +String cursor
        +int limit
    }
    class SessionPage {
        +List~SessionListItem~ items
        +String nextCursor
        +boolean hasMore
        +int limit
    }
    class SessionListItem {
        +String id
        +String profileName
        +String channel
        +String userId
        +String status
        +Instant createdAt
        +Instant lastActiveAt
        +int messageCount
        +String ownerPrincipalId
        +SessionVisibility visibility
    }
    SessionPage "1" --> "0..*" SessionListItem : items
```

#### `SessionQuery` 字段与校验规则

| 字段 | Java 类型 | 可空 | 默认值 | 约束与校验规则 |
| --- | --- | --- | --- | --- |
| `keyword` | `String` | YES | `null` | 空白自动归一为 `null`；长度上限 128 字符（超长抛 `IllegalArgumentException`）。仅匹配可见元数据（`session_id`、`profile_name`、`status`、`channel`），忽略大小写，不检索 `messages_json` 正文 |
| `profileName` | `String` | YES | `null` | 空白归一为 `null`；精确匹配 `sessions.profile_name` |
| `status` | `String` | YES | `null` | 空白归一为 `null`；若非空，仅允许 `"active"` 或 `"archived"`（小写规约，非法值抛 `IllegalArgumentException`） |
| `activeAfter` | `Instant` | YES | `null` | 闭区间下界 `last_active_at >= activeAfter` |
| `activeBefore` | `Instant` | YES | `null` | 闭区间上界 `last_active_at <= activeBefore`；若与 `activeAfter` 同时存在且 `activeAfter.isAfter(activeBefore)`，抛 `IllegalArgumentException("时间范围无效：activeAfter 不能晚于 activeBefore")` |
| `cursor` | `String` | YES | `null` | 空白归一为 `null`；最大长度 512 字符；由 `SessionCursorCodec` 解码与核验，任意非法/篡改/筛选不匹配/过期/锚点失效抛 `InvalidSessionCursorException` |
| `limit` | `int` | NO | `20` | 合法范围 `1..100`；`<= 0` 或 `> 100` 抛 `IllegalArgumentException`（或通过工厂 `SessionQuery.normalized(...)` 拒绝非法入参） |

#### `SessionListItem` 字段语义

| 字段 | Java 类型 | 来源列 | 说明 |
| --- | --- | --- | --- |
| `id` | `String` | `sessions.session_id` | 唯一会话标识（由 `SessionManager.sessionId(...)` 生成） |
| `profileName` | `String` | `sessions.profile_name` | 所属 Agent 名称 |
| `channel` | `String` | `sessions.channel` | 触发渠道（`cli` / `web` / `scheduler` / `admin`） |
| `userId` | `String` | `sessions.user_id` | 渠道用户标识 |
| `status` | `String` | `sessions.status` | `active` 或 `archived` |
| `createdAt` | `Instant` | `sessions.created_at` | 创建时间 |
| `lastActiveAt` | `Instant` | `sessions.last_active_at` | 最后活跃时间（主排序键） |
| `messageCount` | `int` | `sessions.messages_json` 计数 | 历史消息条数摘要（不返回完整正文） |
| `ownerPrincipalId` | `String` | `sessions.owner_principal_id` | 018 归属主体 ID（旧 `unprotected` 行可为 `null`） |
| `visibility` | `SessionVisibility` | `sessions.visibility` | `PROTECTED` 或 `UNPROTECTED` |

#### `SessionPage` 字段语义

| 字段 | Java 类型 | 说明 |
| --- | --- | --- |
| `items` | `List<SessionListItem>` | 不可变列表（`List.copyOf`），按 `(lastActiveAt DESC, id DESC)` 严格有序；空结果时为空列表 |
| `nextCursor` | `String` | 当且仅当 `hasMore == true` 时非空，指向当前页最后一条记录的编码游标；否则恒为 `null` |
| `hasMore` | `boolean` | 是否存在下一页（通过 SQL `LIMIT (limit + 1)` 精确判定） |
| `limit` | `int` | 本次查询生效的单页上限 |

---

### 1.2 终端交互与快捷命令模型（`com.sableos.core.terminal`）

#### `TerminalRenderMode`

| 枚举值 | 触发条件 | 渲染行为 |
| --- | --- | --- |
| `TTY_RICH` | 存在交互终端（`System.console() != null` 或测试显式注入）、未设 `--plain` 且未设非空 `NO_COLOR` / `SABLEOS_CLI_MODE=plain` | 启用 ANSI 样式 Markdown（标题、粗体、行内代码、代码块、列表）与结构化工具进度 |
| `PLAIN` | 输出重定向 / 管道（`System.console() == null`）、或显式指定 `--plain` / `NO_COLOR` / `SABLEOS_CLI_MODE=plain` | 纯可读文本，**严格禁止输出任何 ANSI 转义序列（`\u001B[`）** |

#### `TerminalViewMode`

| 枚举值 | 行为 |
| --- | --- |
| `COMPACT` | 默认交互视图：展示流式正文与单行工具摘要（工具名 + 状态 + 耗时） |
| `DETAIL` | 详情视图：额外展示 `runId`、`TOOL_STARTED` 脱敏参数键/预览、`TOOL_FINISHED` 脱敏结果摘要与耗时 |

#### `TerminalShortcutCommand`

| 字段 | Java 类型 | 可空 | 约束与语义 |
| --- | --- | --- | --- |
| `name` | `String` | NO | 命令名（不含前导 `/`），匹配正则 `^[a-z][a-z0-9_-]{0,31}$`；内置保留字（`quit`/`help`/`sessions`/`new`/`view`/`files`）不可被自定义命令覆盖 |
| `description` | `String` | NO | 人类可读说明，长度 `1..120` |
| `kind` | `ShortcutKind` | NO | `BUILTIN`（内建 CLI 控制）、`CUSTOM_PROMPT`（模板展开为对话提示）、`CUSTOM_TOOL`（受控工具动作快捷入口） |
| `promptTemplate` | `String` | 条件必填 | `CUSTOM_PROMPT` 必填，支持 `{args}` 与 `{files}` 占位符，上限 4096 字符 |
| `targetTool` | `String` | 条件必填 | `CUSTOM_TOOL` 必填，指向注册表内工具名（绝不绕过 021 授权与 `ToolExecutor`） |
| `requiredTools` | `Set<String>` | NO | 不可变集合；声明该命令依赖的全部工具名（若 `kind == CUSTOM_TOOL` 自动包含 `targetTool`）。全部必须通过 021 `ToolAuthorizationService` 才可见/可执行 |
| `defaultArgs` | `Map<String, Object>` | NO | 不可变键值映射；`CUSTOM_TOOL` 默认参数模板（不可含越权字段） |
| `enabled` | `boolean` | NO | 默认 `true`；为 `false` 时不进入补全且拒绝执行 |

---

## 2. 游标编码协议与失效判定（`SessionCursorCodec`）

### 2.1 编码结构

- 明文载荷（字段以 `|` 分隔，UTF-8 后无填充 Base64URL 编码）：
  ```text
  v1|<lastActiveAtEpochMillis>|<base64Url(sessionId)>|<filterHash16>|<issuedAtEpochMillis>
  ```
  - 对 `sessionId` 二次 Base64URL 编码避免任何分隔符歧义。
  - `filterHash16`：`SHA-256(principalKey + "\0" + norm(profileName) + "\0" + norm(status) + "\0" + norm(keyword) + "\0" + norm(activeAfter) + "\0" + norm(activeBefore))` 的前 16 个小写 hex 字符，其中 `principalKey` 为 `ADMIN`（管理员）、`USER:<id>:<sortedAllowedAgents>`（已认证用户）或 `ANON`（未认证）。
- 解码与有效性强校验顺序：
  1. **语法与版本校验**：非合法 Base64URL、段数 != 5、版本 != `v1`、数字解析失败 → 抛 `InvalidSessionCursorException`；
  2. **筛选与主体指纹校验**：`decoded.filterHash16` != 当前查询重新计算的 `filterHash16` → 抛 `InvalidSessionCursorException`；
  3. **TTL 时效校验**：`clock.instant().isAfter(issuedAt.plus(cursorTtl))`（默认 `cursorTtl = PT24H`）→ 抛 `InvalidSessionCursorException`；
  4. **锚点一致性校验（存储层 O(1) 主键回查）**：
     - 查询 `SessionEntity anchor = repository.findById(decoded.sessionId)`；
     - 若 `anchor == null`（锚点会话已被删除）、或 `!anchor.getLastActiveAt().equals(decoded.lastActiveAt)`（锚点会话活跃时间已变动导致页边界失效）、或 `!accessAuthorizer.canViewSession(principal, restoreMeta(anchor))`（当前主体无权查看该锚点）→ 抛 `InvalidSessionCursorException`。
  - **关键不变量**：任何游标校验失败均立即终止请求并返回明确错误，**零写入、零隐式创建会话**。

---

## 3. SQLite 与 PostgreSQL 复用查询计划（零新 DDL）

### 3.1 既有表结构与索引（V3 + V8）

沿用 V3 `sessions` 表与 V8 扩列和索引：

```sql
-- V8 已建索引（无需本特性新增 DDL）：
-- CREATE INDEX IF NOT EXISTS idx_sessions_owner_profile_status_active
--     ON sessions (owner_principal_id, profile_name, status, last_active_at DESC);
```

| 列名 | SQLite 类型 | PostgreSQL 类型 | 本特性用途 |
| --- | --- | --- | --- |
| `session_id` | `TEXT PRIMARY KEY` | `VARCHAR(255) PRIMARY KEY` | Keyset tie-breaker、关键词模糊匹配、锚点 O(1) 主键校验 |
| `profile_name` | `TEXT NOT NULL` | `VARCHAR(255) NOT NULL` | Agent 精确筛选、关键词模糊匹配、`allowedAgents` 过滤 |
| `channel` | `TEXT NOT NULL` | `VARCHAR(32) NOT NULL` | 关键词模糊匹配、摘要展示 |
| `user_id` | `TEXT NOT NULL` | `VARCHAR(255) NOT NULL` | 摘要展示 |
| `status` | `TEXT NOT NULL` | `VARCHAR(16) NOT NULL` | 状态精确筛选（`active`/`archived`）、关键词匹配 |
| `created_at` | `INTEGER NOT NULL` | `TIMESTAMPTZ NOT NULL` | 摘要展示 |
| `last_active_at` | `INTEGER NOT NULL` | `TIMESTAMPTZ NOT NULL` | 时间区间筛选、主倒序排序键、Keyset 游标主维度 |
| `messages_json` | `TEXT NOT NULL` | `TEXT NOT NULL` | 仅计算 `messageCount`（**不参与 `keyword` 检索**） |
| `owner_principal_id` | `TEXT` | `VARCHAR(128)` | 018 归属授权下推（命中 V8 组合索引首列） |
| `visibility` | `TEXT NOT NULL DEFAULT 'unprotected'` | `VARCHAR(16) NOT NULL DEFAULT 'unprotected'` | 018 受保护会话隔离下推 |

### 3.2 统一参数化 Keyset 查询 SQL（SQLite / PostgreSQL 同构）

> 在 `JpaSessionManager` 中通过 JPA `CriteriaBuilder`（或标准 JPQL 参数绑定）生成完全等价的 SQLite / PostgreSQL 参数化查询；在轻命令 `SessionListCommand` 裸 JDBC 中使用同等参数化 `PreparedStatement`（禁止字符串拼接用户输入防 SQL 注入）。

```sql
SELECT
    s.session_id,
    s.profile_name,
    s.channel,
    s.user_id,
    s.status,
    s.created_at,
    s.last_active_at,
    s.messages_json,
    s.owner_principal_id,
    s.visibility
FROM sessions s
WHERE
    -- 1. 018 对象授权可见性下推（三档之一，按 Principal 静态拼装分支 + 绑定参数）：
    --    (a) ADMIN: 无可见性限制
    --    (b) 已认证非 ADMIN: (s.visibility = 'unprotected' OR s.owner_principal_id = :principalId)
    --        [若 allowedAgents 非空: AND s.profile_name IN (:allowedAgents)]
    --    (c) 未认证: s.visibility = 'unprotected'
    (s.visibility = 'unprotected' OR s.owner_principal_id = :principalId)
    -- 2. 多维可选筛选（仅当参数非空时附加谓词，确保 SQLite/PG 优化器充分命中索引）：
    AND (:profileName IS NULL OR s.profile_name = :profileName)
    AND (:status IS NULL OR s.status = :status)
    AND (:activeAfter IS NULL OR s.last_active_at >= :activeAfter)
    AND (:activeBefore IS NULL OR s.last_active_at <= :activeBefore)
    AND (
        :keywordPattern IS NULL
        OR LOWER(s.session_id)   LIKE :keywordPattern ESCAPE '\'
        OR LOWER(s.profile_name) LIKE :keywordPattern ESCAPE '\'
        OR LOWER(s.status)       LIKE :keywordPattern ESCAPE '\'
        OR LOWER(s.channel)      LIKE :keywordPattern ESCAPE '\'
    )
    -- 3. 确定性 Keyset 游标条件（仅当 cursor 非空且已通过锚点校验时附加）：
    AND (
        s.last_active_at < :cursorLastActiveAt
        OR (s.last_active_at = :cursorLastActiveAt AND s.session_id < :cursorSessionId)
    )
ORDER BY s.last_active_at DESC, s.session_id DESC
LIMIT :limitPlusOne;
```

### 3.3 SQLite 与 PostgreSQL 查询计划说明

- **为什么用动态 `CriteriaBuilder` / 动态 `PreparedStatement` 按需拼谓词（而非单一固定 SQL 里写 `:param IS NULL OR ...`）**：
  - SQLite 与 PostgreSQL 的查询规划器在遇到 `:param IS NULL OR col = :param` 时往往无法走索引区间扫描，会退化为全表扫描；
  - 动态按非空条件构造 `Predicate` 列表后：
    - 当 `owner_principal_id = :principalId` + `profile_name = :profileName` + `status = :status` 时，精确命中 V8 组合索引 `idx_sessions_owner_profile_status_active (owner_principal_id, profile_name, status, last_active_at DESC)`，免外部排序（`USE INDEX` / `Index Scan`）；
    - 当包含 `visibility = 'unprotected' OR owner_principal_id = :principalId` 时，SQLite / PG 可利用索引扫描并按 `LIMIT (limit + 1)` 提前短路；
    - SQLite 下 `last_active_at` 存储为 `INTEGER`（Epoch 毫秒，对应 `Hibernate` 的 `Instant` 映射），PostgreSQL 下为 `TIMESTAMPTZ`，JPA `CriteriaBuilder` 自动按方言绑定参数，轻命令裸 JDBC 对 SQLite 绑定 `Instant.toEpochMilli()`，双库语义完全一致。
- **既有 V3 测试库兼容（仅 `SessionListCommand` 轻命令）**：
  - `SessionListCommand` 裸 JDBC 查询前通过 `PRAGMA table_info(sessions)` 一次性探测是否含 `visibility` 列；若在纯 V3 夹具库（如既有 `SessionListCommandTest`）中不含该列，则跳过 `visibility` 谓词，确保零破坏。

---

## 4. 终端输入与视图状态流转图

```mermaid
stateDiagram-v2
    [*] --> SELECTING : chat --select
    [*] --> CHAT_IDLE : chat (default / --new / --session)

    SELECTING --> CHAT_IDLE : 选中有效会话 -> openConversation(selectedId)
    SELECTING --> [*] : 空结果 / 失效游标 / 取消 (创建 0 会话)

    CHAT_IDLE --> SELECTING : 输入 /sessions (经 TerminalInputArbiter)
    CHAT_IDLE --> RUNNING : 普通输入 / 经 021 放行的快捷命令
    CHAT_IDLE --> CHAT_IDLE : /view 切换 / /files 补全 / 越权命令被拒(DENIED)
    CHAT_IDLE --> [*] : /quit 或 EOF

    RUNNING --> RUNNING : 消费 RunEvent (TEXT_DELTA / TOOL_STARTED / TOOL_FINISHED) 或视图切换
    RUNNING --> WAITING_ASK_USER : InteractionTools -> ConsoleUserInteraction.ask()
    WAITING_ASK_USER --> RUNNING : TerminalInputArbiter(ASK_USER) 独占读入 1 行并交付工具
    RUNNING --> CHAT_IDLE : 收到唯一 RUN_TERMINAL -> 刷出缓冲并恢复 CHAT_LOOP 读权
```

### 状态不变量

1. 任意时刻最多只有一个调用方持有 `TerminalInputArbiter` 的 `ReentrantLock` 并从唯一 `BufferedReader` 读取输入。
2. 处于 `RUNNING` 或 `WAITING_ASK_USER` 期间，`CHAT_LOOP` **绝不**调用 `readLine()`；用户输入的一行在 `WAITING_ASK_USER` 下被 `ConsoleUserInteraction.ask(...)` **独占消费一次**，绝不会被 `CliChannel` 主循环二次消费。
3. 处于 `SELECTING` 时发生空结果、目标消失、游标失效或取消，状态机不经过 `SessionManager.open(...)`，保证**创建 0 条新会话**。
