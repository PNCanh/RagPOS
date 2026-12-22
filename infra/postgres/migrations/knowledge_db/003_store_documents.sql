-- Migration 003 for knowledge_db: per-tenant documents uploaded by the owner for the assistant.
-- Applied automatically by initdb/10-ragpos.sh on a fresh volume; for an existing volume run as a superuser:
--   psql -U postgres -d knowledge_db -v ON_ERROR_STOP=1 -f /db/migrations/knowledge_db/003_store_documents.sql
-- The DDL itself lives in ddl/003_store_documents.ddl.sql so rag-service tests can load the same text.
-- Needs 002_legal_graph first (pgvector extension and the 'vi' text search configuration).

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_knowledge_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_store_documents'
) AS apply_migration \gset

\if :apply_migration
\ir ddl/003_store_documents.ddl.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('003_store_documents');
\else
\echo 'knowledge_db: 003_store_documents already applied; skipped.'
\endif

COMMIT;
