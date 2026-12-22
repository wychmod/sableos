-- V23: 063-knowledge-base 知识库、双缓冲索引代、文档、分块与向量（PostgreSQL 档）。
-- 表结构唯一权威是此处；禁止 ddl-auto 改结构。

CREATE TABLE IF NOT EXISTS knowledge_bases (
    id                    VARCHAR(64)  PRIMARY KEY,
    name                  VARCHAR(255) NOT NULL,
    description           TEXT,
    embedding_provider    VARCHAR(128),
    embedding_model       VARCHAR(255),
    embedding_dim         INTEGER,
    chunk_size            INTEGER      NOT NULL,
    chunk_overlap         INTEGER      NOT NULL,
    active_generation_id  VARCHAR(64),
    status                VARCHAR(32)  NOT NULL,
    created_at            TIMESTAMPTZ  NOT NULL,
    updated_at            TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_bases_name
    ON knowledge_bases (name);

CREATE TABLE IF NOT EXISTS knowledge_index_generations (
    id              VARCHAR(64) PRIMARY KEY,
    kb_id           VARCHAR(64) NOT NULL,
    generation_no   BIGINT      NOT NULL,
    status          VARCHAR(32) NOT NULL,
    embedding_dim   INTEGER,
    doc_count       INTEGER     NOT NULL DEFAULT 0,
    chunk_count     INTEGER     NOT NULL DEFAULT 0,
    error_summary   TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    activated_at    TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_generations_kb_no
    ON knowledge_index_generations (kb_id, generation_no);
CREATE INDEX IF NOT EXISTS idx_knowledge_generations_kb_status
    ON knowledge_index_generations (kb_id, status);
CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_generations_one_active
    ON knowledge_index_generations (kb_id)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS knowledge_documents (
    id             VARCHAR(64)  PRIMARY KEY,
    kb_id          VARCHAR(64)  NOT NULL,
    path           TEXT         NOT NULL,
    title          VARCHAR(512) NOT NULL,
    content_type   VARCHAR(255) NOT NULL,
    sha256         VARCHAR(64)  NOT NULL,
    size_bytes     BIGINT       NOT NULL,
    status         VARCHAR(32)  NOT NULL,
    error_summary  TEXT,
    created_at     TIMESTAMPTZ  NOT NULL,
    updated_at     TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_documents_kb_sha256
    ON knowledge_documents (kb_id, sha256);
CREATE INDEX IF NOT EXISTS idx_knowledge_documents_kb_created
    ON knowledge_documents (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS knowledge_chunks (
    id              VARCHAR(64)  PRIMARY KEY,
    kb_id           VARCHAR(64)  NOT NULL,
    generation_id   VARCHAR(64)  NOT NULL,
    doc_id          VARCHAR(64)  NOT NULL,
    doc_path        TEXT         NOT NULL,
    title           VARCHAR(512) NOT NULL,
    heading_path    TEXT         NOT NULL DEFAULT '',
    chunk_index     INTEGER      NOT NULL,
    start_line      INTEGER      NOT NULL,
    end_line        INTEGER      NOT NULL,
    start_page      INTEGER,
    end_page        INTEGER,
    content         TEXT         NOT NULL,
    token_estimate  INTEGER      NOT NULL,
    content_sha256  VARCHAR(64)  NOT NULL,
    search_vector   TSVECTOR GENERATED ALWAYS AS (
        to_tsvector('simple', coalesce(heading_path, '') || ' ' || coalesce(content, ''))
    ) STORED
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_chunks_generation_doc_index
    ON knowledge_chunks (generation_id, doc_id, chunk_index);
CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_generation
    ON knowledge_chunks (generation_id);
CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_kb_doc
    ON knowledge_chunks (kb_id, doc_id);
CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_search_vector
    ON knowledge_chunks USING GIN (search_vector);

CREATE TABLE IF NOT EXISTS knowledge_embeddings (
    chunk_id       VARCHAR(64) PRIMARY KEY,
    kb_id          VARCHAR(64) NOT NULL,
    generation_id  VARCHAR(64) NOT NULL,
    embedding_dim  INTEGER     NOT NULL,
    vector_blob    BYTEA       NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_knowledge_embeddings_generation
    ON knowledge_embeddings (generation_id);
