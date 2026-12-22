-- Migration 004 for knowledge_db: drop the pre-seeded legal graph (legal documents are now uploaded per household).
-- Applied automatically by initdb/10-ragpos.sh on a fresh volume; for an existing volume run as a superuser:
--   psql -U postgres -d knowledge_db -v ON_ERROR_STOP=1 -f /db/migrations/knowledge_db/004_drop_legal_graph.sql
-- The DDL itself lives in ddl/004_drop_legal_graph.ddl.sql so rag-service tests can load the same text.
-- Old answers keep their stored citations of legal articles; they are shown as no longer current.

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_knowledge_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '004_drop_legal_graph'
) AS apply_migration \gset

\if :apply_migration
\ir ddl/004_drop_legal_graph.ddl.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('004_drop_legal_graph');
\else
\echo 'knowledge_db: 004_drop_legal_graph already applied; skipped.'
\endif

COMMIT;
