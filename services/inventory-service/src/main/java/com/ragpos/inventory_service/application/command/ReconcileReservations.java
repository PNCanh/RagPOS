package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.DueReservationRecord;
import com.ragpos.inventory_service.application.port.out.ReservationStore.LatePaymentCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.PendingPostCheckRecord;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckStartOutcome;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Reconciles expired ACTIVE reservations, stale PENDING_POST_CHECK holds, OWNER manual rechecks (R15, R16),
 * and late payments arriving after reservation release/expiry (R17).
 */
@Service
public class ReconcileReservations {

	private static final Logger log = LoggerFactory.getLogger(ReconcileReservations.class);

	public static final Duration OVERDUE_ALERT_THRESHOLD = Duration.ofMinutes(5);
	public static final Duration SHORT_RECHECK_BACKOFF = Duration.ofSeconds(30);
	public static final Duration OVERDUE_RECHECK_BACKOFF = Duration.ofMinutes(5);
	public static final Duration POST_CHECK_RECOVER_AFTER = Duration.ofSeconds(15);
	public static final Duration POST_CHECK_STALE_RELEASE_AFTER = Duration.ofSeconds(30);
	public static final Duration RECONCILIATION_LEASE_DURATION = Duration.ofSeconds(30);

	private final ReservationStore store;
	private final ReserveOrderStock reserveOrderStock;
	private final OrderPaymentReconciliationClient reconciliationClient;
	private final Clock clock;
	private final String workerOwnerId = "worker-" + UUID.randomUUID();

	@Autowired
	public ReconcileReservations(
			ReservationStore store,
			ReserveOrderStock reserveOrderStock,
			OrderPaymentReconciliationClient reconciliationClient,
			Clock clock) {
		this.store = store;
		this.reserveOrderStock = reserveOrderStock;
		this.reconciliationClient = reconciliationClient;
		this.clock = clock;
	}

	public int processDueReservations(Instant now) {
		Instant effectiveNow = now == null ? clock.instant() : now;
		int processed = 0;

		// 1. Recover or release stale PENDING_POST_CHECK holds (V3-06 #2, #3)
		List<PendingPostCheckRecord> stalePending = store.findStalePendingPostChecks(
				effectiveNow.minus(POST_CHECK_RECOVER_AFTER), 50);
		for (PendingPostCheckRecord rec : stalePending) {
			try {
				boolean expired = !effectiveNow.isBefore(rec.expiresAt());
				boolean pastGrace = effectiveNow.isAfter(rec.createdAt().plus(POST_CHECK_STALE_RELEASE_AFTER));
				if (expired || pastGrace || reserveOrderStock == null) {
					store.releaseStalePendingPostCheck(
							rec.tenantId(), rec.reservationId(), rec.operationId(), effectiveNow,
							expired
									? "Giữ chỗ hết hạn khi chưa hoàn tất đối chiếu giá."
									: "Quá hạn đối chiếu giá sau giữ hàng (>30s), tự động giải phóng an toàn.");
					processed++;
				} else {
					reserveOrderStock.verifyAndFinalizePostCheck(
							rec.tenantId(), rec.reservationId(), rec.operationId(),
							rec.expiresAt(), rec.expectedPrices());
					processed++;
				}
			} catch (InventoryException ex) {
				log.debug("Post-check recovery notice for reservation {}: {}", rec.reservationId(), ex.code());
			}
		}

		// 2. Claim & process expired ACTIVE (already VERIFIED) reservations via Order/Payment reconciliation (D12-03)
		List<DueReservationRecord> dueList = store.claimDueForReconciliation(
				effectiveNow, workerOwnerId, RECONCILIATION_LEASE_DURATION, 100);
		for (DueReservationRecord due : dueList) {
			VerificationOutcome outcome;
			try {
				outcome = reconciliationClient.verifyAndCloseUnpaid(
						due.tenantId(), due.orderId(), due.reservationId(),
						attemptId(due.tenantId(), due.reservationId(), due.reconciliationAttempts()));
			} catch (RuntimeException ex) {
				log.warn("Reconciliation client error for reservation {}: {}", due.reservationId(), ex.getClass().getSimpleName());
				outcome = VerificationOutcome.INDETERMINATE;
			}
			Instant decisionNow = now == null ? clock.instant() : effectiveNow;
			switch (outcome) {
				case CLOSED_UNPAID -> {
					if (store.expireFromReconciliation(
							due.tenantId(), due.reservationId(), due.lockToken(), due.fenceVersion(), decisionNow,
							"EXPIRY_CHECK", null,
							"Order/Payment xác nhận đơn chưa thanh toán và đã khóa thu tiền.")) {
						processed++;
					}
				}
				case PAID -> {
					if (store.recordReconciliationPaidConfirmed(
							due.tenantId(), due.reservationId(), due.lockToken(), due.fenceVersion(),
							"EXPIRY_CHECK", null, decisionNow,
							"Đơn hàng đã thanh toán khi giữ chỗ hết hạn; giữ ACTIVE chờ xuất bán.")) {
						processed++;
					}
				}
				case UNKNOWN, INDETERMINATE -> {
					boolean overdueOver5Min = !decisionNow.isBefore(due.expiresAt().plus(OVERDUE_ALERT_THRESHOLD));
					Instant nextAttempt = overdueOver5Min
							? decisionNow.plus(OVERDUE_RECHECK_BACKOFF)
							: decisionNow.plus(SHORT_RECHECK_BACKOFF);
					boolean createOverdueAlert = overdueOver5Min && due.reconciliationAlertedAt() == null;
					if (store.recordReconciliationUnknown(
							due.tenantId(), due.reservationId(), due.lockToken(), due.fenceVersion(),
							"EXPIRY_CHECK", null, decisionNow, nextAttempt,
							"Không thể xác nhận trạng thái thanh toán từ Order/Payment (UNKNOWN).",
							createOverdueAlert, outcome == VerificationOutcome.UNKNOWN)) {
						processed++;
					}
				}
			}
		}
		return processed;
	}

	public RecheckResult manualRecheck(UUID tenantId, UUID actorId, UUID reservationId, String requestKey) {
		if (tenantId == null || actorId == null || reservationId == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin xác thực hoặc giữ chỗ cần kiểm tra lại.");
		}
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.RECHECK_RESERVATION,
				reservationId,
				"MANUAL_RECHECK",
				Map.of("reservationId", reservationId.toString()));

		RecheckStartOutcome start = store.beginOrReplayRecheck(
				tenantId, reservationId, actorId, normalizedKey, requestHash);
		if (start instanceof RecheckStartOutcome.AlreadyDecided decided) {
			return decided.result();
		}
		if (start instanceof RecheckStartOutcome.ResumeFinalize resume) {
			String detail = resume.detail() != null ? resume.detail() : detailForManualRecheck(resume.outcome());
			return store.finalizeRecheckOutcome(
					tenantId, reservationId, actorId, normalizedKey, resume.outcome(),
					resume.lockToken(), resume.fenceVersion(), clock.instant(), detail);
		}
		RecheckStartOutcome.Proceed proceed = (RecheckStartOutcome.Proceed) start;
		VerificationOutcome outcome = reconciliationClient.verifyAndCloseUnpaid(
				tenantId, proceed.orderId(), reservationId, attemptId(tenantId, reservationId, proceed.attempts()));
		Instant httpNow = clock.instant();
		String detail = detailForManualRecheck(outcome);
		store.recordRecheckHttpOutcome(
				tenantId, reservationId, actorId, normalizedKey, outcome,
				proceed.lockToken(), proceed.fenceVersion(), httpNow, detail);
		return store.finalizeRecheckOutcome(
				tenantId, reservationId, actorId, normalizedKey, outcome,
				proceed.lockToken(), proceed.fenceVersion(), clock.instant(), detail);
	}

	// The persisted counter advances only on a committed business response, never on lease takeover.
	private static UUID attemptId(UUID tenant, UUID reservation, int completed) {
		return UUID.nameUUIDFromBytes(("close-v1:" + tenant + ":" + reservation + ":" + completed)
				.getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	private static String detailForManualRecheck(VerificationOutcome outcome) {
		return switch (outcome) {
			case CLOSED_UNPAID -> "Kiểm tra thủ công xác nhận đơn chưa thanh toán và đã khóa thu tiền; giải phóng giữ chỗ.";
			case PAID -> "Kiểm tra thủ công phát hiện đơn đã thanh toán; giữ nguyên ACTIVE để hoàn tất xuất bán.";
			case INDETERMINATE -> "Chưa nhận được phản hồi hợp lệ, tiếp tục cùng lượt đối soát.";
			case UNKNOWN -> "Kiểm tra thủ công chưa xác nhận được trạng thái thanh toán (UNKNOWN).";
		};
	}

	public UUID recordLatePaymentAfterRelease(LatePaymentCommand cmd) {
		if (cmd == null || cmd.tenantId() == null || cmd.reservationId() == null || cmd.orderId() == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin giữ chỗ hoặc đơn hàng.");
		}
		if (cmd.callerService() == null || cmd.callerService().isBlank()) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ gọi.");
		}
		if (cmd.paymentId() == null || cmd.paidAt() == null) {
			throw InventoryException.badRequest("PAYMENT_PROOF_REQUIRED", "Bắt buộc có paymentId và paidAt khi báo thu muộn.");
		}
		return store.recordLatePaymentAfterRelease(cmd, clock.instant());
	}
}
