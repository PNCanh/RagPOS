package com.ragpos.order_service.application.service;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.application.port.in.OrderCheckoutUseCase;
import com.ragpos.order_service.domain.model.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 30 s: finish paid orders whose SALE_OUT commit failed earlier (Inventory outage), one transaction each. */
@Component
public class PendingStockScheduler {

    private static final Logger log = LoggerFactory.getLogger(PendingStockScheduler.class);

    private final OrderRepository orders;
    private final OrderCheckoutUseCase checkout;

    public PendingStockScheduler(OrderRepository orders, OrderCheckoutUseCase checkout) {
        this.orders = orders;
        this.checkout = checkout;
    }

    @Scheduled(fixedDelayString = "${ragpos.checkout.stock-retry-ms:30000}", initialDelayString = "${ragpos.checkout.stock-retry-ms:30000}")
    public int retryPendingStock() {
        int completed = 0;
        for (OrderEntity order : orders.findTop50ByStatusOrderByPaidAtAsc(OrderStatus.PAID_PENDING_STOCK)) {
            try {
                if (checkout.retryStock(order.getTenantId(), order.getOrderId())) {
                    completed++;
                }
            } catch (RuntimeException ex) {
                log.warn("Retrying stock for order {} failed: {}", order.getOrderId(), ex.getMessage());
            }
        }
        return completed;
    }
}
