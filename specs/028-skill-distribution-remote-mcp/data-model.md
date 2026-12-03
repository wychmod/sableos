# Data Model: Skill 分发与远端 MCP（028）

> Flyway 版本严格按跨特性基线分配为 **`V16__skill_packages_and_mcp_servers.sql`**，遵循 SQLite / PostgreSQL 双轨迁移（`ddl-auto=none`）。表结构权威以本文件定义的 DDL 为准。

## 1. 持久化实体与关系概览

```mermaid
erDiagram
    skill_packages {
        INTEGER id PK "SQLite AUTOINCREMENT / PG BIGSERIAL"
        TEXT name "Skill 唯一名（与 .sableos/skills/<name> 一致）"
        TEXT version "语义版本或发布标签，(name, version) 唯一"
        TEXT source_type "ZIP_ARCHIVE | DIRECTORY_SNAPSHOT | LOCAL_PATH"
        TEXT source_ref "管理员提供的来源标识（脱敏/无凭据）"
        TEXT sha256 "规范化内容 SHA-256 十六进制（64 位）"
        TEXT description "SKILL.md frontmatter description"
        INTEGER total_bytes "包体总字节数"
        INTEGER file_count "包内文件总数"
        TEXT status "ACTIVE | SUPERSEDED | REMOVED | REJECTED"
        TEXT validation_summary "校验结论与静态脚本清单摘要"
        TEXT imported_by "操作管理员 Principal.id"
        INTEGER imported_at "导入时间（SQLite epoch ms / PG TIMESTAMPTZ）"
        INTEGER activated_at "生效时间（可空）"
        INTEGER updated_at "更新时间"
    }

    mcp_server_configs {
        TEXT name PK "MCP 服务全局唯一名"
        TEXT transport "STDIO | STREAMABLE_HTTP"
        INTEGER enabled "SQLite 0/1 / PG BOOLEAN，默认启用"
        TEXT command "stdio 启动命令（STREAMABLE_HTTP 为空）"
        TEXT env_json "stdio 环境变量 JSON（仅安全配置或引用）"
        TEXT url "Streamable HTTP 端点 URL（STDIO 为空，严禁含 userinfo）"
        TEXT credential_ref "受控凭据引用（env:XXX 或 config:XXX，严禁明文）"
        TEXT auth_header_name "认证头名，默认 Authorization"
        TEXT auth_scheme "认证前缀，默认 Bearer（空串表示裸值）"
        INTEGER connect_timeout_ms "连接超时（ms，默认 10000）"
        INTEGER read_timeout_ms "读取/请求超时（ms，默认 30000）"
        TEXT created_by "创建管理员 Principal.id"
        INTEGER created_at "创建时间"
        INTEGER updated_at "更新时间"
    }
```

> **重要不变量**：
> 1. **Skill 绑定不入库**：Agent 与 Skill 的绑定关系**唯一真相源**仍是文件系统 `.sableos/agents/<agentName>/skills/<skillName>` 相对软链接，因此本迁移**不建** `agent_skill_bindings` 表。
> 2. **MCP 运行态不入库**：连接可用状态（`AVAILABLE`/`UNREACHABLE`/`UNCONFIGURED`/`UNCHECKED`）、加载工具数、失败摘要与 `lastCheckedAt` 属于进程内实时观测态，由 `McpServerRegistry`（`McpClientService`）以 `ConcurrentHashMap<String, McpStatusSnapshot>` 维护，进程重启后从配置重建。
> 3. **凭据明文不入库**：`mcp_server_configs.credential_ref` 只存受控引用键（`env:` / `config:`），严禁存放原始 token 或密码。

## 2. Flyway 双轨迁移 DDL（`V16__skill_packages_and_mcp_servers.sql`）

### 2.1 SQLite：`sableos-storage/src/main/resources/db/migration/sqlite/V16__skill_packages_and_mcp_servers.sql`

```sql
-- V16：Skill 分发包版本登记与远端/本地 MCP 服务配置（028-skill-distribution-remote-mcp）。
-- 约束：Skill 绑定唯一事实源仍是 .sableos/agents/*/skills/ 相对软链接，不另建绑定表；
--       mcp_server_configs 仅存受控凭据引用 credential_ref，严禁落库明文密钥。

CREATE TABLE IF NOT EXISTS skill_packages (
    id                 INTEGER PRIMARY KEY AUTOINCREMENT,
    name               TEXT    NOT NULL,
    version            TEXT    NOT NULL,
    source_type        TEXT    NOT NULL,
    source_ref         TEXT    NOT NULL,
    sha256             TEXT    NOT NULL,
    description        TEXT,
    total_bytes        INTEGER NOT NULL,
    file_count         INTEGER NOT NULL,
    status             TEXT    NOT NULL,
    validation_summary TEXT,
    imported_by        TEXT    NOT NULL,
    imported_at        INTEGER NOT NULL,
    activated_at       INTEGER,
    updated_at         INTEGER NOT NULL,
    UNIQUE (name, version)
);

CREATE INDEX IF NOT EXISTS idx_skill_packages_name_status
    ON skill_packages (name, status);

CREATE UNIQUE INDEX IF NOT EXISTS uq_skill_packages_single_active
    ON skill_packages (name)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS mcp_server_configs (
    name               TEXT    PRIMARY KEY,
    transport          TEXT    NOT NULL,
    enabled            INTEGER NOT NULL DEFAULT 1,
    command            TEXT,
    env_json           TEXT    NOT NULL DEFAULT '{}',
    url                TEXT,
    credential_ref     TEXT,
    auth_header_name   TEXT    NOT NULL DEFAULT 'Authorization',
    auth_scheme        TEXT    NOT NULL DEFAULT 'Bearer',
    connect_timeout_ms INTEGER NOT NULL DEFAULT 10000,
    read_timeout_ms    INTEGER NOT NULL DEFAULT 30000,
    created_by         TEXT    NOT NULL,
    created_at         INTEGER NOT NULL,
    updated_at         INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_mcp_server_configs_transport_enabled
    ON mcp_server_configs (transport, enabled);
```

### 2.2 PostgreSQL：`sableos-storage/src/main/resources/db/migration/postgresql/V16__skill_packages_and_mcp_servers.sql`

```sql
-- V16：Skill 分发包版本登记与远端/本地 MCP 服务配置（028-skill-distribution-remote-mcp）。

CREATE TABLE IF NOT EXISTS skill_packages (
    id                 BIGSERIAL    PRIMARY KEY,
    name               VARCHAR(64)  NOT NULL,
    version            VARCHAR(64)  NOT NULL,
    source_type        VARCHAR(32)  NOT NULL,
    source_ref         TEXT         NOT NULL,
    sha256             VARCHAR(64)  NOT NULL,
    description        TEXT,
    total_bytes        BIGINT       NOT NULL,
    file_count         INTEGER      NOT NULL,
    status             VARCHAR(24)  NOT NULL,
    validation_summary TEXT,
    imported_by        VARCHAR(128) NOT NULL,
    imported_at        TIMESTAMPTZ  NOT NULL,
    activated_at       TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_skill_packages_name_version UNIQUE (name, version)
);

CREATE INDEX IF NOT EXISTS idx_skill_packages_name_status
    ON skill_packages (name, status);

CREATE UNIQUE INDEX IF NOT EXISTS uq_skill_packages_single_active
    ON skill_packages (name)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS mcp_server_configs (
    name               VARCHAR(64)  PRIMARY KEY,
    transport          VARCHAR(32)  NOT NULL,
    enabled            BOOLEAN      NOT NULL DEFAULT TRUE,
    command            TEXT,
    env_json           TEXT         NOT NULL DEFAULT '{}',
    url                TEXT,
    credential_ref     VARCHAR(255),
    auth_header_name   VARCHAR(128) NOT NULL DEFAULT 'Authorization',
    auth_scheme        VARCHAR(64)  NOT NULL DEFAULT 'Bearer',
    connect_timeout_ms INTEGER      NOT NULL DEFAULT 10000,
    read_timeout_ms    INTEGER      NOT NULL DEFAULT 30000,
    created_by         VARCHAR(128) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_mcp_server_configs_transport_enabled
    ON mcp_server_configs (transport, enabled);
```

> **部分唯一索引说明**：SQLite 3.8.0+（本仓锁定 SQLite JDBC `3.53.4.0`）与 PostgreSQL 均原生支持 `CREATE UNIQUE INDEX ... WHERE status = 'ACTIVE'`，在数据库层兜底「同一个 Skill 名称同一时刻至多只有一个 `ACTIVE` 版本」。

## 3. 运行时快照模型

### 3.1 `McpStatusSnapshot`（内存只读状态，028 维护、031 直接复用）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `serverName` | `String` | MCP 服务唯一名 |
| `transport` | `McpTransportType` | `STDIO` 或 `STREAMABLE_HTTP` |
| `enabled` | `boolean` | 是否启用；禁用时状态固定为 `UNCHECKED` 且零注册工具 |
| `source` | `McpServerSource` | `YAML_FILE` 或 `DATABASE`（配置来源溯源） |
| `endpointSummary` | `String` | 安全摘要：`STDIO` 仅可执行文件 basename；`STREAMABLE_HTTP` 仅 `scheme://host[:port]/path`（剥离 query 与 userinfo） |
| `credentialStatus` | `CredentialStatus` | `NOT_REQUIRED` / `CONFIGURED` / `MISSING` |
| `credentialRef` | `String`（可空） | 仅引用名（如 `env:MCP_REMOTE_TOKEN`），严禁明文 |
| `status` | `McpServerStatus` | `AVAILABLE` / `UNREACHABLE` / `UNCONFIGURED` / `UNCHECKED` |
| `loadedToolCount` | `int` | 当前已成功加载并处于可用状态的工具数（非 `AVAILABLE` 时为 `0`） |
| `loadedToolNames` | `List<String>` | 当前可用工具名不可变列表（保序） |
| `failureSummary` | `String`（可空） | 经 `SensitiveDataSanitizer` 脱敏并截断 ≤ 240 字符的可诊断摘要；`AVAILABLE`/`UNCHECKED` 时为 `null` |
| `lastCheckedAt` | `Instant`（可空） | 最近一次连接或刷新完成时间；`UNCHECKED` 时为 `null` |
| `configVersion` | `long` | 单调递增观测版本号（每次配置变更或刷新 +1），供 031 报告观测版本 |

### 3.2 `SkillBindingImpact`（按需扫描相对软链接生成）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `skillName` | `String` | Skill 名 |
| `currentVersion` | `String`（可空） | 当前 `ACTIVE` 版本（新导入首次为 `null`） |
| `boundAgents` | `List<String>` | 当前通过有效相对软链接绑定该 Skill 的 Agent 名列表（按字典序） |
| `hasBrokenLinks` | `boolean` | 是否存在指向该 Skill 名但已断裂的软链接 |
| `brokenLinkAgents` | `List<String>` | 持有断链的 Agent 名列表（按字典序） |

## 4. 状态机

### 4.1 Skill 包生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> STAGING : 管理员发起导入（通过 401/403 鉴权）
    STAGING --> REJECTED : 结构/越界/超体积/缺SKILL.md/重复版本失败（清理暂存，保留原 ACTIVE）
    STAGING --> ACTIVE : 校验通过 + 原子切换 .sableos/skills/<name> + 落库成功
    ACTIVE --> SUPERSEDED : 同名新版本导入并原子切换成功
    ACTIVE --> REMOVED : 零 Agent 软链引用 + 管理员删除（有引用时拒绝 409，保持 ACTIVE）
    REJECTED --> [*]
    SUPERSEDED --> [*]
    REMOVED --> [*]
```

> 注：`STAGING` 为内存与 `.staging/` 目录的短暂过渡态，不落 `skill_packages` 表；验证失败可不写表（直接抛 `SkillValidationException`）或在需要留痕时仅在独立审计日志记录，**绝不触动已有 `ACTIVE` 行与目录**。

### 4.2 MCP 服务连接状态机

```mermaid
stateDiagram-v2
    [*] --> UNCHECKED : 配置加载或管理员新增（connectNow=false / enabled=false）
    UNCHECKED --> UNCONFIGURED : 连接前检查发现 credentialRef 缺失或 URL/命令配置不完整
    UNCHECKED --> AVAILABLE : 沙箱放行 + initialize & listTools 成功（注册工具并标记可用）
    UNCHECKED --> UNREACHABLE : 沙箱拒绝 / 超时 / TLS / 401 / 403 / 传输错误（零阻断）
    AVAILABLE --> AVAILABLE : 显式 refresh 成功（增量同步新增/删除工具）
    AVAILABLE --> UNREACHABLE : 显式 disconnect 或 refresh 失联（关闭连接，全部归属工具标记 UNAVAILABLE）
    AVAILABLE --> UNCONFIGURED : 更新配置后凭据引用缺失（关闭旧连接，工具标记 UNAVAILABLE）
    UNREACHABLE --> AVAILABLE : 显式 refresh 重连成功（重新注册并恢复可用）
    UNCONFIGURED --> AVAILABLE : 凭据就绪后显式 refresh 成功
    AVAILABLE --> [*] : removeServer（断连 + 注销全部归属工具 + 删除 DB 配置）
    UNREACHABLE --> [*] : removeServer
    UNCONFIGURED --> [*] : removeServer
    UNCHECKED --> [*] : removeServer
```

## 5. 字段与边界校验规则

| 对象 | 字段 | 规则 | 失败映射 |
| --- | --- | --- | --- |
| Skill 包 | `name` | 匹配 `^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`，不得为 `.` 或 `..` | `400` (`INVALID_NAME`) |
| Skill 包 | `version` | 匹配 `^[A-Za-z0-9][A-Za-z0-9_.+-]{0,63}$`，且 `(name, version)` 不可重复 | `400` / `409` (`DUPLICATE_VERSION`) |
| Skill 包 | 包内路径 | 禁止前导 `/`、`\`、盘符、`..`、`\0`、软链条目 | `400` (`PATH_TRAVERSAL` / `SYMLINK_ESCAPE`) |
| Skill 包 | 包体积与文件数 | 默认单文件 `≤ 1 MiB`、整包解压后 `≤ 5 MiB`、文件数 `≤ 100`（可经 `sableos.skill.import.*` 配置） | `400` (`OVERSIZE_FILE` / `OVERSIZE_PACKAGE` / `TOO_MANY_FILES`) |
| Skill 包 | `SKILL.md` | 根目录必含 `SKILL.md`，frontmatter 必含非空 `name` 与 `description` | `400` (`MISSING_SKILL_MD` / `INVALID_FRONTMATTER`) |
| Skill 删除 | 绑定引用 | `.sableos/agents/*/skills/` 任一相对软链指向该 Skill 时拒绝删除 | `409` (`SKILL_IN_USE`，附 `boundAgents`) |
| MCP 服务 | `name` | 匹配 `^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$` | `400` |
| MCP 服务 | `transport` | `STDIO` 或 `STREAMABLE_HTTP`（兼容解析 `stdio` / `streamable_http` / `streamable-http`） | `400` |
| MCP 服务 | `command` | `STDIO` 时必填且非空；`STREAMABLE_HTTP` 时须为空 | `400` |
| MCP 服务 | `url` | `STREAMABLE_HTTP` 时必填，须为 `http`/`https`、含合法 `host`、**禁止 `userInfo`**、通过 `Sandbox.enforce(HTTP_REQUEST, url)` | `400` / `403` |
| MCP 服务 | `credentialRef` | 可空；非空时必须匹配 `^(env:[A-Za-z_][A-Za-z0-9_]*|config:[A-Za-z0-9_.-]+)$`，拒绝裸密钥 | `400` |
| MCP 服务 | `connectTimeoutMs` / `readTimeoutMs` | `connectTimeoutMs ∈ [500, 60000]`（默认 `10000`）；`readTimeoutMs ∈ [1000, 300000]`（默认 `30000`） | `400` |
