-- Migration 002 for knowledge_db: legal knowledge graph in PostgreSQL + pgvector (SRS 2.2.5, 3.5, 5.5; decisions.md).
-- Applied automatically by initdb/10-ragpos.sh on a fresh volume; for an existing volume run as a superuser:
--   psql -U postgres -d knowledge_db -v ON_ERROR_STOP=1 -f /db/migrations/knowledge_db/002_legal_graph.sql
-- The DDL itself lives in ddl/002_legal_graph.ddl.sql so rag-service tests can load the same text.

\set ON_ERROR_STOP on
BEGIN;

-- Extensions need a superuser (or the trusted-extension path); created before switching to the application role.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS unaccent;

SET LOCAL ROLE ragpos_knowledge_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_legal_graph'
) AS apply_migration \gset

\if :apply_migration
\ir ddl/002_legal_graph.ddl.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_legal_graph');
\else
\echo 'knowledge_db: 002_legal_graph already applied; skipped.'
\endif

COMMIT;
