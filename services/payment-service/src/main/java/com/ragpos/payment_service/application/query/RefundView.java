package com.ragpos.payment_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read model of one {@code refunds} row with its allocation lines. */
public record RefundView(UUID refundId, UUID tenantId, UUID paymentId, UUID orderId, UUID returnId, String status,
                         BigDecimal amount, String currency, String reason, String providerName,
                         String providerRefundId, String allocationStatus, UUID requestedBy, Instant refundedAt,
                         Instant createdAt, List<Item> items, String refundMethod) {

    public record Item(UUID refundItemId, UUID orderItemId, UUID returnItemId, UUID productId,
                       BigDecimal returnedQuantity, BigDecimal allocatedAmount) {
    }
}
