package com.ragpos.order_service.application.query;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What Report needs about a sale: the payload of the OrderCompleted event and of the reconciliation feed
 * ({@code GET /internal/orders/completed}) are this same shape, so both paths feed report_orders identically.
 */
public record CompletedOrderView(UUID tenantId, UUID orderId, String orderNumber, UUID customerId, UUID createdBy,
                                 Instant completedAt, Instant paidAt, String currency, BigDecimal grossAmount,
                                 BigDecimal discountAmount, BigDecimal totalAmount, UUID paymentId, UUID stockOperationId,
                                 List<Item> items) {

    public record Item(UUID orderItemId, UUID productId, String sku, String productName, String unitCode, BigDecimal quantity,
                       BigDecimal unitPrice, BigDecimal grossLineAmount, BigDecimal lineDiscountAmount, BigDecimal lineTotalAmount) {
    }

    public static CompletedOrderView of(OrderEntity o, List<OrderItemEntity> lines) {
        return new CompletedOrderView(o.getTenantId(), o.getOrderId(), o.getOrderNumber(), o.getCustomerId(), o.getCreatedBy(),
                o.getCompletedAt(), o.getPaidAt(), o.getCurrency(), o.getGrossAmount(), o.getDiscountAmount(), o.getTotalAmount(),
                o.getPaymentId(), o.getStockOperationId(),
                lines.stream().map(l -> new Item(l.getOrderItemId(), l.getProductId(), l.getSkuSnapshot(), l.getProductNameSnapshot(),
                        l.getUnitSnapshot(), l.getQuantity(), l.getUnitPrice(), l.getGrossLineAmount(), l.getLineDiscountAmount(),
                        l.getLineTotalAmount())).toList());
    }
}
