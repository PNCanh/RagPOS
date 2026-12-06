package com.ragpos.payment_service.application.query;

import com.ragpos.payment_service.adapter.out.persistence.entity.RefundEntity;
import com.ragpos.payment_service.adapter.out.persistence.entity.RefundItemEntity;
import com.ragpos.payment_service.domain.model.RefundStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record RefundView(
        UUID refundId,
        UUID tenantId,
        UUID paymentId,
        UUID orderId,
        UUID returnId,
        RefundStatus status,
        BigDecimal amount,
        String currency,
        String reason,
        String providerName,
        String providerRefundId,
        String allocationStatus,
        UUID requestedBy,
        Instant refundedAt,
        Instant createdAt,
        List<RefundItemView> items
) {
    public record RefundItemView(UUID refundItemId, UUID orderItemId, UUID returnItemId, UUID productId,
                                 BigDecimal returnedQuantity, BigDecimal allocatedAmount) {
    }

    public static RefundView of(RefundEntity r, List<RefundItemEntity> items) {
        return new RefundView(r.getRefundId(), r.getTenantId(), r.getPaymentId(), r.getOrderId(), r.getReturnId(), r.getStatus(),
                r.getAmount(), r.getCurrency(), r.getReason(), r.getProviderName(), r.getProviderRefundId(),
                r.getAllocationStatus(), r.getRequestedBy(), r.getRefundedAt(), r.getCreatedAt(),
                items.stream().map(i -> new RefundItemView(i.getRefundItemId(), i.getOrderItemId(), i.getReturnItemId(),
                        i.getProductId(), i.getReturnedQuantity(), i.getAllocatedAmount())).toList());
    }
}
