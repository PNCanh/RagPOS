package com.ragpos.inventory_service.adapter.out.client;

import com.ragpos.inventory_service.application.port.out.OutboxEventPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import org.springframework.stereotype.Component;

/**
 * Placeholder outbox adapter for Phase 1 while no downstream broker/consumer is wired (D4-07).
 * Intentionally returns supports(...) == false so events stay durable PENDING instead of being
 * falsely marked PUBLISHED by a log-only stub.
 */
@Component
public class Phase1OutboxEventPublisher implements OutboxEventPublisher {

	@Override
	public boolean supports(String eventType) {
		return false;
	}

	@Override
	public void publish(OutboxEventRecord event) {
		throw new IllegalStateException("No downstream outbox consumer active in Phase 1.");
	}
}
