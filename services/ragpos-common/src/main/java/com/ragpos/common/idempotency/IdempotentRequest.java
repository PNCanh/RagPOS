package com.ragpos.common.idempotency;

import java.util.UUID;

/**
 * Identity of one business operation attempt. {@code requestKey} is stable across retries of the same
 * action (an Idempotency-Key header or a deterministic key such as the order id).
 */
public record IdempotentRequest(
        UUID tenantId,
        String operationType,
        String requestKey,
        String requestHash,
        UUID actorUserId,
        String sourceService
) {
}
