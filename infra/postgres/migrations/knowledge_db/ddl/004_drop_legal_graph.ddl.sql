-- Legal documents are no longer a shared, pre-seeded graph: each owner uploads the ones the household needs as
-- store_documents of category LAW. The graph tables go; the 'vi' text search configuration stays (store_chunks uses it).
DROP TABLE IF EXISTS legal_relations;
DROP TABLE IF EXISTS legal_nodes;
DROP TABLE IF EXISTS legal_documents;
