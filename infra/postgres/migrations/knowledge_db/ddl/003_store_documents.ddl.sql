-- Files an owner uploads so the assistant can answer from them: legal documents (laws, decrees, circulars the household
-- needs) and store documents (policies, upcoming events, supplier lists...). Every row is scoped to one tenant; nothing
-- here is shared between households.

CREATE TABLE store_documents (
    document_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    category VARCHAR(10) NOT NULL CHECK (category IN ('LAW','STORE')),
    file_type VARCHAR(10) NOT NULL CHECK (file_type IN ('PDF','DOCX','XLSX','TXT')),
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    sha256 VARCHAR(64) NOT NULL,
    chunk_count INTEGER NOT NULL CHECK (chunk_count >= 0),
    uploaded_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, sha256),
    UNIQUE (tenant_id, document_id)
);
COMMENT ON TABLE store_documents IS
    'A file uploaded by the owner of one household, LAW (văn bản pháp luật) or STORE (tài liệu cửa hàng); its text is split into store_chunks. The same file (sha256) is stored once per tenant.';
CREATE INDEX store_documents_tenant_idx ON store_documents (tenant_id, created_at DESC);

CREATE TABLE store_chunks (
    chunk_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    document_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position >= 0),
    location TEXT NOT NULL,
    content TEXT NOT NULL,
    tsv TSVECTOR GENERATED ALWAYS AS (to_tsvector('vi', content)) STORED,
    embedding vector(384),
    embedding_model VARCHAR(80),
    UNIQUE (document_id, position),
    FOREIGN KEY (tenant_id, document_id) REFERENCES store_documents (tenant_id, document_id) ON DELETE CASCADE,
    CHECK ((embedding IS NULL) = (embedding_model IS NULL))
);
COMMENT ON TABLE store_chunks IS
    'A passage of a store document; location says where it came from ("trang 2", "Sheet Nhập kho, dòng 3-20"). embedding is empty when no model was available at upload.';
CREATE INDEX store_chunks_tenant_idx ON store_chunks (tenant_id, document_id, position);
CREATE INDEX store_chunks_tsv_idx ON store_chunks USING GIN (tsv);
CREATE INDEX store_chunks_embedding_idx ON store_chunks USING hnsw (embedding vector_cosine_ops);
