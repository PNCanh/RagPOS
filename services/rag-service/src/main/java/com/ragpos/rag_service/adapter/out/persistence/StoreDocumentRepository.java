package com.ragpos.rag_service.adapter.out.persistence;

import com.ragpos.rag_service.application.document.DocumentText.Chunk;
import com.ragpos.rag_service.application.query.StoreDocumentViews.StoreDocumentView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** SQL of the documents an owner uploads (store_documents, store_chunks); every query is scoped to one tenant. */
@Repository
public class StoreDocumentRepository {

    /** A retrieved passage with the file it belongs to; category is LAW or STORE. */
    public record ChunkRow(UUID chunkId, UUID documentId, String fileName, String category, String location, String content) {
    }

    private static final String DOCUMENT_SELECT = """
            SELECT document_id, file_name, category, file_type, size_bytes, chunk_count, uploaded_by, created_at FROM store_documents
            """;

    private static final RowMapper<StoreDocumentView> DOCUMENT = (rs, i) -> new StoreDocumentView(
            rs.getObject("document_id", UUID.class), rs.getString("file_name"), rs.getString("category"), rs.getString("file_type"),
            rs.getLong("size_bytes"), rs.getInt("chunk_count"), rs.getObject("uploaded_by", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public StoreDocumentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<StoreDocumentView> list(UUID tenantId) {
        return jdbc.query(DOCUMENT_SELECT + " WHERE tenant_id = ? ORDER BY created_at DESC, document_id", DOCUMENT, tenantId);
    }

    public Optional<StoreDocumentView> find(UUID tenantId, UUID documentId) {
        return jdbc.query(DOCUMENT_SELECT + " WHERE tenant_id = ? AND document_id = ?", DOCUMENT, tenantId, documentId)
                .stream().findFirst();
    }

    public boolean exists(UUID tenantId, String sha256) {
        return !jdbc.queryForList("SELECT 1 FROM store_documents WHERE tenant_id = ? AND sha256 = ?", tenantId, sha256).isEmpty();
    }

    /** Inserts the document and its passages; {@code vectors} is null when no embedding model was available. */
    @Transactional
    public UUID insert(UUID tenantId, UUID userId, String fileName, String category, String fileType, long size, String sha256,
                       List<Chunk> chunks, List<float[]> vectors, String embeddingModel) {
        UUID documentId = jdbc.queryForObject("""
                INSERT INTO store_documents (tenant_id, file_name, category, file_type, size_bytes, sha256, chunk_count, uploaded_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING document_id
                """, UUID.class, tenantId, fileName, category, fileType, size, sha256, chunks.size(), userId);
        for (int i = 0; i < chunks.size(); i++) {
            Chunk chunk = chunks.get(i);
            if (vectors == null) {
                jdbc.update("INSERT INTO store_chunks (tenant_id, document_id, position, location, content) VALUES (?, ?, ?, ?, ?)",
                        tenantId, documentId, chunk.position(), chunk.location(), chunk.content());
            } else {
                jdbc.update("INSERT INTO store_chunks (tenant_id, document_id, position, location, content, embedding, embedding_model) "
                                + "VALUES (?, ?, ?, ?, ?, " + vectorLiteral(vectors.get(i)) + ", ?)",
                        tenantId, documentId, chunk.position(), chunk.location(), chunk.content(), embeddingModel);
            }
        }
        return documentId;
    }

    public boolean delete(UUID tenantId, UUID documentId) {
        return jdbc.update("DELETE FROM store_documents WHERE tenant_id = ? AND document_id = ?", tenantId, documentId) > 0;
    }

    /**
     * Natural-language full text over the tenant's passages of the given categories: a passage qualifies when it contains
     * at least half of the question's words (weighted by rarity), ranked by the weight it covers.
     */
    public List<UUID> fullTextByTerms(UUID tenantId, Collection<String> categories, List<String> terms, int limit) {
        if (terms.isEmpty() || categories.isEmpty()) return List.of();
        String[] cats = categories.toArray(String[]::new);
        return jdbc.query("""
                WITH scope AS (
                    SELECT c.chunk_id, c.tsv FROM store_chunks c JOIN store_documents d ON d.document_id = c.document_id
                    WHERE c.tenant_id = ? AND d.category = ANY (?)
                ),
                terms AS (
                    SELECT term, ln(1 + (SELECT count(*) FROM scope)::float8
                                     / greatest((SELECT count(*) FROM scope x WHERE x.tsv @@ plainto_tsquery('vi', term)), 1)) AS weight
                    FROM unnest(?::text[]) AS term
                )
                SELECT s.chunk_id, sum(t.weight) AS score
                FROM scope s CROSS JOIN terms t
                WHERE s.tsv @@ plainto_tsquery('vi', t.term)
                GROUP BY s.chunk_id
                HAVING sum(t.weight) >= 0.5 * (SELECT sum(weight) FROM terms)
                ORDER BY score DESC LIMIT ?
                """, (rs, i) -> rs.getObject("chunk_id", UUID.class), tenantId, cats, terms.toArray(String[]::new), limit);
    }

    /** Nearest passages by cosine similarity, only among those embedded with the given model. */
    public List<UUID> semantic(UUID tenantId, Collection<String> categories, float[] vector, String model, double minSimilarity, int limit) {
        if (categories.isEmpty()) return List.of();
        String literal = vectorLiteral(vector);
        return jdbc.query("SELECT c.chunk_id FROM store_chunks c JOIN store_documents d ON d.document_id = c.document_id "
                        + "WHERE c.tenant_id = ? AND d.category = ANY (?) AND c.embedding_model = ? "
                        + "AND 1 - (c.embedding <=> " + literal + ") >= ? ORDER BY c.embedding <=> " + literal + " LIMIT ?",
                (rs, i) -> rs.getObject("chunk_id", UUID.class), tenantId, categories.toArray(String[]::new), model, minSimilarity, limit);
    }

    /** Passages by id, in the order asked; ids of other tenants are simply not returned. */
    public List<ChunkRow> chunks(UUID tenantId, Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) return List.of();
        String placeholders = chunkIds.stream().map(id -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(chunkIds);
        Map<UUID, ChunkRow> rows = new LinkedHashMap<>();
        jdbc.query("""
                SELECT c.chunk_id, c.document_id, d.file_name, d.category, c.location, c.content
                FROM store_chunks c JOIN store_documents d ON d.document_id = c.document_id
                WHERE c.tenant_id = ? AND c.chunk_id IN (""" + placeholders + ")",
                rs -> {
                    UUID id = rs.getObject("chunk_id", UUID.class);
                    rows.put(id, new ChunkRow(id, rs.getObject("document_id", UUID.class), rs.getString("file_name"),
                            rs.getString("category"), rs.getString("location"), rs.getString("content")));
                }, args.toArray());
        return chunkIds.stream().map(rows::get).filter(Objects::nonNull).toList();
    }

    /** Ids of the tenant's documents that still exist among the given ones (to mark citations of deleted files). */
    public List<UUID> existing(UUID tenantId, Collection<UUID> documentIds) {
        if (documentIds.isEmpty()) return List.of();
        String placeholders = documentIds.stream().map(id -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(documentIds);
        return jdbc.query("SELECT document_id FROM store_documents WHERE tenant_id = ? AND document_id IN (" + placeholders + ")",
                (rs, i) -> rs.getObject("document_id", UUID.class), args.toArray());
    }

    private static String vectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10).append("'[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(Float.toString(vector[i]));
        }
        return sb.append("]'::vector").toString();
    }
}
