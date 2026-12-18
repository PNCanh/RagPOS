package com.ragpos.common.outbox;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/** Wire format of one outbox event as delivered to a consumer's inbox endpoint. */
public record EventEnvelope(
        UUID eventId,
        UUID tenantId,
        String sourceService,
        String eventType,
        int schemaVersion,
        String aggregateType,
        UUID aggregateId,
        Instant occurredAt,
        JsonNode payload
) {
}
