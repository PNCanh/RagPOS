package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.application.port.out.OutboxEventPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Lease-fenced outbox dispatcher with FOR UPDATE SKIP LOCKED claiming and exponential backoff
 * (15s -> 30s -> 60s -> max 5m) outside DB transactions (Plan 02 Task 8).
 */
@Service
public class DispatchOutboxEvents {

	private static final Logger log = LoggerFactory.getLogger(DispatchOutboxEvents.class);

	private static final int BATCH_SIZE = 50;
	private static final Duration CLAIM_LEASE = Duration.ofSeconds(30);
	private static final Duration NO_CONSUMER_DEFER_INTERVAL = Duration.ofMinutes(10);
	private static final long BASE_BACKOFF_SECONDS = 15L;
	private static final long MAX_BACKOFF_SECONDS = 300L;

	private final OutboxStore outboxStore;
	private final List<OutboxEventPublisher> publishers;
	private final Clock clock;

	@Autowired
	public DispatchOutboxEvents(OutboxStore outboxStore, List<OutboxEventPublisher> publishers) {
		this(outboxStore, publishers, Clock.systemUTC());
	}

	public DispatchOutboxEvents(OutboxStore outboxStore, List<OutboxEventPublisher> publishers, Clock clock) {
		this.outboxStore = outboxStore;
		this.publishers = publishers == null ? List.of() : List.copyOf(publishers);
		this.clock = clock;
	}

	public int dispatchDueEvents() {
		Instant now = clock.instant();
		List<OutboxEventRecord> batch = outboxStore.claimDueBatch(BATCH_SIZE, now, CLAIM_LEASE);
		int publishedCount = 0;
		for (OutboxEventRecord event : batch) {
			try {
				OutboxEventPublisher publisher = publishers.stream()
						.filter(p -> p.supports(event.eventType()))
						.findFirst()
						.orElse(null);
				if (publisher == null) {
					// D4-07: Never mark PUBLISHED when no downstream consumer exists; keep PENDING safely deferred.
					log.debug("Deferring outbox event {} (type={}): no active downstream consumer configured.",
							event.eventId(), event.eventType());
					outboxStore.markDeferredNoConsumer(
							event.eventId(), event.attemptCount(), clock.instant().plus(NO_CONSUMER_DEFER_INTERVAL));
					continue;
				}
				publisher.publish(event);
				if (outboxStore.markPublished(event.eventId(), event.attemptCount())) {
					publishedCount++;
				} else {
					log.debug("Skipped late markPublished for outbox event {} (attempt={}) after lease takeover.",
							event.eventId(), event.attemptCount());
				}
			} catch (RuntimeException ex) {
				log.warn("Outbox event {} ({}) publish failed: {}",
						event.eventId(), event.eventType(), ex.getClass().getSimpleName());
				outboxStore.markRetry(
						event.eventId(), event.attemptCount(), clock.instant().plus(computeBackoff(event.attemptCount())));
			}
		}
		return publishedCount;
	}

	public static Duration computeBackoff(int attemptCount) {
		int exponent = Math.max(0, Math.min(attemptCount - 1, 5));
		long seconds = Math.min(MAX_BACKOFF_SECONDS, BASE_BACKOFF_SECONDS << exponent);
		return Duration.ofSeconds(seconds);
	}
}
