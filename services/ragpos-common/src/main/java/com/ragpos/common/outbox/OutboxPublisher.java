package com.ragpos.common.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * Writes a domain event into the owning service's outbox_events table inside the caller's transaction
 * (SRS §5.3.10.2). {@link OutboxRelayScheduler} delivers it later.
 */
public class OutboxPublisher {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public OutboxPublisher(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public UUID publish(UUID tenantId, String eventType, int schemaVersion, String aggregateType, UUID aggregateId, Object payload) {
        UUID eventId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO outbox_events
                  (event_id, tenant_id, event_type, schema_version, aggregate_type, aggregate_id, payload, status, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, 'PENDING', now())
                """, eventId, tenantId, eventType, schemaVersion, aggregateType, aggregateId,
                objectMapper.writeValueAsString(payload));
        return eventId;
    }
}
