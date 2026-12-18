package com.ragpos.order_service.adapter.in.scheduler;

import com.ragpos.order_service.application.command.ManageReturns;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Re-sends refunds left PENDING because Payment was unreachable at approval. Off unless
 * {@code order.returns.refund-retry.enabled=true}; the manual endpoint POST /api/returns/{id}/refund/retry always works.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "order.returns.refund-retry.enabled", havingValue = "true")
class ReturnRefundRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReturnRefundRetryScheduler.class);

    private final ManageReturns.Store store;
    private final ManageReturns returns;
    private final int batchSize;
    private final int minAgeSeconds;

    ReturnRefundRetryScheduler(ManageReturns.Store store, ManageReturns returns,
                               @Value("${order.returns.refund-retry.batch-size:20}") int batchSize,
                               @Value("${order.returns.refund-retry.min-age-seconds:30}") int minAgeSeconds) {
        this.store = store;
        this.returns = returns;
        this.batchSize = batchSize;
        this.minAgeSeconds = minAgeSeconds;
    }

    @Scheduled(fixedDelayString = "${order.returns.refund-retry.interval-ms:60000}",
            initialDelayString = "${order.returns.refund-retry.interval-ms:60000}")
    void retryPendingRefunds() {
        for (ManageReturns.PendingRefund pending : store.pendingRefunds(batchSize, minAgeSeconds)) {
            try {
                returns.retryRefund(pending.tenantId(), pending.returnId());
            } catch (RuntimeException exception) {
                log.warn("Refund retry for return {} failed: {}", pending.returnId(), exception.getMessage());
            }
        }
    }
}
