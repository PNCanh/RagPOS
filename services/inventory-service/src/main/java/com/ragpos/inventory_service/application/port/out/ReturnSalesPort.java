package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What a return receipt needs from order-service: the approved lines of a return and a place to report what was
 * received. Failures other than "return not found" surface as DomainException (502/503 for infrastructure).
 */
public interface ReturnSalesPort {

	/** One approved line: the warehouse may receive up to {@code approvedQuantity - receivedQuantity}. */
	record ReturnLine(UUID returnItemId, UUID orderItemId, UUID productId, String productName, String unitCode,
					  BigDecimal approvedQuantity, BigDecimal receivedQuantity) {
	}

	record ReturnSnapshot(UUID returnId, UUID orderId, String orderNumber, String status, List<ReturnLine> items,
                          String stockReturnStatus, String refundStatus, Boolean canReceiveStock) {
        public ReturnSnapshot(UUID returnId, UUID orderId, String orderNumber, String status, List<ReturnLine> items) {
            this(returnId, orderId, orderNumber, status, items, "PENDING", null, null);
        }
	}

	/** Cumulative received quantity of one return line. */
	record ReceivedLine(UUID returnItemId, BigDecimal receivedQuantity) {
	}

	Optional<ReturnSnapshot> findReturn(UUID tenantId, UUID returnId);

	void reportStockReceived(UUID tenantId, UUID actorUserId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId);
}
