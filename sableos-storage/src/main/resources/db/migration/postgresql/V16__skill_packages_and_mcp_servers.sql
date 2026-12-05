-- V16: Skill 分发包版本登记与远端/本地 MCP 服务配置（028-skill-distribution-remote-mcp）
-- 手工维护脚本是表结构唯一权威——禁止用 ddl-auto 改结构。
-- 约束：Skill 绑定唯一事实源仍是 .sableos/agents/*/skills/ 相对软链接，不另建绑定表；
--       mcp_server_configs 仅存受控凭据引用 credential_ref，严禁落库明文密钥。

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
