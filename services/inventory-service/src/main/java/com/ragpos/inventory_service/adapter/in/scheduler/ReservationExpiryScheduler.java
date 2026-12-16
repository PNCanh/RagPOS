package com.ragpos.inventory_service.adapter.in.scheduler;

import com.ragpos.inventory_service.application.command.ManageReservations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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

	private final ManageReservations manageReservations;
	private final int batchSize;

	public ReservationExpiryScheduler(
			ManageReservations manageReservations,
			@Value("${inventory.reservation.expiry-batch-size:50}") int batchSize) {
		this.manageReservations = manageReservations;
		this.batchSize = batchSize;
	}

	@Scheduled(
			fixedDelayString = "${inventory.reservation.expiry-poll-ms:30000}",
			initialDelayString = "${inventory.reservation.expiry-poll-ms:30000}")
	public void pollOverdueReservations() {
		int expired = manageReservations.expireOverdue(batchSize);
		if (expired > 0) {
			log.info("Expired {} overdue stock reservation(s).", expired);
		}
	}
}
