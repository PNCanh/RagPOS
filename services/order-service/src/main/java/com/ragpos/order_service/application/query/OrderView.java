package com.ragpos.order_service.application.query;

import com.ragpos.order_service.domain.model.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderView(
        UUID orderId,
        String orderNumber,
        OrderStatus status,
        UUID customerId,
        UUID createdBy,
        BigDecimal grossAmount,
        BigDecimal discountAmount,
        BigDecimal totalAmount,
        String currency,
        UUID paymentId,
        /** Inventory operation_requests id of the SALE_OUT; set when COMPLETED. */
        UUID stockOperationId,
        UUID reservationId,
        /** When the stock hold lapses; only while AWAITING_PAYMENT. */
        Instant reservationExpiresAt,
        Instant confirmedAt,
        Instant paidAt,
        Instant completedAt,
        Instant cancelledAt,
        String cancellationReason,
        Instant createdAt,
        Instant updatedAt,
        List<OrderItemView> items
) {
    public record OrderItemView(
            UUID orderItemId,
            UUID productId,
            String sku,
            String productName,
            String unitCode,
            int quantityScale,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal grossLineAmount,
            BigDecimal lineDiscountAmount,
            BigDecimal lineTotalAmount
    ) {
    }
}
