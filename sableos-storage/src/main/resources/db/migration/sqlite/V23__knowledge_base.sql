-- V23: 063-knowledge-base 知识库、双缓冲索引代、文档、分块与向量（SQLite 档）。
-- 表结构唯一权威是此处；禁止 ddl-auto 改结构。
-- 双缓冲：knowledge_index_generations 每库至多一条 ACTIVE；切换只在单事务内完成。

CREATE TABLE IF NOT EXISTS knowledge_bases (
    id                    TEXT    PRIMARY KEY,
    name                  TEXT    NOT NULL,
    description           TEXT,
    embedding_provider    TEXT,
    embedding_model       TEXT,
    embedding_dim         INTEGER,
    chunk_size            INTEGER NOT NULL,
    chunk_overlap         INTEGER NOT NULL,
    active_generation_id  TEXT,
    status                TEXT    NOT NULL,
    created_at            INTEGER NOT NULL,
    updated_at            INTEGER NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_bases_name
    ON knowledge_bases (name);

CREATE TABLE IF NOT EXISTS knowledge_index_generations (
    id              TEXT    PRIMARY KEY,
    kb_id           TEXT    NOT NULL,
    generation_no   INTEGER NOT NULL,
    status          TEXT    NOT NULL,
    embedding_dim   INTEGER,
    doc_count       INTEGER NOT NULL DEFAULT 0,
    chunk_count     INTEGER NOT NULL DEFAULT 0,
    error_summary   TEXT,
    created_at      INTEGER NOT NULL,
    activated_at    INTEGER
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_generations_kb_no
    ON knowledge_index_generations (kb_id, generation_no);
CREATE INDEX IF NOT EXISTS idx_knowledge_generations_kb_status
    ON knowledge_index_generations (kb_id, status);
-- 单库至多一条 ACTIVE：并发切代时数据库本身兜底，不依赖应用层自觉。
CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_generations_one_active
    ON knowledge_index_generations (kb_id)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS knowledge_documents (
    id             TEXT    PRIMARY KEY,
    kb_id          TEXT    NOT NULL,
    path           TEXT    NOT NULL,
    title          TEXT    NOT NULL,
    content_type   TEXT    NOT NULL,
    sha256         TEXT    NOT NULL,
    size_bytes     INTEGER NOT NULL,
    status         TEXT    NOT NULL,
    error_summary  TEXT,
    created_at     INTEGER NOT NULL,
    updated_at     INTEGER NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_documents_kb_sha256
    ON knowledge_documents (kb_id, sha256);
CREATE INDEX IF NOT EXISTS idx_knowledge_documents_kb_created
    ON knowledge_documents (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS knowledge_chunks (
    id              TEXT    PRIMARY KEY,
    kb_id           TEXT    NOT NULL,
    generation_id   TEXT    NOT NULL,
    doc_id          TEXT    NOT NULL,
    doc_path        TEXT    NOT NULL,
    title           TEXT    NOT NULL,
    heading_path    TEXT    NOT NULL DEFAULT '',
    chunk_index     INTEGER NOT NULL,
    start_line      INTEGER NOT NULL,
    end_line        INTEGER NOT NULL,
    start_page      INTEGER,
    end_page        INTEGER,
    content         TEXT    NOT NULL,
    token_estimate  INTEGER NOT NULL,
    content_sha256  TEXT    NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_chunks_generation_doc_index
    ON knowledge_chunks (generation_id, doc_id, chunk_index);
CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_generation
    ON knowledge_chunks (generation_id);
CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_kb_doc
    ON knowledge_chunks (kb_id, doc_id);

CREATE TABLE IF NOT EXISTS knowledge_embeddings (
    chunk_id       TEXT    PRIMARY KEY,
    kb_id          TEXT    NOT NULL,
    generation_id  TEXT    NOT NULL,
    embedding_dim  INTEGER NOT NULL,
    vector_blob    BLOB    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_knowledge_embeddings_generation
    ON knowledge_embeddings (generation_id);

-- 关键词路：FTS5 外部同步表。content/heading_path 入倒排，标识列仅供 join 回真实分块。
CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_chunks_fts USING fts5(
    chunk_id UNINDEXED,
    kb_id UNINDEXED,
    generation_id UNINDEXED,
    content,
    heading_path,
    tokenize = 'unicode61 remove_diacritics 2'
);

CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_ai
AFTER INSERT ON knowledge_chunks BEGIN
    INSERT INTO knowledge_chunks_fts(rowid, chunk_id, kb_id, generation_id, content, heading_path)
    VALUES (new.rowid, new.id, new.kb_id, new.generation_id, new.content, new.heading_path);
END;

CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_ad
AFTER DELETE ON knowledge_chunks BEGIN
    DELETE FROM knowledge_chunks_fts WHERE rowid = old.rowid;
END;

CREATE TRIGGER IF NOT EXISTS knowledge_chunks_fts_au
AFTER UPDATE ON knowledge_chunks BEGIN
    DELETE FROM knowledge_chunks_fts WHERE rowid = old.rowid;
    INSERT INTO knowledge_chunks_fts(rowid, chunk_id, kb_id, generation_id, content, heading_path)
    VALUES (new.rowid, new.id, new.kb_id, new.generation_id, new.content, new.heading_path);
END;
