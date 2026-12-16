package com.ragpos.order_service.adapter.in.scheduler;

import com.ragpos.order_service.application.command.QrCheckout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovery for QR checkout: (1) orders stuck in PAID_PENDING_STOCK get the stock commit and completion retried;
 * (2) pending QR attempts whose callback may have been lost are polled at Payment. Off unless
 * {@code order.qr.retry.enabled=true}.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "order.qr.retry.enabled", havingValue = "true")
public class PendingStockRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(PendingStockRetryScheduler.class);

    private final QrCheckout checkout;
    private final QrCheckout.Store store;
    private final int batchSize;
    private final int idleSeconds;

    public PendingStockRetryScheduler(QrCheckout checkout, QrCheckout.Store store,
                                      @Value("${order.qr.retry.batch-size:50}") int batchSize,
                                      @Value("${order.qr.retry.idle-seconds:60}") int idleSeconds) {
        this.checkout = checkout;
        this.store = store;
        this.batchSize = batchSize;
        this.idleSeconds = idleSeconds;
    }

    @Scheduled(fixedDelayString = "${order.qr.retry.interval-ms:30000}",
            initialDelayString = "${order.qr.retry.interval-ms:30000}")
    public void run() {
        for (QrCheckout.OrderRef order : store.stuckPendingStock(batchSize)) {
            try {
                checkout.retryPendingStock(order.tenantId(), order.orderId());
            } catch (RuntimeException failure) {
                log.warn("Pending-stock retry failed for order {}: {}", order.orderId(), failure.toString());
            }
        }
        for (QrCheckout.OrderRef attempt : store.unsettled(idleSeconds, batchSize)) {
            try {
                checkout.reconcile(attempt.tenantId(), attempt.orderId(), attempt.paymentId());
            } catch (RuntimeException failure) {
                log.warn("QR reconciliation failed for order {}: {}", attempt.orderId(), failure.toString());
            }
        }
    }
}
