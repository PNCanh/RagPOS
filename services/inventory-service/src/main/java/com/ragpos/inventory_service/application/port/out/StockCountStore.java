package com.ragpos.inventory_service.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface StockCountStore {

	CountSessionView openSession(OpenPersistenceCommand cmd);

	ExtendOutcome extendSession(
			UUID tenantId,
			UUID actorUserId,
			UUID sessionId,
			String requestKey,
			String requestHash,
			Instant now);

	CancelOutcome cancelSession(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			UUID sessionId,
			String reason,
			String requestKey,
			String requestHash,
			Instant now);

	int expireOverdueForProductOrActor(UUID tenantId, UUID productId, UUID actorUserId, Instant now);

	int expireOverdueSessions(Instant now, int batchSize);

	record OpenPersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID productId,
			String requestKey,
			String requestHash,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId,
			Instant now) {
	}

	/**
	 * Blind count view intentionally omitting cutoffOnHand / system stock (SC08, SC09).
	 */
	record CountSessionView(
			UUID sessionId,
			UUID productId,
			String status,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			int maxExtensions,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			boolean resumedExisting) {
	}

	sealed interface ExtendOutcome permits ExtendOutcome.Extended, ExtendOutcome.Expired {
		record Extended(CountSessionView session) implements ExtendOutcome {
		}

		record Expired(CountSessionView session) implements ExtendOutcome {
		}
	}

	sealed interface CancelOutcome permits CancelOutcome.Cancelled, CancelOutcome.Expired {
		record Cancelled(CountSessionView session) implements CancelOutcome {
		}

		record Expired(CountSessionView session) implements CancelOutcome {
		}
	}
}
