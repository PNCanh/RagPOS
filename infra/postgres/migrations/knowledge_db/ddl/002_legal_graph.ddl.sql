-- DDL of migration 002 for knowledge_db (SRS 2.2.5, 3.5, 5.5): legal documents, their Chương/Điều/Khoản/Điểm tree and
-- the relations between articles, with full-text search (accent-insensitive) and pgvector embeddings for hybrid retrieval.
-- Included by ../002_legal_graph.sql (psql wrapper) and copied into rag-service tests. Extensions vector and unaccent
-- must already exist in the database (the wrapper creates them as superuser).

-- Accent-insensitive Vietnamese text search: plain word tokens, folded through unaccent. Both the indexed text and the
-- queries go through this configuration, so "le phi mon bai" matches "lệ phí môn bài".
CREATE TEXT SEARCH CONFIGURATION vi (COPY = simple);
ALTER TEXT SEARCH CONFIGURATION vi
    ALTER MAPPING FOR asciiword, asciihword, hword_asciipart, word, hword, hword_part
    WITH unaccent, simple;

CREATE TABLE legal_documents (
    document_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    doc_number VARCHAR(60) NOT NULL UNIQUE,
    title TEXT NOT NULL,
    doc_type VARCHAR(15) NOT NULL CHECK (doc_type IN ('LUAT','NGHI_QUYET','NGHI_DINH','THONG_TU')),
    field VARCHAR(15) NOT NULL CHECK (field IN ('THUE','DANG_KY_KD','HOA_DON','KE_TOAN','LAO_DONG','KHAC')),
    issuer VARCHAR(120) NOT NULL,
    issued_date DATE NOT NULL,
    effective_date DATE,
    effective_status VARCHAR(20) NOT NULL CHECK (effective_status IN ('CON_HIEU_LUC','SUA_DOI_BO_SUNG','HET_HIEU_LUC')),
    source_url TEXT,
    summary TEXT,
    source_version INTEGER NOT NULL DEFAULT 1 CHECK (source_version > 0),
    seed_hash VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
COMMENT ON TABLE legal_documents IS
    'One legal document (Luật, Nghị quyết, Nghị định, Thông tư) with its effective status; source_version increases whenever the seed text changes so citations can name the version they quoted.';

CREATE TABLE legal_nodes (
    node_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id UUID NOT NULL REFERENCES legal_documents(document_id) ON DELETE CASCADE,
    parent_id UUID REFERENCES legal_nodes(node_id) ON DELETE CASCADE,
    node_key VARCHAR(60) NOT NULL,
    level VARCHAR(10) NOT NULL CHECK (level IN ('CHUONG','DIEU','KHOAN','DIEM')),
    label VARCHAR(60) NOT NULL,
    heading TEXT,
    content TEXT,
    path TEXT NOT NULL,
    position INTEGER NOT NULL CHECK (position >= 0),
    tsv TSVECTOR GENERATED ALWAYS AS (
        setweight(to_tsvector('vi', coalesce(heading, '')), 'A') ||
        setweight(to_tsvector('vi', coalesce(content, '')), 'B')
    ) STORED,
    embedding vector(1536),
    embedding_model VARCHAR(80),
    source_version INTEGER NOT NULL DEFAULT 1 CHECK (source_version > 0),
    UNIQUE (document_id, node_key),
    CHECK (level = 'CHUONG' OR content IS NOT NULL),
    CHECK ((embedding IS NULL) = (embedding_model IS NULL))
);
COMMENT ON TABLE legal_nodes IS
    'Chương/Điều/Khoản/Điểm of a document as a tree (parent_id). path is the human-readable chain ("Chương VIII › Điều 79 › Khoản 1"); tsv is the accent-insensitive search vector; embedding is filled only when an embedding model is configured.';
CREATE INDEX legal_nodes_document_idx ON legal_nodes (document_id, position);
CREATE INDEX legal_nodes_parent_idx ON legal_nodes (parent_id);
CREATE INDEX legal_nodes_tsv_idx ON legal_nodes USING GIN (tsv);
CREATE INDEX legal_nodes_embedding_idx ON legal_nodes USING hnsw (embedding vector_cosine_ops);

CREATE TABLE legal_relations (
    relation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    from_node_id UUID NOT NULL REFERENCES legal_nodes(node_id) ON DELETE CASCADE,
    to_node_id UUID NOT NULL REFERENCES legal_nodes(node_id) ON DELETE CASCADE,
    relation_type VARCHAR(10) NOT NULL CHECK (relation_type IN ('GUIDES','AMENDS','REPLACES','REFERS')),
    note TEXT,
    UNIQUE (from_node_id, to_node_id, relation_type),
    CHECK (from_node_id <> to_node_id)
);
COMMENT ON TABLE legal_relations IS
    'Directed edges between articles of (usually) different documents: GUIDES (hướng dẫn), AMENDS (sửa đổi, bổ sung), REPLACES (thay thế), REFERS (dẫn chiếu). Retrieval expands a hit along these edges.';
CREATE INDEX legal_relations_to_idx ON legal_relations (to_node_id);
