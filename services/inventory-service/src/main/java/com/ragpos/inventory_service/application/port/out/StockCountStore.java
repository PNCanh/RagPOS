package com.ragpos.inventory_service.application.port.out;

import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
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

	Optional<CountSessionView> findActiveSessionForActor(UUID tenantId, UUID actorUserId);

	Optional<SessionProductMeta> findSessionProductMeta(UUID tenantId, UUID sessionId);

	PreviewOutcome previewCount(
			UUID tenantId,
			UUID actorUserId,
			UUID sessionId,
			BigDecimal normalizedActualQuantity);

	SubmitOutcome submitCount(SubmitPersistenceCommand cmd);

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

	record SessionProductMeta(
			UUID sessionId,
			UUID productId,
			UUID countedBy,
			String unitCode,
			int quantityScale,
			BigDecimal cutoffOnHand,
			String status) {
	}

	record SubmitPersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID sessionId,
			String requestKey,
			String requestHash,
			BigDecimal actualQuantity,
			DiscrepancyReason reasonCode,
			String note,
			boolean createAdjustmentIfMismatch,
			String approvalBlockedReason) {
	}

	record CountPreviewResult(
			BigDecimal cutoffSystemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			boolean reasonRequired) {
	}

	record CountSubmissionResult(
			UUID countId,
			UUID sessionId,
			UUID productId,
			String sessionStatus,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			UUID adjustmentId,
			String adjustmentStatus,
			String approvalBlockedReason,
			UUID recountOfCountId,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId,
			Instant countedAt,
			boolean newlySubmitted) {
	}

	sealed interface PreviewOutcome permits PreviewOutcome.Ready, PreviewOutcome.Expired {
		record Ready(CountPreviewResult preview) implements PreviewOutcome {
		}

		record Expired(CountSessionView session) implements PreviewOutcome {
		}
	}

	sealed interface SubmitOutcome permits SubmitOutcome.Submitted, SubmitOutcome.Expired {
		record Submitted(CountSubmissionResult result) implements SubmitOutcome {
		}

		record Expired(CountSessionView session) implements SubmitOutcome {
		}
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
