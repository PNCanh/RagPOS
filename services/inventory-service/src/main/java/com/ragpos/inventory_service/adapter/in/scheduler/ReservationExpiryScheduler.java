package com.ragpos.inventory_service.adapter.in.scheduler;

import com.ragpos.inventory_service.application.command.ReconcileReservations;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
		name = "inventory.reservation.expiry-scheduler-enabled",
		havingValue = "true",
		matchIfMissing = true)
public class ReservationExpiryScheduler {

	private static final Logger log = LoggerFactory.getLogger(ReservationExpiryScheduler.class);

	private final ReconcileReservations reconcileReservations;
	private final Clock clock;

	public ReservationExpiryScheduler(ReconcileReservations reconcileReservations, Clock clock) {
		this.reconcileReservations = reconcileReservations;
		this.clock = clock;
	}

	@Scheduled(initialDelayString = "${inventory.reservation.expiry-poll-ms:30000}", fixedDelayString = "${inventory.reservation.expiry-poll-ms:30000}")
	public void pollDueReservations() {
		int processed = reconcileReservations.processDueReservations(clock.instant());
		if (processed > 0) {
			log.info("Processed {} overdue or pending reservation reconciliation(s).", processed);
		}
	}
}
