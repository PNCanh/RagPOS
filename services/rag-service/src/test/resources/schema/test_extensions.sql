-- Test-only: in production the migration wrapper 002_legal_graph.sql creates these as superuser before the DDL.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS unaccent;
