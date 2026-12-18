package com.ragpos.rag_service.adapter.out.persistence;

import com.ragpos.rag_service.application.query.LawViews.DocumentView;
import com.ragpos.rag_service.application.query.LawViews.NodeRef;
import com.ragpos.rag_service.application.query.LawViews.NodeView;
import com.ragpos.rag_service.application.query.LawViews.RelationView;
import com.ragpos.rag_service.application.seed.SeedFile.SeedDocument;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** All SQL of the legal graph: documents, node tree, relations, full-text and vector retrieval, embeddings. */
@Repository
public class LegalGraphRepository {

    /** Optional filters shared by document listing and search. */
    public record Filters(String docType, String field, String effectiveStatus) {
        public static final Filters NONE = new Filters(null, null, null);
    }

    public record SeedState(UUID documentId, String seedHash, int sourceVersion) {
    }

    public record FullTextHit(UUID nodeId, double rank, String snippet) {
    }

    public record SemanticHit(UUID nodeId, double similarity) {
    }

    /** A node ref plus its parent, so search can collapse an article and its own clauses. */
    public record RefRow(NodeRef ref, UUID parentId, String content) {
    }

    public record EmbeddingTask(UUID nodeId, String text) {
    }

    private static final String DOCUMENT_SELECT = """
            SELECT d.document_id, d.doc_number, d.title, d.doc_type, d.field, d.issuer, d.issued_date, d.effective_date,
                   d.effective_status, d.source_url, d.summary, d.source_version,
                   (SELECT count(*) FROM legal_nodes n WHERE n.document_id = d.document_id AND n.level = 'DIEU') AS article_count
            FROM legal_documents d
            """;

    private static final RowMapper<DocumentView> DOCUMENT = (rs, i) -> new DocumentView(
            rs.getObject("document_id", UUID.class), rs.getString("doc_number"), rs.getString("title"), rs.getString("doc_type"),
            rs.getString("field"), rs.getString("issuer"), rs.getObject("issued_date", LocalDate.class),
            rs.getObject("effective_date", LocalDate.class), rs.getString("effective_status"), rs.getString("source_url"),
            rs.getString("summary"), rs.getInt("source_version"), rs.getInt("article_count"));

    private static final String NODE_SELECT = """
            SELECT n.node_id, n.document_id, n.parent_id, n.node_key, n.level, n.label, n.heading, n.content, n.path, n.position
            FROM legal_nodes n
            """;

    private static final RowMapper<NodeView> NODE = (rs, i) -> new NodeView(
            rs.getObject("node_id", UUID.class), rs.getObject("document_id", UUID.class), rs.getObject("parent_id", UUID.class),
            rs.getString("node_key"), rs.getString("level"), rs.getString("label"), rs.getString("heading"),
            rs.getString("content"), rs.getString("path"), rs.getInt("position"));

    private static final String REF_SELECT = """
            SELECT n.node_id, n.document_id, d.doc_number, d.title, d.doc_type, d.field, d.effective_status, d.source_version,
                   n.level, n.label, n.heading, n.path, n.parent_id, n.content
            FROM legal_nodes n JOIN legal_documents d ON d.document_id = n.document_id
            """;

    private final JdbcTemplate jdbc;

    public LegalGraphRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- documents -------------------------------------------------------------------------------------------------

    public List<DocumentView> documents(String q, Filters filters) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (q != null && !q.isBlank()) {
            where.append(" AND (d.doc_number ILIKE ? OR to_tsvector('vi', d.title || ' ' || coalesce(d.summary, '')) @@ websearch_to_tsquery('vi', ?))");
            args.add("%" + q.trim() + "%");
            args.add(q.trim());
        }
        appendFilters(where, args, filters);
        where.append(" ORDER BY d.effective_status = 'HET_HIEU_LUC', d.issued_date DESC, d.doc_number");
        return jdbc.query(DOCUMENT_SELECT + where, DOCUMENT, args.toArray());
    }

    public Optional<DocumentView> document(UUID documentId) {
        return jdbc.query(DOCUMENT_SELECT + " WHERE d.document_id = ?", DOCUMENT, documentId).stream().findFirst();
    }

    public Optional<SeedState> seedState(String docNumber) {
        return jdbc.query("SELECT document_id, seed_hash, source_version FROM legal_documents WHERE doc_number = ?",
                (rs, i) -> new SeedState(rs.getObject("document_id", UUID.class), rs.getString("seed_hash"), rs.getInt("source_version")),
                docNumber).stream().findFirst();
    }

    public int countDocuments() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM legal_documents", Integer.class);
        return count == null ? 0 : count;
    }

    public UUID insertDocument(SeedDocument doc, String seedHash) {
        return jdbc.queryForObject("""
                INSERT INTO legal_documents (doc_number, title, doc_type, field, issuer, issued_date, effective_date,
                                             effective_status, source_url, summary, source_version, seed_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                RETURNING document_id
                """, UUID.class, doc.docNumber(), doc.title(), doc.docType(), doc.field(), doc.issuer(), doc.issuedDate(),
                doc.effectiveDate(), doc.effectiveStatus(), doc.sourceUrl(), doc.summary(), seedHash);
    }

    /** Replaces the document's metadata for a new source version; nodes are deleted separately (relations cascade). */
    public void updateDocument(UUID documentId, SeedDocument doc, String seedHash, int sourceVersion) {
        jdbc.update("""
                UPDATE legal_documents
                SET title = ?, doc_type = ?, field = ?, issuer = ?, issued_date = ?, effective_date = ?, effective_status = ?,
                    source_url = ?, summary = ?, source_version = ?, seed_hash = ?, updated_at = now()
                WHERE document_id = ?
                """, doc.title(), doc.docType(), doc.field(), doc.issuer(), doc.issuedDate(), doc.effectiveDate(),
                doc.effectiveStatus(), doc.sourceUrl(), doc.summary(), sourceVersion, seedHash, documentId);
    }

    public void deleteNodes(UUID documentId) {
        jdbc.update("DELETE FROM legal_nodes WHERE document_id = ?", documentId);
    }

    // ---- nodes -----------------------------------------------------------------------------------------------------

    public List<NodeView> nodes(UUID documentId) {
        return jdbc.query(NODE_SELECT + " WHERE n.document_id = ? ORDER BY n.position", NODE, documentId);
    }

    public Optional<NodeView> node(UUID nodeId) {
        return jdbc.query(NODE_SELECT + " WHERE n.node_id = ?", NODE, nodeId).stream().findFirst();
    }

    public List<NodeView> ancestors(UUID nodeId) {
        return jdbc.query("""
                WITH RECURSIVE up AS (
                    SELECT n.*, 0 AS depth FROM legal_nodes n WHERE n.node_id = (SELECT parent_id FROM legal_nodes WHERE node_id = ?)
                    UNION ALL
                    SELECT p.*, up.depth + 1 FROM legal_nodes p JOIN up ON p.node_id = up.parent_id
                )
                SELECT node_id, document_id, parent_id, node_key, level, label, heading, content, path, position
                FROM up ORDER BY depth DESC
                """, NODE, nodeId);
    }

    public List<NodeView> children(UUID nodeId) {
        return jdbc.query(NODE_SELECT + " WHERE n.parent_id = ? ORDER BY n.position", NODE, nodeId);
    }

    public UUID insertNode(UUID documentId, UUID parentId, String key, String level, String label, String heading,
                           String content, String path, int position, int sourceVersion) {
        return jdbc.queryForObject("""
                INSERT INTO legal_nodes (document_id, parent_id, node_key, level, label, heading, content, path, position, source_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING node_id
                """, UUID.class, documentId, parentId, key, level, label, heading, content, path, position, sourceVersion);
    }

    public Optional<UUID> nodeId(String docNumber, String nodeKey) {
        return jdbc.query("""
                SELECT n.node_id FROM legal_nodes n JOIN legal_documents d ON d.document_id = n.document_id
                WHERE d.doc_number = ? AND n.node_key = ?
                """, (rs, i) -> rs.getObject("node_id", UUID.class), docNumber, nodeKey).stream().findFirst();
    }

    /** Refs for a set of node ids, keyed by id. */
    public Map<UUID, RefRow> refs(Collection<UUID> nodeIds) {
        if (nodeIds.isEmpty()) return Map.of();
        String placeholders = nodeIds.stream().map(id -> "?").collect(Collectors.joining(","));
        return jdbc.query(REF_SELECT + " WHERE n.node_id IN (" + placeholders + ")", LegalGraphRepository::refRow,
                nodeIds.toArray()).stream().collect(Collectors.toMap(r -> r.ref().nodeId(), Function.identity()));
    }

    /** Articles (Điều) of the documents whose number contains the given fragment, e.g. "40/2021". */
    public List<RefRow> articlesOfDocumentNumber(String fragment, Filters filters, int limit) {
        List<Object> args = new ArrayList<>();
        args.add("%" + fragment + "%");
        StringBuilder where = new StringBuilder(" WHERE d.doc_number ILIKE ? AND n.level = 'DIEU'");
        appendFilters(where, args, filters);
        where.append(" ORDER BY d.issued_date DESC, n.position LIMIT ?");
        args.add(limit);
        return jdbc.query(REF_SELECT + where, LegalGraphRepository::refRow, args.toArray());
    }

    private static RefRow refRow(ResultSet rs, int i) throws SQLException {
        NodeRef ref = new NodeRef(rs.getObject("node_id", UUID.class), rs.getObject("document_id", UUID.class),
                rs.getString("doc_number"), rs.getString("title"), rs.getString("doc_type"), rs.getString("field"),
                rs.getString("effective_status"), rs.getInt("source_version"), rs.getString("level"), rs.getString("label"),
                rs.getString("heading"), rs.getString("path"));
        return new RefRow(ref, rs.getObject("parent_id", UUID.class), rs.getString("content"));
    }

    // ---- relations -------------------------------------------------------------------------------------------------

    public void insertRelation(UUID fromNodeId, UUID toNodeId, String type, String note) {
        jdbc.update("""
                INSERT INTO legal_relations (from_node_id, to_node_id, relation_type, note)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (from_node_id, to_node_id, relation_type) DO UPDATE SET note = EXCLUDED.note
                """, fromNodeId, toNodeId, type, note);
    }

    private static final String RELATION_SELECT = """
            SELECT r.relation_id, r.relation_type, r.note,
                   f.node_id AS f_node_id, f.document_id AS f_document_id, fd.doc_number AS f_doc_number, fd.title AS f_title,
                   fd.doc_type AS f_doc_type, fd.field AS f_field, fd.effective_status AS f_status, fd.source_version AS f_version,
                   f.level AS f_level, f.label AS f_label, f.heading AS f_heading, f.path AS f_path,
                   t.node_id AS t_node_id, t.document_id AS t_document_id, td.doc_number AS t_doc_number, td.title AS t_title,
                   td.doc_type AS t_doc_type, td.field AS t_field, td.effective_status AS t_status, td.source_version AS t_version,
                   t.level AS t_level, t.label AS t_label, t.heading AS t_heading, t.path AS t_path
            FROM legal_relations r
            JOIN legal_nodes f ON f.node_id = r.from_node_id JOIN legal_documents fd ON fd.document_id = f.document_id
            JOIN legal_nodes t ON t.node_id = r.to_node_id JOIN legal_documents td ON td.document_id = t.document_id
            """;

    private static final RowMapper<RelationView> RELATION = (rs, i) -> new RelationView(
            rs.getObject("relation_id", UUID.class), rs.getString("relation_type"), rs.getString("note"),
            side(rs, "f_"), side(rs, "t_"));

    private static NodeRef side(ResultSet rs, String p) throws SQLException {
        return new NodeRef(rs.getObject(p + "node_id", UUID.class), rs.getObject(p + "document_id", UUID.class),
                rs.getString(p + "doc_number"), rs.getString(p + "title"), rs.getString(p + "doc_type"), rs.getString(p + "field"),
                rs.getString(p + "status"), rs.getInt(p + "version"), rs.getString(p + "level"), rs.getString(p + "label"),
                rs.getString(p + "heading"), rs.getString(p + "path"));
    }

    public List<RelationView> relationsOfDocument(UUID documentId) {
        return jdbc.query(RELATION_SELECT + " WHERE f.document_id = ? OR t.document_id = ? ORDER BY f.position, t.position",
                RELATION, documentId, documentId);
    }

    public List<RelationView> relationsOfNode(UUID nodeId) {
        return jdbc.query(RELATION_SELECT + " WHERE r.from_node_id = ? OR r.to_node_id = ? ORDER BY r.relation_type",
                RELATION, nodeId, nodeId);
    }

    public List<RelationView> relationsOfNodes(Collection<UUID> nodeIds) {
        if (nodeIds.isEmpty()) return List.of();
        String placeholders = nodeIds.stream().map(id -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>(nodeIds);
        args.addAll(nodeIds);
        return jdbc.query(RELATION_SELECT + " WHERE r.from_node_id IN (" + placeholders + ") OR r.to_node_id IN (" + placeholders + ")",
                RELATION, args.toArray());
    }

    // ---- retrieval -------------------------------------------------------------------------------------------------

    public List<FullTextHit> fullText(String query, Filters filters, int limit) {
        // Bound in SQL order: rank query, headline query, WHERE query, filters, limit.
        List<Object> args = new ArrayList<>(List.of(query, query, query));
        StringBuilder where = new StringBuilder(" WHERE n.level <> 'CHUONG' AND n.tsv @@ websearch_to_tsquery('vi', ?)");
        appendFilters(where, args, filters);
        where.append(" ORDER BY rank DESC, n.position LIMIT ?");
        args.add(limit);
        return jdbc.query("""
                SELECT n.node_id, ts_rank_cd(n.tsv, websearch_to_tsquery('vi', ?)) AS rank,
                       ts_headline('vi', coalesce(n.content, n.heading, ''), websearch_to_tsquery('vi', ?),
                                   'MaxWords=45, MinWords=25, MaxFragments=1, StartSel=[[, StopSel=]]') AS snippet
                FROM legal_nodes n JOIN legal_documents d ON d.document_id = n.document_id
                """ + where, (rs, i) -> new FullTextHit(rs.getObject("node_id", UUID.class), rs.getDouble("rank"), rs.getString("snippet")),
                args.toArray());
    }

    /**
     * Natural-language variant: each term counts with an IDF-style weight (rare words such as "môn bài" outweigh ones
     * found in most articles such as "hộ kinh doanh"); a node qualifies when it covers at least half of the total weight
     * and is ranked by the weight it covers. Terms are matched with plainto_tsquery, so no syntax can break the query.
     */
    public List<FullTextHit> fullTextByTerms(List<String> terms, Filters filters, int limit) {
        if (terms.isEmpty()) return List.of();
        List<Object> args = new ArrayList<>();
        args.add(terms.toArray(String[]::new));
        StringBuilder where = new StringBuilder(" WHERE n.level <> 'CHUONG' AND n.tsv @@ plainto_tsquery('vi', t.term)");
        appendFilters(where, args, filters);
        args.add(String.join(" or ", terms));
        args.add(limit);
        return jdbc.query("""
                WITH terms AS (
                    SELECT term, ln(1 + (SELECT count(*) FROM legal_nodes WHERE level <> 'CHUONG')::float8
                                     / greatest((SELECT count(*) FROM legal_nodes x WHERE x.tsv @@ plainto_tsquery('vi', term)), 1)) AS weight
                    FROM unnest(?::text[]) AS term
                ),
                matched AS (
                    SELECT n.node_id, sum(t.weight) AS score
                    FROM legal_nodes n JOIN legal_documents d ON d.document_id = n.document_id CROSS JOIN terms t
                """ + where + """
                    GROUP BY n.node_id
                    HAVING sum(t.weight) >= 0.5 * (SELECT sum(weight) FROM terms)
                )
                SELECT m.node_id, m.score AS rank,
                       ts_headline('vi', coalesce(n.content, n.heading, ''), websearch_to_tsquery('vi', ?),
                                   'MaxWords=45, MinWords=25, MaxFragments=1, StartSel=[[, StopSel=]]') AS snippet
                FROM matched m JOIN legal_nodes n ON n.node_id = m.node_id
                ORDER BY m.score DESC, n.position LIMIT ?
                """, (rs, i) -> new FullTextHit(rs.getObject("node_id", UUID.class), rs.getDouble("rank"), rs.getString("snippet")),
                args.toArray());
    }

    public List<SemanticHit> semantic(float[] vector, Filters filters, double minSimilarity, int limit) {
        String literal = vectorLiteral(vector);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE n.embedding IS NOT NULL AND 1 - (n.embedding <=> " + literal + ") >= ?");
        args.add(minSimilarity);
        appendFilters(where, args, filters);
        where.append(" ORDER BY n.embedding <=> ").append(literal).append(" LIMIT ?");
        args.add(limit);
        return jdbc.query("""
                SELECT n.node_id, 1 - (n.embedding <=> %s) AS similarity
                FROM legal_nodes n JOIN legal_documents d ON d.document_id = n.document_id
                """.formatted(literal) + where,
                (rs, i) -> new SemanticHit(rs.getObject("node_id", UUID.class), rs.getDouble("similarity")), args.toArray());
    }

    // ---- embeddings ------------------------------------------------------------------------------------------------

    public List<EmbeddingTask> nodesWithoutEmbedding(String model, int limit) {
        return jdbc.query("""
                SELECT n.node_id, n.path || E'\\n' || coalesce(n.heading || E'\\n', '') || n.content AS text
                FROM legal_nodes n
                WHERE n.content IS NOT NULL AND (n.embedding IS NULL OR n.embedding_model <> ?)
                ORDER BY n.document_id, n.position LIMIT ?
                """, (rs, i) -> new EmbeddingTask(rs.getObject("node_id", UUID.class), rs.getString("text")), model, limit);
    }

    public void saveEmbedding(UUID nodeId, float[] vector, String model) {
        jdbc.update("UPDATE legal_nodes SET embedding = " + vectorLiteral(vector) + ", embedding_model = ? WHERE node_id = ?",
                model, nodeId);
    }

    public int countEmbedded() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM legal_nodes WHERE embedding IS NOT NULL", Integer.class);
        return count == null ? 0 : count;
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static void appendFilters(StringBuilder where, List<Object> args, Filters filters) {
        if (filters == null) return;
        if (filters.docType() != null) {
            where.append(" AND d.doc_type = ?");
            args.add(filters.docType());
        }
        if (filters.field() != null) {
            where.append(" AND d.field = ?");
            args.add(filters.field());
        }
        if (filters.effectiveStatus() != null) {
            where.append(" AND d.effective_status = ?");
            args.add(filters.effectiveStatus());
        }
    }

    /** Numbers only, so inlining the literal is safe; avoids depending on a JDBC vector type mapping. */
    private static String vectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10).append("'[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(Float.toString(vector[i]));
        }
        return sb.append("]'::vector").toString();
    }
}
