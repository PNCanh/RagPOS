package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What Inventory needs from Sales: the payment state before freeing an overdue hold (docs/decisions.md: never free paid
 * stock) and, for return receipts, what an approved return allows back and where to report what came back.
 */
public interface SalesPort {

    /** {@code paymentState} is NONE, PENDING, SUCCEEDED, FAILED or EXPIRED. */
    record OrderPaymentState(UUID orderId, String orderStatus, UUID paymentId, String paymentState) {
    }

    /** Empty when Sales does not know the order. Throws DomainException(503) when Sales cannot be reached. */
    Optional<OrderPaymentState> paymentState(UUID tenantId, UUID orderId);

    /** One approved line of a return: Inventory may receive up to {@code approvedQuantity - receivedQuantity}. */
    record ReturnLine(UUID returnItemId, UUID orderItemId, UUID productId, String sku, String productName, String unitCode,
                      int quantityScale, BigDecimal approvedQuantity, BigDecimal receivedQuantity) {
    }

    /** Mirror of the fields of Sales' ReturnView that Inventory acts on; {@code status} is Sales' ReturnStatus. */
    record ReturnSnapshot(UUID returnId, UUID orderId, String orderNumber, String status, String stockReturnStatus,
                          UUID stockOperationId, List<ReturnLine> items) {
    }

    /** Cumulative quantity received for one return line, as Sales expects it. */
    record ReceivedLine(UUID returnItemId, BigDecimal receivedQuantity) {
    }

    /** Empty when Sales does not know the return. Throws DomainException(503) when Sales cannot be reached. */
    Optional<ReturnSnapshot> findReturn(UUID tenantId, UUID returnId);

    /**
     * Tells Sales the cumulative quantities received per line. Sales' own rules surface with its codes
     * (RECEIVED_EXCEEDS_APPROVED, RETURN_NOT_APPROVED); unreachable → DomainException(503).
     */
    void reportStockReceived(UUID tenantId, UUID actorUserId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId);
}
