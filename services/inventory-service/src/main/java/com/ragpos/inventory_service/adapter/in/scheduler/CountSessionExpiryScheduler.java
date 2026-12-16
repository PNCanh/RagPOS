package com.ragpos.inventory_service.adapter.in.scheduler;

import com.ragpos.inventory_service.application.command.ManageCountSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
		name = "inventory.count.expiry-scheduler-enabled",
		havingValue = "true",
		matchIfMissing = true)
public class CountSessionExpiryScheduler {

	private static final Logger log = LoggerFactory.getLogger(CountSessionExpiryScheduler.class);

	private final ManageCountSession manageCountSession;

	public CountSessionExpiryScheduler(ManageCountSession manageCountSession) {
		this.manageCountSession = manageCountSession;
	}

	@Scheduled(fixedDelayString = "${inventory.count.expiry-poll-ms:30000}")
	public void pollExpiredSessions() {
		int expired = manageCountSession.expireOverdueSessions(100);
		if (expired > 0) {
			log.info("Expired {} overdue stock count session(s).", expired);
		}
	}
}
