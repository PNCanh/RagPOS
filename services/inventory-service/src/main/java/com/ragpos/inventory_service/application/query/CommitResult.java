package com.ragpos.inventory_service.application.query;

import java.util.List;
import java.util.UUID;

/**
 * Outcome of committing a hold (FR-INV09 sale-out). {@code stockOperationId} is the operation_requests id Sales
 * stores on the completed order; the same Idempotency-Key always returns the same result.
 */
public record CommitResult(UUID reservationId, UUID orderId, UUID stockOperationId, List<Line> lines) {

    public record Line(UUID orderItemId, UUID productId, UUID stockTransactionId) {
    }
}
