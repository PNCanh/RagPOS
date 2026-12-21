package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.OutboxStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
public class JdbcOutboxStore implements OutboxStore {

	private final JdbcClient jdbc;

	public JdbcOutboxStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void enqueue(
			UUID tenantId,
			String eventType,
			int schemaVersion,
			String aggregateType,
			UUID aggregateId,
			String payloadJson) {
		if (!TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("OutboxStore.enqueue requires an active database transaction.");
		}
		jdbc.sql("""
				INSERT INTO outbox_events (
				    tenant_id, event_type, schema_version, aggregate_type, aggregate_id, payload, status, attempt_count, next_attempt_at
				)
				VALUES (
				    :tenantId, :eventType, :schemaVersion, :aggregateType, :aggregateId, CAST(:payload AS JSONB), 'PENDING', 0, now()
				)
				""")
				.param("tenantId", tenantId)
				.param("eventType", eventType)
				.param("schemaVersion", schemaVersion)
				.param("aggregateType", aggregateType)
				.param("aggregateId", aggregateId)
				.param("payload", payloadJson)
				.update();
	}

	@Override
	@Transactional
	public List<OutboxEventRecord> claimDueBatch(int limit, Instant now, Duration claimLease) {
		Instant leaseUntil = now.plus(claimLease);
		return jdbc.sql("""
				WITH due AS (
				    SELECT event_id
				    FROM outbox_events
				    WHERE status = 'PENDING'
				      AND next_attempt_at <= :now
				    ORDER BY created_at ASC
				    LIMIT :limit
				    FOR UPDATE SKIP LOCKED
				)
				UPDATE outbox_events e
				SET attempt_count = e.attempt_count + 1,
				    next_attempt_at = :leaseUntil
				FROM due
				WHERE e.event_id = due.event_id
				RETURNING e.event_id, e.tenant_id, e.event_type, e.schema_version,
				          e.aggregate_type, e.aggregate_id, (CASE WHEN e.event_type='RETURN_DISCREPANCY_REPORTED' AND NOT jsonb_exists(e.payload,'orderId')
                            THEN e.payload || jsonb_build_object('orderId',(SELECT order_id FROM return_discrepancy_incidents
                                    WHERE tenant_id=e.tenant_id AND incident_id=e.aggregate_id))
                            ELSE e.payload END)::text AS payload_json, e.attempt_count, e.created_at
				""")
				.param("now", Timestamp.from(now))
				.param("limit", limit)
				.param("leaseUntil", Timestamp.from(leaseUntil))
				.query((rs, rowNum) -> new OutboxEventRecord(
						rs.getObject("event_id", UUID.class),
						rs.getObject("tenant_id", UUID.class),
						rs.getString("event_type"),
						rs.getInt("schema_version"),
						rs.getString("aggregate_type"),
						rs.getObject("aggregate_id", UUID.class),
						rs.getString("payload_json"),
						rs.getInt("attempt_count"),
						rs.getTimestamp("created_at").toInstant()))
				.list();
	}

	@Override
	@Transactional
	public boolean markPublished(UUID eventId, int expectedAttemptCount) {
		String sql = expectedAttemptCount > 0
				? """
				UPDATE outbox_events
				SET status = 'PUBLISHED',
				    published_at = now()
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				  AND attempt_count = :expectedAttemptCount
				"""
				: """
				UPDATE outbox_events
				SET status = 'PUBLISHED',
				    published_at = now()
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				""";
		JdbcClient.StatementSpec spec = jdbc.sql(sql).param("eventId", eventId);
		if (expectedAttemptCount > 0) {
			spec = spec.param("expectedAttemptCount", expectedAttemptCount);
		}
		return spec.update() == 1;
	}

	@Override
	@Transactional
	public boolean markRetry(UUID eventId, int expectedAttemptCount, Instant nextAttemptAt) {
		String sql = expectedAttemptCount > 0
				? """
				UPDATE outbox_events
				SET next_attempt_at = :nextAttemptAt
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				  AND attempt_count = :expectedAttemptCount
				"""
				: """
				UPDATE outbox_events
				SET next_attempt_at = :nextAttemptAt
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				""";
		JdbcClient.StatementSpec spec = jdbc.sql(sql)
				.param("eventId", eventId)
				.param("nextAttemptAt", Timestamp.from(nextAttemptAt));
		if (expectedAttemptCount > 0) {
			spec = spec.param("expectedAttemptCount", expectedAttemptCount);
		}
		return spec.update() == 1;
	}

	@Override
	@Transactional
	public boolean markDeferredNoConsumer(UUID eventId, int expectedAttemptCount, Instant nextAttemptAt) {
		String sql = expectedAttemptCount > 0
				? """
				UPDATE outbox_events
				SET next_attempt_at = :nextAttemptAt
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				  AND attempt_count = :expectedAttemptCount
				"""
				: """
				UPDATE outbox_events
				SET next_attempt_at = :nextAttemptAt
				WHERE event_id = :eventId
				  AND status = 'PENDING'
				""";
		JdbcClient.StatementSpec spec = jdbc.sql(sql)
				.param("eventId", eventId)
				.param("nextAttemptAt", Timestamp.from(nextAttemptAt));
		if (expectedAttemptCount > 0) {
			spec = spec.param("expectedAttemptCount", expectedAttemptCount);
		}
		return spec.update() == 1;
	}
}
