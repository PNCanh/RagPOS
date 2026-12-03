package com.ragpos.order_service.application.query;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.ReturnItemEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.ReturnRequestEntity;
import com.ragpos.order_service.domain.model.RefundStatus;
import com.ragpos.order_service.domain.model.ReturnStatus;
import com.ragpos.order_service.domain.model.StockReturnStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A return request with its lines, as the POS, Payment and Inventory read it. */
public record ReturnView(
        UUID returnId,
        UUID orderId,
        String orderNumber,
        ReturnStatus status,
        String reason,
        /** Expected refund while REQUESTED; the approved refund afterwards. */
        BigDecimal refundAmount,
        String currency,
        UUID paymentId,
        UUID refundId,
        RefundStatus refundStatus,
        StockReturnStatus stockReturnStatus,
        /** Inventory operation of the original SALE_OUT, for the return receipt. */
        UUID stockOperationId,
        UUID requestedBy,
        UUID approvedBy,
        Instant decidedAt,
        String decisionReason,
        Instant createdAt,
        Instant updatedAt,
        List<Item> items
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
            BigDecimal requestedQuantity,
            BigDecimal approvedQuantity,
            BigDecimal approvedRefundAmount,
            BigDecimal receivedQuantity,
            BigDecimal refundedQuantity
    ) {
        static Item of(ReturnItemEntity ri, OrderItemEntity line) {
            return new Item(ri.getReturnItemId(), ri.getOrderItemId(), line.getProductId(), line.getSkuSnapshot(),
                    line.getProductNameSnapshot(), line.getUnitSnapshot(), line.getQuantityScaleSnapshot(), line.getQuantity(),
                    line.getUnitPrice(), ri.getRequestedQuantity(), ri.getApprovedQuantity(), ri.getApprovedRefundAmount(),
                    ri.getReceivedQuantity(), ri.getRefundedQuantity());
        }
    }

    public static ReturnView of(ReturnRequestEntity r, OrderEntity order, List<ReturnItemEntity> items, Map<UUID, OrderItemEntity> lines) {
        return new ReturnView(r.getReturnId(), r.getOrderId(), order.getOrderNumber(), r.getStatus(), r.getReason(), r.getRefundAmount(),
                order.getCurrency(), order.getPaymentId(), r.getRefundId(), r.getRefundStatus(), r.getStockReturnStatus(),
                order.getStockOperationId(), r.getRequestedBy(), r.getApprovedBy(), r.getDecidedAt(), r.getDecisionReason(),
                r.getCreatedAt(), r.getUpdatedAt(),
                items.stream().map(ri -> Item.of(ri, lines.get(ri.getOrderItemId()))).toList());
    }
}
