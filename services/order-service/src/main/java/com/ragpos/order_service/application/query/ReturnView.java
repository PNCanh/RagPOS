package com.ragpos.order_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A return request with its lines, as the POS (/api/returns), Inventory and Payment (/internal/returns) read it.
 * {@code refundErrorCode} is only set on the approve/retry response when Payment refused the refund.
 */
public record ReturnView(
        UUID returnId,
        UUID orderId,
        String orderNumber,
        String status,
        String reason,
        BigDecimal refundAmount,
        String currency,
        UUID paymentId,
        UUID refundId,
        String refundStatus,
        String stockReturnStatus,
        UUID stockOperationId,
        UUID requestedBy,
        UUID approvedBy,
        Instant decidedAt,
        String decisionReason,
        Instant createdAt,
        Instant updatedAt,
        List<Item> items,
        @JsonInclude(JsonInclude.Include.NON_NULL) String refundErrorCode
) {

    public record Item(
            UUID returnItemId,
            UUID orderItemId,
            UUID productId,
            String sku,
            String productName,
            String unitCode,
            int quantityScale,
            BigDecimal soldQuantity,
            BigDecimal unitPrice,
            BigDecimal lineTotalAmount,
            BigDecimal requestedQuantity,
            BigDecimal approvedQuantity,
            BigDecimal approvedRefundAmount,
            BigDecimal receivedQuantity,
            BigDecimal refundedQuantity
    ) {
    }

    public ReturnView withRefundError(String errorCode) {
        return new ReturnView(returnId, orderId, orderNumber, status, reason, refundAmount, currency, paymentId, refundId,
                refundStatus, stockReturnStatus, stockOperationId, requestedBy, approvedBy, decidedAt, decisionReason,
                createdAt, updatedAt, items, errorCode);
    }

    /** Page of {@code GET /api/returns}, newest first. */
    public record Page(List<ReturnView> items, int page, int size, long totalElements, int totalPages) {
    }
}
