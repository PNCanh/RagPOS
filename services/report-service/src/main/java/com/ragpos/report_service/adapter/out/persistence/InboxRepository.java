package com.ragpos.report_service.adapter.out.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** inbox_events: one row per delivered event or reconciled fact, deduplicated on (tenant, source, event_id). */
@Repository
public class InboxRepository {

    public record InboxRow(UUID eventRowId, UUID tenantId, String sourceService, UUID eventId, String eventType,
                           String sourceChannel, String payload, String payloadHash, String status, int attemptCount) {
    }

    private static final RowMapper<InboxRow> ROW = (rs, i) -> new InboxRow(
            rs.getObject("event_row_id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("source_service"),
            rs.getObject("event_id", UUID.class), rs.getString("event_type"), rs.getString("source_channel"),
            rs.getString("payload"), rs.getString("payload_hash"), rs.getString("status"), rs.getInt("attempt_count"));

    private static final String COLUMNS = "event_row_id, tenant_id, source_service, event_id, event_type, source_channel, payload::text AS payload, payload_hash, status, attempt_count";

    private final JdbcTemplate jdbc;

    public InboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<InboxRow> find(UUID tenantId, String sourceService, UUID eventId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM inbox_events WHERE tenant_id = ? AND source_service = ? AND event_id = ?",
                ROW, tenantId, sourceService, eventId).stream().findFirst();
    }

    public Optional<InboxRow> findRow(UUID eventRowId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM inbox_events WHERE event_row_id = ?", ROW, eventRowId).stream().findFirst();
    }

    /** Locks the row for the duration of the caller's transaction so two appliers never race. */
    public Optional<InboxRow> lockRow(UUID eventRowId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM inbox_events WHERE event_row_id = ? FOR UPDATE", ROW, eventRowId).stream().findFirst();
    }

    public UUID insertReceived(UUID tenantId, String sourceService, UUID eventId, String eventType, int schemaVersion,
                               String sourceChannel, String businessReference, String payload, String payloadHash) {
        UUID rowId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO inbox_events (event_row_id, tenant_id, source_service, event_id, event_type, schema_version, source_channel,
                                          business_reference, payload, payload_hash, status, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'RECEIVED', now())
                """, rowId, tenantId, sourceService, eventId, eventType, schemaVersion, sourceChannel, businessReference, payload, payloadHash);
        return rowId;
    }

    public void markApplied(UUID eventRowId) {
        jdbc.update("UPDATE inbox_events SET status = 'APPLIED', applied_at = now(), last_error = NULL, attempt_count = attempt_count + 1 WHERE event_row_id = ?", eventRowId);
    }

    public void markWaitingReference(UUID eventRowId, String why) {
        jdbc.update("UPDATE inbox_events SET status = 'WAITING_REFERENCE', last_error = ?, attempt_count = attempt_count + 1 WHERE event_row_id = ?", why, eventRowId);
    }

    public void markFailed(UUID eventRowId, String error) {
        jdbc.update("UPDATE inbox_events SET status = 'FAILED', last_error = ?, attempt_count = attempt_count + 1 WHERE event_row_id = ?", error, eventRowId);
    }

    public void markConflict(UUID eventRowId, String error, String conflictData) {
        jdbc.update("UPDATE inbox_events SET status = 'CONFLICT', last_error = ?, conflict_data = ?::jsonb, attempt_count = attempt_count + 1 WHERE event_row_id = ?",
                error, conflictData, eventRowId);
    }

    /** A redelivery whose payload differs from the stored one: keep the facts, record what was sent. */
    public void recordConflictingRedelivery(UUID eventRowId, String conflictData) {
        jdbc.update("""
                UPDATE inbox_events
                SET conflict_data = ?::jsonb,
                    last_error = 'Nhận lại cùng event_id với payload khác',
                    status = CASE WHEN status = 'APPLIED' THEN status ELSE 'CONFLICT' END
                WHERE event_row_id = ?
                """, conflictData, eventRowId);
    }

    public List<UUID> waitingRefundsForOrder(UUID tenantId, UUID orderId) {
        return jdbc.queryForList("""
                SELECT event_row_id FROM inbox_events
                WHERE tenant_id = ? AND status = 'WAITING_REFERENCE' AND event_type = 'RefundSucceeded' AND payload->>'orderId' = ?
                ORDER BY received_at
                """, UUID.class, tenantId, orderId.toString());
    }

    /** Rows worth another attempt: stuck RECEIVED, FAILED under the attempt cap, and refunds still waiting for their order. */
    public List<UUID> retryable(int maxAttempts, OffsetDateTime receivedBefore, int limit) {
        return jdbc.queryForList("""
                SELECT event_row_id FROM inbox_events
                WHERE (status IN ('RECEIVED', 'FAILED', 'WAITING_REFERENCE')) AND attempt_count < ? AND received_at <= ?
                ORDER BY received_at
                LIMIT ?
                """, UUID.class, maxAttempts, receivedBefore, limit);
    }

    public int unresolvedCount(UUID tenantId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM inbox_events WHERE tenant_id = ? AND status IN ('RECEIVED', 'WAITING_REFERENCE', 'FAILED', 'CONFLICT')",
                Integer.class, tenantId);
        return n == null ? 0 : n;
    }
}
