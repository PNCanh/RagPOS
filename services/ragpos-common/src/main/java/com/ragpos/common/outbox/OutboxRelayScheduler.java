package com.ragpos.common.outbox;

import com.ragpos.common.client.InternalRestClientFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Delivers PENDING outbox rows to the configured target with exponential backoff. Duplicate delivery is
 * possible by design; consumers deduplicate on (source, tenant, event_id) in their inbox.
 */
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactionTemplate;
    private final OutboxProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public OutboxRelayScheduler(JdbcTemplate jdbc, TransactionTemplate transactionTemplate, OutboxProperties properties,
                                ObjectMapper objectMapper, InternalRestClientFactory clientFactory) {
        this.jdbc = jdbc;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClient = clientFactory.forBaseUrl(properties.getTargetUrl());
    }

    @Scheduled(fixedDelayString = "${ragpos.outbox.poll-interval-ms:5000}")
    public void relayPending() {
        transactionTemplate.executeWithoutResult(status -> {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT event_id, tenant_id, event_type, schema_version, aggregate_type, aggregate_id,
                           payload::text AS payload, attempt_count, created_at
                    FROM outbox_events
                    WHERE status = 'PENDING' AND (next_attempt_at IS NULL OR next_attempt_at <= now())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, properties.getBatchSize());
            for (Map<String, Object> row : rows) {
                deliver(row);
            }
        });
    }

    private void deliver(Map<String, Object> row) {
        UUID eventId = (UUID) row.get("event_id");
        int attempts = ((Number) row.get("attempt_count")).intValue();
        try {
            EventEnvelope envelope = new EventEnvelope(
                    eventId,
                    (UUID) row.get("tenant_id"),
                    properties.getSourceService(),
                    (String) row.get("event_type"),
                    ((Number) row.get("schema_version")).intValue(),
                    (String) row.get("aggregate_type"),
                    (UUID) row.get("aggregate_id"),
                    toInstant(row.get("created_at")),
                    objectMapper.readTree((String) row.get("payload"))
            );
            restClient.post()
                    .header("X-Tenant-Id", String.valueOf(envelope.tenantId()))
                    .body(envelope)
                    .retrieve()
                    .toBodilessEntity();
            jdbc.update("UPDATE outbox_events SET status = 'PUBLISHED', published_at = now(), attempt_count = attempt_count + 1 WHERE event_id = ?", eventId);
        } catch (RuntimeException ex) {
            long backoff = Math.min((long) properties.getMaxBackoffSeconds(),
                    (long) properties.getBaseBackoffSeconds() * (1L << Math.min(attempts, 10)));
            log.warn("Outbox event {} delivery failed (attempt {}): {}; retry in {}s", eventId, attempts + 1, ex.getMessage(), backoff);
            jdbc.update("UPDATE outbox_events SET attempt_count = attempt_count + 1, next_attempt_at = now() + make_interval(secs => ?) WHERE event_id = ?",
                    (double) backoff, eventId);
        }
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        return Instant.now();
    }
}
