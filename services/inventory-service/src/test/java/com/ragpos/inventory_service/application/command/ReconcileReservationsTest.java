package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.*;

import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.*;
import com.ragpos.inventory_service.domain.model.InventoryAlertType;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ReconcileReservationsTest {

	private static final UUID TENANT = UUID.fromString("11111111-1111-4111-8111-111111111111");
	private static final UUID ORDER_1 = UUID.fromString("22222222-2222-4222-8222-222222222201");
	private static final UUID RES_1 = UUID.fromString("55555555-5555-4555-8555-555555555501");
	private static final UUID PROD_1 = UUID.fromString("44444444-4444-4444-8444-444444444401");

	@Test
	void expiresAndQueuesOutboxWhenPaymentVerifiedClosedUnpaid() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:10:00Z"));
		var store = new FakeReconcileStore(TENANT, RES_1, ORDER_1, Instant.parse("2026-12-16T09:10:00Z"));
		OrderPaymentReconciliationClient client = (t, o, r, attempt) -> VerificationOutcome.CLOSED_UNPAID;
		var service = new ReconcileReservations(store, null, client, clock);

		int processed = service.processDueReservations(clock.instant());
		assertEquals(1, processed);
		assertEquals(ReservationStatus.EXPIRED, store.status);
		assertEquals(0, BigDecimal.ZERO.compareTo(store.reservedQty));
		assertEquals(1, store.outboxExpiredEvents.size());
		assertEquals("EXPIRE", store.historyActions.getLast());
	}

	@Test
	void keepsActiveAndCreatesSingleDedupedR15AlertAfterFiveMinutesWhenUnknown() {
		Instant expiresAt = Instant.parse("2026-12-16T09:10:00Z");
		var clock = new MutableClock(expiresAt);
		var store = new FakeReconcileStore(TENANT, RES_1, ORDER_1, expiresAt);
		OrderPaymentReconciliationClient client = (t, o, r, attempt) -> VerificationOutcome.UNKNOWN;
		var service = new ReconcileReservations(store, null, client, clock);

		// At 09:10: UNKNOWN -> stays ACTIVE & R unchanged, requires_reconciliation=true, next=+30s, 0 alerts
		service.processDueReservations(clock.instant());
		assertEquals(ReservationStatus.ACTIVE, store.status);
		assertTrue(store.requiresReconciliation);
		assertEquals(0, new BigDecimal("3").compareTo(store.reservedQty));
		assertEquals(Instant.parse("2026-12-16T09:10:30Z"), store.nextReconciliationAt);
		assertEquals(0, store.alerts.size());

		// At 09:15:01 (> 5m overdue) -> creates exact 1 RECONCILIATION_OVERDUE alert, schedules +5m
		clock.set(Instant.parse("2026-12-16T09:15:01Z"));
		service.processDueReservations(clock.instant());
		assertEquals(1, store.alerts.size());
		assertEquals(InventoryAlertType.RECONCILIATION_OVERDUE, store.alerts.getFirst());
		assertEquals(Instant.parse("2026-12-16T09:20:01Z"), store.nextReconciliationAt);

		// At 09:20:01 -> STILL UNKNOWN -> MUST NOT create duplicate alert (still total 1)
		clock.set(Instant.parse("2026-12-16T09:20:01Z"));
		service.processDueReservations(clock.instant());
		assertEquals(1, store.alerts.size());
	}

	@Test
	void keepsActiveWhenPaidAndCreatesImmediateR17AlertOnLatePaymentAfterRelease() {
		Instant expiresAt = Instant.parse("2026-12-16T09:10:00Z");
		var clock = new MutableClock(expiresAt);
		var store = new FakeReconcileStore(TENANT, RES_1, ORDER_1, expiresAt);
		OrderPaymentReconciliationClient client = (t, o, r, attempt) -> VerificationOutcome.PAID;
		var service = new ReconcileReservations(store, null, client, clock);

		// At 09:10: PAID -> never releases stock; stays ACTIVE + requires_reconciliation=true
		service.processDueReservations(clock.instant());
		assertEquals(ReservationStatus.ACTIVE, store.status);
		assertTrue(store.requiresReconciliation);
		assertEquals(0, new BigDecimal("3").compareTo(store.reservedQty));

		// Late payment on EXPIRED/RELEASED reservation -> immediate R17 alert, S and R untouched
		store.status = ReservationStatus.EXPIRED;
		store.reservedQty = BigDecimal.ZERO;
		store.onHandQty = new BigDecimal("10");
		UUID alertId = service.recordLatePaymentAfterRelease(new LatePaymentCommand(
				TENANT, RES_1, ORDER_1, UUID.randomUUID(), clock.instant(), "QR webhook arrived late", "payment-service"));
		assertNotNull(alertId);
		assertEquals(1, store.alerts.stream().filter(t -> t == InventoryAlertType.LATE_PAYMENT_AFTER_RELEASE).count());
		assertEquals(0, new BigDecimal("10").compareTo(store.onHandQty));
		assertEquals(0, BigDecimal.ZERO.compareTo(store.reservedQty));
	}

	@Test
	void d12_03And06_rejectsStaleWorkerFencePreservesPaidConfirmedAndResumesHttpCheckpoint() {
		Instant expiresAt = Instant.parse("2026-12-16T09:10:00Z");
		var clock = new MutableClock(expiresAt);
		var store = new FakeReconcileStore(TENANT, RES_1, ORDER_1, expiresAt);
		store.simulateStaleFenceOnNextWrite = true;
		OrderPaymentReconciliationClient client = (t, o, r, attempt) -> VerificationOutcome.CLOSED_UNPAID;
		var service = new ReconcileReservations(store, null, client, clock);

		// D12-03: Stale worker fence rejected -> processed=0 and reservation stays ACTIVE
		int processed = service.processDueReservations(clock.instant());
		assertEquals(0, processed);
		assertEquals(ReservationStatus.ACTIVE, store.status);

		// D12-06: ResumeFinalize completes CLOSED_UNPAID WITHOUT invoking HTTP client again!
		store.simulateStaleFenceOnNextWrite = false;
		store.resumeFinalizeOutcome = VerificationOutcome.CLOSED_UNPAID;
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		OrderPaymentReconciliationClient failIfCalled = (t, o, r, attempt) -> {
			calls.incrementAndGet();
			return VerificationOutcome.UNKNOWN;
		};
		var resumeService = new ReconcileReservations(store, null, failIfCalled, clock);
		RecheckResult res = resumeService.manualRecheck(TENANT, UUID.randomUUID(), RES_1, "recheck-resume-1");
		assertEquals(0, calls.get(), "ResumeFinalize after HTTP checkpoint MUST NOT call Payment HTTP again");
		assertEquals(ReservationStatus.EXPIRED, res.reservationStatus());
		assertEquals("CLOSED_UNPAID", res.outcome());
	}

	static final class MutableClock extends Clock {
		private final AtomicReference<Instant> now;
		MutableClock(Instant i) { this.now = new AtomicReference<>(i); }
		void set(Instant next) { this.now.set(next); }
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId z) { return this; }
		@Override public Instant instant() { return now.get(); }
	}

	static final class FakeReconcileStore implements ReservationStore {
		final UUID tenantId;
		final UUID reservationId;
		final UUID orderId;
		final Instant expiresAt;
		ReservationStatus status = ReservationStatus.ACTIVE;
		boolean requiresReconciliation = false;
		BigDecimal onHandQty = new BigDecimal("10");
		BigDecimal reservedQty = new BigDecimal("3");
		Instant lastReconciliationAt;
		Instant nextReconciliationAt;
		int reconciliationAttempts = 0;
		Instant reconciliationAlertedAt;
		final List<String> historyActions = new ArrayList<>();
		final List<UUID> outboxExpiredEvents = new ArrayList<>();
		final List<InventoryAlertType> alerts = new ArrayList<>();
		final Set<String> dedupeAlerts = new HashSet<>();
		boolean simulateStaleFenceOnNextWrite;
		VerificationOutcome resumeFinalizeOutcome;

		FakeReconcileStore(UUID t, UUID r, UUID o, Instant exp) {
			this.tenantId = t; this.reservationId = r; this.orderId = o; this.expiresAt = exp;
		}

		@Override
		public List<DueReservationRecord> findDueForReconciliation(Instant now, int limit) {
			if (status == ReservationStatus.ACTIVE && !now.isBefore(expiresAt)
					&& (nextReconciliationAt == null || !now.isBefore(nextReconciliationAt))) {
				return List.of(new DueReservationRecord(tenantId, reservationId, orderId, expiresAt,
						lastReconciliationAt, nextReconciliationAt, reconciliationAttempts, reconciliationAlertedAt,
						expiresAt.minusSeconds(600), UUID.randomUUID(), 1L, null));
			}
			return List.of();
		}

		@Override
		public boolean expireFromReconciliation(UUID t, UUID r, UUID lockToken, long fence, Instant now, String tt, UUID reqBy, String detail) {
			if (simulateStaleFenceOnNextWrite) {
				return false;
			}
			expireFromReconciliation(t, r, now, tt, reqBy, detail);
			return true;
		}

		@Override
		public void expireFromReconciliation(UUID t, UUID r, Instant now, String triggerType, UUID reqBy, String detail) {
			status = ReservationStatus.EXPIRED;
			reservedQty = BigDecimal.ZERO;
			historyActions.add("EXPIRE");
			outboxExpiredEvents.add(r);
		}

		@Override
		public void recordReconciliationUnknown(UUID t, UUID r, String triggerType, UUID reqBy, Instant now, Instant nextAttemptAt, String detail, boolean createOverdueAlert) {
			requiresReconciliation = true;
			lastReconciliationAt = now;
			nextReconciliationAt = nextAttemptAt;
			reconciliationAttempts++;
			if (createOverdueAlert && dedupeAlerts.add("RECONCILIATION_OVERDUE:" + r)) {
				reconciliationAlertedAt = now;
				alerts.add(InventoryAlertType.RECONCILIATION_OVERDUE);
			}
		}

		@Override
		public void recordReconciliationPaidConfirmed(UUID t, UUID r, String triggerType, UUID reqBy, Instant now, String detail) {
			requiresReconciliation = true;
			lastReconciliationAt = now;
			reconciliationAttempts++;
		}

		@Override
		public UUID recordLatePaymentAfterRelease(LatePaymentCommand cmd, Instant now) {
			if (status != ReservationStatus.RELEASED && status != ReservationStatus.EXPIRED) {
				throw InventoryException.conflict("RESERVATION_NOT_RELEASED", "Giữ chỗ chưa giải phóng.");
			}
			if (dedupeAlerts.add("LATE_PAYMENT_AFTER_RELEASE:" + cmd.reservationId())) {
				alerts.add(InventoryAlertType.LATE_PAYMENT_AFTER_RELEASE);
			}
			return UUID.nameUUIDFromBytes(cmd.reservationId().toString().getBytes());
		}

		@Override public ReserveOperationCheck beginOrReplayReserve(UUID t, UUID o, UUID op, String h, String c) { return null; }
		@Override public PendingPostCheckRecord holdStockPendingPostCheck(ReserveHoldCommand c) { return null; }
		@Override public FinalizeVerifyOutcome finalizeVerified(UUID t, UUID r, UUID op, Instant n) { return null; }
		@Override public void compensatePriceMismatch(UUID t, UUID r, UUID op, String ec, String em, Instant n, List<InventoryException.LineError> le) {}
		@Override public void expireDuringPostCheck(UUID t, UUID r, UUID op, Instant n) {}
		@Override public void releaseStalePendingPostCheck(UUID t, UUID r, UUID op, Instant n, String d) {}
		@Override public List<PendingPostCheckRecord> findStalePendingPostChecks(Instant c, int l) { return List.of(); }
		@Override public ReleaseResult release(ReleaseCommand c) { return null; }
		@Override public IssueOutcome issue(IssueCommand c) { return null; }
		@Override public RecheckStartOutcome beginOrReplayRecheck(UUID t, UUID r, UUID a, String k, String h) {
			if (resumeFinalizeOutcome != null) {
				return new RecheckStartOutcome.ResumeFinalize(orderId, resumeFinalizeOutcome, UUID.randomUUID(), 2L, "resumed");
			}
			return null;
		}
		@Override public RecheckResult finalizeRecheckOutcome(UUID t, UUID r, UUID a, String k, VerificationOutcome o, Instant n, String d) {
			if (o == VerificationOutcome.CLOSED_UNPAID) {
				expireFromReconciliation(t, r, n, "MANUAL_RECHECK", a, d);
				return new RecheckResult(UUID.randomUUID(), r, orderId, status, false, "CLOSED_UNPAID", d, n);
			}
			return null;
		}
		@Override public Optional<OrderReservationLookupView> findByOrderId(UUID t, UUID o) { return Optional.empty(); }
		@Override public ProductReservationsView findActiveProductReservations(UUID t, UUID p, Instant n) { return null; }
		@Override public ReservationHistoryPage findReservationHistory(UUID t, Instant f, Instant to, UUID p, UUID o, String a, int pg, int sz) { return null; }
		@Override public ReconciliationQueuePage findReconciliations(UUID t, int pg, int sz) { return null; }
	}
}
