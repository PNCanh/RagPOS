package com.ragpos.inventory_service.application.port.out;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxStore {

	void enqueue(
			UUID tenantId,
			String eventType,
			int schemaVersion,
			String aggregateType,
			UUID aggregateId,
			String payloadJson);

	List<OutboxEventRecord> claimDueBatch(int limit, Instant now, Duration claimLease);

	default boolean markPublished(UUID eventId) {
		return markPublished(eventId, -1);
	}

	boolean markPublished(UUID eventId, int expectedAttemptCount);

	default boolean markRetry(UUID eventId, Instant nextAttemptAt) {
		return markRetry(eventId, -1, nextAttemptAt);
	}

	boolean markRetry(UUID eventId, int expectedAttemptCount, Instant nextAttemptAt);

	boolean markDeferredNoConsumer(UUID eventId, int expectedAttemptCount, Instant nextAttemptAt);

	record OutboxEventRecord(
			UUID eventId,
			UUID tenantId,
			String eventType,
			int schemaVersion,
			String aggregateType,
			UUID aggregateId,
			String payloadJson,
			int attemptCount,
			Instant occurredAt) {
	}
}
