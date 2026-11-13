-- Optional SQL conversation storage, Word sections 5.2.9.1-5.2.9.2.
-- Legal documents/nodes/relations belong to the separately specified Knowledge Graph store.
CREATE TABLE conversations (
    conversation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    user_id UUID NOT NULL,
    title VARCHAR(200),
    status VARCHAR(15) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CLOSED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,conversation_id)
);
CREATE INDEX conversations_owner_idx ON conversations (tenant_id,user_id,updated_at DESC);
CREATE TABLE conversation_messages (
    message_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    conversation_id UUID NOT NULL,
    sequence_no INTEGER NOT NULL CHECK (sequence_no > 0),
    role VARCHAR(10) NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content TEXT NOT NULL,
    citations JSONB,
    answer_status VARCHAR(20) CHECK (answer_status IN ('ANSWERED','NO_EVIDENCE','OUT_OF_SCOPE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,conversation_id,sequence_no),
    UNIQUE (tenant_id,message_id),
    FOREIGN KEY (tenant_id,conversation_id) REFERENCES conversations(tenant_id,conversation_id) ON DELETE RESTRICT
);
-- KnowledgeGraph service checks ownership/access and verifies citation IDs and source versions.
-- citations is a logical reference: no FK into Auth or into the graph store.
