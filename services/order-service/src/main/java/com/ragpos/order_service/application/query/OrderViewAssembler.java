package com.ragpos.order_service.application.query;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.domain.model.OrderStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
public class OrderViewAssembler {

    public static final String ACTION_CONFIRM = "CONFIRM";

    private final OrderHistoryRepository history;

    public OrderViewAssembler(OrderHistoryRepository history) {
        this.history = history;
    }

    public OrderView view(OrderEntity o, List<OrderItemEntity> lines) {
        List<OrderView.OrderItemView> views = lines.stream().map(l -> new OrderView.OrderItemView(
                l.getOrderItemId(), l.getProductId(), l.getSkuSnapshot(), l.getProductNameSnapshot(), l.getUnitSnapshot(),
                l.getQuantityScaleSnapshot(), l.getQuantity(), l.getUnitPrice(), l.getGrossLineAmount(),
                l.getLineDiscountAmount(), l.getLineTotalAmount())).toList();
        return new OrderView(o.getOrderId(), o.getOrderNumber(), o.getStatus(), o.getCustomerId(), o.getCreatedBy(),
                o.getGrossAmount(), o.getDiscountAmount(), o.getTotalAmount(), o.getCurrency(), o.getPaymentId(), o.getStockOperationId(),
                o.getReservationId(), reservationExpiry(o), o.getConfirmedAt(), o.getPaidAt(), o.getCompletedAt(),
                o.getCancelledAt(), o.getCancellationReason(), o.getCreatedAt(), o.getUpdatedAt(), views);
    }

    /** The hold's expiry is not an order column; it is read back from the CONFIRM audit row. */
    private Instant reservationExpiry(OrderEntity o) {
        if (o.getStatus() != OrderStatus.AWAITING_PAYMENT || o.getReservationId() == null) {
            return null;
        }
        return history.findFirstByTenantIdAndOrderIdAndActionOrderByOccurredAtDesc(o.getTenantId(), o.getOrderId(), ACTION_CONFIRM)
                .map(OrderHistoryEntity::getDetails)
                .map(details -> details == null ? null : details.get("expiresAt"))
                .map(value -> {
                    try {
                        return Instant.parse(String.valueOf(value));
                    } catch (RuntimeException ex) {
                        return null;
                    }
                })
                .orElse(null);
    }
}
