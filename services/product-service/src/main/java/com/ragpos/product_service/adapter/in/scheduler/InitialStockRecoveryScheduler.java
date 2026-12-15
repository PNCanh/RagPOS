package com.ragpos.product_service.adapter.in.scheduler;

import com.ragpos.product_service.application.command.RetryInitialStock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "product.initial-stock.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class InitialStockRecoveryScheduler {

	private static final Logger log = LoggerFactory.getLogger(InitialStockRecoveryScheduler.class);

	private final RetryInitialStock retryInitialStock;

	public InitialStockRecoveryScheduler(RetryInitialStock retryInitialStock) {
		this.retryInitialStock = retryInitialStock;
	}

	@Scheduled(fixedDelayString = "${product.initial-stock.sweep-delay-ms:30000}")
	public void sweep() {
		try {
			int processed = retryInitialStock.sweepPendingAndRetryableIntents(Instant.now());
			if (processed > 0) {
				log.info("Initial stock recovery sweep processed {} intent(s).", processed);
			}
		} catch (RuntimeException ex) {
			log.error("Initial stock recovery sweep failed: {}", ex.getClass().getSimpleName());
		}
	}
}
