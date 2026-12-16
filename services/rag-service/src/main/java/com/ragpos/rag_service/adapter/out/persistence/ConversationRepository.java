package com.ragpos.rag_service.adapter.out.persistence;

import com.ragpos.rag_service.application.query.ChatViews.ConversationView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** SQL conversation storage (Word 5.2.9): conversations and their messages, owned by one user of one tenant. */
@Repository
public class ConversationRepository {

    /** A stored message; citations is the raw JSONB text, decoded by the service. */
    public record MessageRow(UUID messageId, int sequenceNo, String role, String content, String citationsJson,
                             String answerStatus, OffsetDateTime createdAt) {
    }

    private static final String CONVERSATION_SELECT = """
            SELECT c.conversation_id, c.title, c.status, c.created_at, c.updated_at,
                   (SELECT count(*) FROM conversation_messages m WHERE m.conversation_id = c.conversation_id) AS message_count
            FROM conversations c
            """;

    private static final RowMapper<ConversationView> CONVERSATION = (rs, i) -> new ConversationView(
            rs.getObject("conversation_id", UUID.class), rs.getString("title"), rs.getString("status"), rs.getInt("message_count"),
            rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<MessageRow> MESSAGE = (rs, i) -> new MessageRow(
            rs.getObject("message_id", UUID.class), rs.getInt("sequence_no"), rs.getString("role"), rs.getString("content"),
            rs.getString("citations"), rs.getString("answer_status"), rs.getObject("created_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public ConversationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ConversationView> list(UUID tenantId, UUID userId) {
        return jdbc.query(CONVERSATION_SELECT + " WHERE c.tenant_id = ? AND c.user_id = ? ORDER BY c.updated_at DESC",
                CONVERSATION, tenantId, userId);
    }

    public Optional<ConversationView> find(UUID tenantId, UUID userId, UUID conversationId) {
        return jdbc.query(CONVERSATION_SELECT + " WHERE c.tenant_id = ? AND c.user_id = ? AND c.conversation_id = ?",
                CONVERSATION, tenantId, userId, conversationId).stream().findFirst();
    }

    public ConversationView create(UUID tenantId, UUID userId) {
        UUID id = jdbc.queryForObject("INSERT INTO conversations (tenant_id, user_id) VALUES (?, ?) RETURNING conversation_id",
                UUID.class, tenantId, userId);
        return find(tenantId, userId, id).orElseThrow();
    }

    /** Locks the conversation row for the duration of the transaction so two questions cannot share a sequence number. */
    public boolean lock(UUID tenantId, UUID conversationId) {
        return !jdbc.queryForList("SELECT 1 FROM conversations WHERE tenant_id = ? AND conversation_id = ? FOR UPDATE",
                tenantId, conversationId).isEmpty();
    }

    public int nextSequence(UUID tenantId, UUID conversationId) {
        Integer max = jdbc.queryForObject(
                "SELECT coalesce(max(sequence_no), 0) FROM conversation_messages WHERE tenant_id = ? AND conversation_id = ?",
                Integer.class, tenantId, conversationId);
        return (max == null ? 0 : max) + 1;
    }

    public MessageRow insertMessage(UUID tenantId, UUID conversationId, int sequenceNo, String role, String content,
                                    String citationsJson, String answerStatus) {
        return jdbc.queryForObject("""
                INSERT INTO conversation_messages (tenant_id, conversation_id, sequence_no, role, content, citations, answer_status)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)
                RETURNING message_id, sequence_no, role, content, citations::text AS citations, answer_status, created_at
                """, MESSAGE, tenantId, conversationId, sequenceNo, role, content, citationsJson, answerStatus);
    }

    public List<MessageRow> messages(UUID tenantId, UUID conversationId) {
        return jdbc.query("""
                SELECT message_id, sequence_no, role, content, citations::text AS citations, answer_status, created_at
                FROM conversation_messages WHERE tenant_id = ? AND conversation_id = ? ORDER BY sequence_no
                """, MESSAGE, tenantId, conversationId);
    }

    /** Sets the title on the first question and bumps updated_at. */
    public void touch(UUID tenantId, UUID conversationId, String titleIfEmpty) {
        jdbc.update("UPDATE conversations SET title = coalesce(title, ?), updated_at = now() WHERE tenant_id = ? AND conversation_id = ?",
                titleIfEmpty, tenantId, conversationId);
    }
}
