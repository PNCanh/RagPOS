package com.ragpos.inventory_service.adapter.in.scheduler;

import com.ragpos.inventory_service.application.command.DispatchOutboxEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "inventory.outbox.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayScheduler {

	private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);

	private final DispatchOutboxEvents dispatcher;

	public OutboxRelayScheduler(DispatchOutboxEvents dispatcher) {
		this.dispatcher = dispatcher;
	}

	@Scheduled(fixedDelayString = "${inventory.outbox.poll-delay-ms:10000}")
	public void pollAndDispatch() {
		try {
			int count = dispatcher.dispatchDueEvents();
			if (count > 0) {
				log.debug("Dispatched {} outbox event(s).", count);
			}
		} catch (RuntimeException ex) {
			log.error("Outbox relay poll failed: {}", ex.getClass().getSimpleName());
		}
	}
}
