package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.command.StockMovementCommand;
import com.ragpos.inventory_service.application.query.StockMovementResult;

import java.util.UUID;

/**
 * FR-INV02 (stock-in) and FR-INV03 (stock-out). Each call runs in one transaction: lock the balance row,
 * change S, append stock_transactions and finish the operation_requests row. {@code idempotencyKey} is the
 * client's Idempotency-Key header; the same key with the same payload returns the first result.
 */
public interface StockMovementUseCase {

    StockMovementResult stockIn(UUID tenantId, UUID actorUserId, String idempotencyKey, StockMovementCommand command);

    StockMovementResult stockOut(UUID tenantId, UUID actorUserId, String idempotencyKey, StockMovementCommand command);
}
