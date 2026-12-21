package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.*;

import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand.ReserveLine;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ActiveReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.DueReservationRecord;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ExpectedPriceItem;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueLineInput;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueOutcome;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.LatePaymentCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.OrderReservationLookupView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.PendingPostCheckRecord;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ProductReservationsView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckStartOutcome;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReconciliationQueuePage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryPage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationItemView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveHoldCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveOperationCheck;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class ReserveReleaseIssueTest {

	private static final UUID TENANT = UUID.fromString("11111111-1111-4111-8111-111111111111");
	private static final UUID ORDER_1 = UUID.fromString("22222222-2222-4222-8222-222222222201");
	private static final UUID ITEM_1 = UUID.fromString("33333333-3333-4333-8333-333333333301");
	private static final UUID ITEM_2 = UUID.fromString("33333333-3333-4333-8333-333333333302");
	private static final UUID ITEM_3 = UUID.fromString("33333333-3333-4333-8333-333333333303");
	private static final UUID ITEM_4 = UUID.fromString("33333333-3333-4333-8333-333333333304");
	private static final UUID PROD_1 = UUID.fromString("44444444-4444-4444-8444-444444444401");
	private static final UUID PROD_2 = UUID.fromString("44444444-4444-4444-8444-444444444402");
	private static final UUID PROD_3 = UUID.fromString("44444444-4444-4444-8444-444444444403");
	private static final UUID PROD_4 = UUID.fromString("44444444-4444-4444-8444-444444444404");

	@Test
	void rejectsEntireOrderWithAllLineErrorsForInsufficientStockActiveCountDiscontinuedOrPriceChanged() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("2"), bd("0"), false); // wants 5 -> insufficient
		store.seedBalance(PROD_2, bd("10"), bd("0"), true); // active count lock!
		store.seedBalance(PROD_3, bd("10"), bd("0"), false); // price changed 10000 -> 12000
		store.seedBalance(PROD_4, bd("10"), bd("0"), false); // OK

		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catalog.put(PROD_2, "chai", 0, "10000", "ACTIVE", 1L);
		catalog.put(PROD_3, "chai", 0, "12000", "ACTIVE", 2L);
		catalog.put(PROD_4, "chai", 0, "10000", "ACTIVE", 1L);

		var service = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		InventoryException ex = assertThrows(InventoryException.class, () -> service.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("5"), "chai", 0, bd("10000"), 1L),
						new ReserveLine(ITEM_2, PROD_2, bd("2"), "chai", 0, bd("10000"), 1L),
						new ReserveLine(ITEM_3, PROD_3, bd("2"), "chai", 0, bd("10000"), 1L),
						new ReserveLine(ITEM_4, PROD_4, bd("2"), "chai", 0, bd("10000"), 1L)))));

		assertEquals(HttpStatus.CONFLICT, ex.status());
		assertEquals("PRICE_CHANGED_BEFORE_RESERVE", ex.code());
		assertEquals(3, ex.lineErrors().size());
		LineError item3Err = ex.lineErrors().stream()
				.filter(e -> PROD_3.equals(e.productId()))
				.findFirst().orElseThrow();
		assertEquals("PRICE_CHANGED_BEFORE_RESERVE", item3Err.code());
		assertEquals(0, bd("12000").compareTo(item3Err.currentSellingPrice()));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_2)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_3)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_4)));
	}

	@Test
	void compensatesAndRejectsWhenPriceOrStatusChangesBetweenPreCheckAndReserveCommit() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);

		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catalog.onSecondLookup(() -> catalog.put(PROD_1, "chai", 0, "12000", "ACTIVE", 2L));

		UUID opId = UUID.randomUUID();
		var service = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		InventoryException ex = assertThrows(InventoryException.class, () -> service.execute(
				new ReserveCommand(TENANT, ORDER_1, opId, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L)))));

		assertEquals(HttpStatus.CONFLICT, ex.status());
		assertEquals("PRICE_CHANGED_BEFORE_RESERVE", ex.code());
		LineError lineErr = ex.lineErrors().getFirst();
		assertEquals(0, bd("12000").compareTo(lineErr.currentSellingPrice()));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));
		var res = store.lastReservation().orElseThrow();
		assertEquals(ReservationStatus.RELEASED, res.status);
		assertEquals(PriceVerificationStatus.PRICE_MISMATCH_RELEASED, res.priceVerificationStatus);
		assertEquals(ReleaseReasonCode.PRICE_CHANGED_CONCURRENTLY, res.releaseReasonCode);
		assertEquals("FAILED", store.operationStatus(opId));
	}

	@Test
	void recoversFromCrashOrProductTimeoutAfterStep2CommitAndHandlesExpiryDuringRecovery() throws Exception {
		// (a) Crash right after TX2 commit -> issue blocked by PENDING_POST_CHECK -> retry reserve completes
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);

		var reserveService = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		var issueService = new IssueOrderStock(store);

		UUID op1 = UUID.randomUUID();
		catalog.failOnSecondLookupWith503(true);
		InventoryException step3Timeout = assertThrows(InventoryException.class, () -> reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, op1, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L)))));
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, step3Timeout.status());
		assertEquals("PROCESSING", store.operationStatus(op1));
		var pendingRes = store.lastReservation().orElseThrow();
		assertEquals(PriceVerificationStatus.PENDING_POST_CHECK, pendingRes.priceVerificationStatus);
		assertEquals(0, bd("3").compareTo(store.reservedOf(PROD_1)));

		// Issue MUST be rejected while PENDING_POST_CHECK
		InventoryException issueBlocked = assertThrows(InventoryException.class, () -> issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, pendingRes.reservationId, ORDER_1, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_1, PROD_1, bd("3"))))));
		assertEquals("RESERVATION_NOT_VERIFIED", issueBlocked.code());

		// Retry reserve with SAME operationId succeeds without double-reserving R
		catalog.failOnSecondLookupWith503(false);
		var recovered = reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, op1, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L))));
		assertEquals(ReservationStatus.ACTIVE, recovered.status());
		assertEquals(PriceVerificationStatus.VERIFIED, recovered.priceVerificationStatus());
		assertEquals(0, bd("3").compareTo(store.reservedOf(PROD_1)));
		assertEquals("SUCCEEDED", store.operationStatus(op1));

		// (b) Stale PENDING_POST_CHECK past >30s grace window released safely (SYSTEM_ERROR)
		var clockB = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var storeB = new InMemoryReservationStore();
		storeB.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catB = new StubCatalogClient();
		catB.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catB.failOnSecondLookupWith503(true);
		var resSvcB = new ReserveOrderStock(storeB, catB, new ObjectMapper(), clockB);
		UUID opB = UUID.randomUUID();
		assertThrows(InventoryException.class, () -> resSvcB.execute(
				new ReserveCommand(TENANT, ORDER_1, opB, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("2"), "chai", 0, bd("10000"), 1L)))));
		clockB.set(Instant.parse("2026-12-16T09:00:35Z")); // >30s stale grace window
		var pendingB = storeB.lastReservation().orElseThrow();
		storeB.releaseStalePendingPostCheck(TENANT, pendingB.reservationId, opB, clockB.instant(), "Product timeout >30s");
		assertEquals(ReservationStatus.RELEASED, pendingB.status);
		assertEquals(ReleaseReasonCode.SYSTEM_ERROR, pendingB.releaseReasonCode);
		assertEquals(0, bd("0").compareTo(storeB.reservedOf(PROD_1)));

		// (c) Recovery finishing AFTER expiresAt -> EXPIRED + 409 RESERVATION_EXPIRED_DURING_VERIFICATION
		var clockC = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var storeC = new InMemoryReservationStore();
		storeC.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catC = new StubCatalogClient();
		catC.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catC.failOnSecondLookupWith503(true);
		var resSvcC = new ReserveOrderStock(storeC, catC, new ObjectMapper(), clockC);
		UUID opC = UUID.randomUUID();
		assertThrows(InventoryException.class, () -> resSvcC.execute(
				new ReserveCommand(TENANT, ORDER_1, opC, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("4"), "chai", 0, bd("10000"), 1L)))));
		catC.failOnSecondLookupWith503(false);
		clockC.set(Instant.parse("2026-12-16T09:11:00Z")); // past 09:10 expiry
		InventoryException expDuringVerify = assertThrows(InventoryException.class, () -> resSvcC.execute(
				new ReserveCommand(TENANT, ORDER_1, opC, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("4"), "chai", 0, bd("10000"), 1L)))));
		assertEquals("RESERVATION_EXPIRED_DURING_VERIFICATION", expDuringVerify.code());
		assertEquals(ReservationStatus.EXPIRED, storeC.lastReservation().orElseThrow().status);
		assertEquals(0, bd("0").compareTo(storeC.reservedOf(PROD_1)));

		// (d) Concurrent retry and stale compensation only subtract R ONCE (never negative!)
		var clockD = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var storeD = new InMemoryReservationStore();
		storeD.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catD = new StubCatalogClient();
		catD.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catD.failOnSecondLookupWith503(true);
		var resSvcD = new ReserveOrderStock(storeD, catD, new ObjectMapper(), clockD);
		UUID opD = UUID.randomUUID();
		assertThrows(InventoryException.class, () -> resSvcD.execute(
				new ReserveCommand(TENANT, ORDER_1, opD, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("4"), "chai", 0, bd("10000"), 1L)))));
		catD.failOnSecondLookupWith503(false);
		catD.put(PROD_1, "chai", 0, "15000", "ACTIVE", 2L);
		var pendingD = storeD.lastReservation().orElseThrow();
		CountDownLatch barrier = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		Future<?> f1 = pool.submit(() -> {
			try {
				barrier.await();
				resSvcD.execute(new ReserveCommand(TENANT, ORDER_1, opD, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("4"), "chai", 0, bd("10000"), 1L))));
			} catch (Exception ignored) {
			}
		});
		Future<?> f2 = pool.submit(() -> {
			try {
				barrier.await();
				storeD.releaseStalePendingPostCheck(TENANT, pendingD.reservationId, opD, clockD.instant().plusSeconds(40), "stale");
			} catch (Exception ignored) {
			}
		});
		barrier.countDown();
		f1.get(5, TimeUnit.SECONDS);
		f2.get(5, TimeUnit.SECONDS);
		pool.shutdown();
		assertEquals(0, bd("0").compareTo(storeD.reservedOf(PROD_1)));
	}

	@Test
	void treatsPostFinalReadPriceChangeAsAfterLockAndReplaysSucceededWithoutRepricing() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);

		var service = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		UUID op1 = UUID.randomUUID();
		ReservationResult first = service.execute(
				new ReserveCommand(TENANT, ORDER_1, op1, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L))));
		assertEquals(Instant.parse("2026-12-16T09:10:00Z"), first.expiresAt());
		int callsAfterLock = catalog.lookupCalls.get();

		// Price/status change AFTER final read does NOT affect locked reservation
		clock.set(Instant.parse("2026-12-16T09:08:00Z"));
		catalog.put(PROD_1, "chai", 0, "15000", "DISCONTINUED", 2L);

		ReservationResult replay = service.execute(
				new ReserveCommand(TENANT, ORDER_1, op1, "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L))));
		assertEquals(first.reservationId(), replay.reservationId());
		assertEquals(first.expiresAt(), replay.expiresAt());
		assertEquals(callsAfterLock, catalog.lookupCalls.get(), "Replay MUST NOT call ProductCatalogClient again");

		// Different operationId on same active order -> 409 ACTIVE_RESERVATION_EXISTS
		InventoryException dupOrder = assertThrows(InventoryException.class, () -> service.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("1"), "chai", 0, bd("15000"), 2L)))));
		assertEquals("ACTIVE_RESERVATION_EXISTS", dupOrder.code());
	}

	@Test
	void releasesIdempotentlyOnlyWhenPaymentClosedAndBlocksCommittedOrMismatchedOrder() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);

		var reserveService = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		var releaseService = new ReleaseOrderReservation(store, new ObjectMapper(), clock);
		var issueService = new IssueOrderStock(store);

		ReservationResult res = reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L))));

		// paymentClosedVerified=false -> 409 PAYMENT_NOT_CLOSED
		InventoryException notClosed = assertThrows(InventoryException.class, () -> releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res.reservationId(), ORDER_1, "rel-1",
						"order-service", false, ReleaseReasonCode.CANNOT_PAY, "Không thanh toán", UUID.randomUUID())));
		assertEquals(HttpStatus.CONFLICT, notClosed.status());
		assertEquals(0, bd("3").compareTo(store.reservedOf(PROD_1)));

		// Blank reason -> 400
		InventoryException blankReason = assertThrows(InventoryException.class, () -> releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res.reservationId(), ORDER_1, "rel-1",
						"order-service", true, ReleaseReasonCode.CANNOT_PAY, "   ", UUID.randomUUID())));
		assertEquals(HttpStatus.BAD_REQUEST, blankReason.status());

		// Mismatched orderId -> 404/409
		assertThrows(InventoryException.class, () -> releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res.reservationId(), UUID.randomUUID(), "rel-bad-order",
						"order-service", true, ReleaseReasonCode.CANNOT_PAY, "Khác đơn", UUID.randomUUID())));

		// Valid release -> RELEASED, R -= 3, idempotent replay doesn't decrement R again
		ReleaseResult rel1 = releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res.reservationId(), ORDER_1, "rel-ok-1",
						"order-service", true, ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "Khách đổi ý", UUID.randomUUID()));
		assertEquals(ReservationStatus.RELEASED, rel1.status());
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));

		ReleaseResult relReplay = releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res.reservationId(), ORDER_1, "rel-ok-1",
						"order-service", true, ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "Khách đổi ý", UUID.randomUUID()));
		assertEquals(ReservationStatus.RELEASED, relReplay.status());
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));

		// Committed reservation rejects release with 409 RESERVATION_ALREADY_COMMITTED
		UUID order2 = UUID.randomUUID();
		ReservationResult res2 = reserveService.execute(
				new ReserveCommand(TENANT, order2, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_2, PROD_1, bd("2"), "chai", 0, bd("10000"), 1L))));
		issueService.execute(new IssueOrderStock.IssueOrderCommand(
				TENANT, res2.reservationId(), order2, UUID.randomUUID(), "order-service",
				UUID.randomUUID(), clock.instant(), List.of(new IssueLineInput(ITEM_2, PROD_1, bd("2")))));

		InventoryException alreadyCommitted = assertThrows(InventoryException.class, () -> releaseService.execute(
				new ReleaseOrderReservation.ReleaseOrderCommand(TENANT, res2.reservationId(), order2, "rel-after-issue",
						"order-service", true, ReleaseReasonCode.CASHIER_MISTAKE, "Nhầm", UUID.randomUUID())));
		assertEquals("RESERVATION_ALREADY_COMMITTED", alreadyCommitted.code());
	}

	@Test
	void commitsSalesStockEvenAfterExpiryWhileActiveAndPersistsMismatchWithoutRollback() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);
		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);

		var reserveService = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		var issueService = new IssueOrderStock(store);

		ReservationResult res = reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("3"), "chai", 0, bd("10000"), 1L))));

		// Missing payment proof -> 400
		assertThrows(InventoryException.class, () -> issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, UUID.randomUUID(),
						"order-service", null, clock.instant(), List.of(new IssueLineInput(ITEM_1, PROD_1, bd("3"))))));

		// Line mismatch -> stores requires_reconciliation + reconciliation record (F13) AND throws 409
		InventoryException mismatchEx = assertThrows(InventoryException.class, () -> issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_1, PROD_1, bd("9"))))));
		assertEquals("RESERVATION_LINE_MISMATCH", mismatchEx.code());
		assertTrue(store.lastReservation().orElseThrow().requiresReconciliation);
		assertEquals(0, bd("10").compareTo(store.onHandOf(PROD_1)));
		assertEquals(0, bd("3").compareTo(store.reservedOf(PROD_1)));

		// Valid issue AFTER 09:10 expiry while still ACTIVE (09:12) -> S=7, R=0, A=7
		clock.set(Instant.parse("2026-12-16T09:12:00Z"));
		UUID issueOpId = UUID.randomUUID();
		IssueResult committed = issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, issueOpId,
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_1, PROD_1, bd("3")))));
		assertEquals(res.reservationId(), committed.reservationId());
		assertEquals(1, committed.orderItemToSaleTxId().size());
		assertEquals(0, bd("7").compareTo(store.onHandOf(PROD_1)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));

		// Retry with same operationId -> returns exact same transaction IDs
		IssueResult replay = issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, issueOpId,
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_1, PROD_1, bd("3")))));
		assertEquals(committed.orderItemToSaleTxId(), replay.orderItemToSaleTxId());
	}

	@Test
	void d12_01And08_rejectsDuplicateOrWrongProductOnIssueAllowsReorderedAndSeparatesMalformedReserve() {
		var clock = new MutableClock(Instant.parse("2026-12-16T09:00:00Z"));
		var store = new InMemoryReservationStore();
		store.seedBalance(PROD_1, bd("10"), bd("0"), false);
		store.seedBalance(PROD_2, bd("10"), bd("0"), false);
		var catalog = new StubCatalogClient();
		catalog.put(PROD_1, "chai", 0, "10000", "ACTIVE", 1L);
		catalog.put(PROD_2, "chai", 0, "15000", "ACTIVE", 1L);

		var reserveService = new ReserveOrderStock(store, catalog, new ObjectMapper(), clock);
		var issueService = new IssueOrderStock(store);

		// Malformed reserve (invalid quantityScale / duplicate product) -> 400 BAD_REQUEST
		InventoryException badScale = assertThrows(InventoryException.class, () -> reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("2"), "chai", 2, bd("10000"), 1L)))));
		assertEquals(HttpStatus.BAD_REQUEST, badScale.status());

		ReservationResult res = reserveService.execute(
				new ReserveCommand(TENANT, ORDER_1, UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(ITEM_1, PROD_1, bd("2"), "chai", 0, bd("10000"), 1L),
						new ReserveLine(ITEM_2, PROD_2, bd("3"), "chai", 0, bd("15000"), 1L))));

		// Duplicate product [A, A] on issue -> rejected as RESERVATION_LINE_MISMATCH without touching S or R
		InventoryException dupProdEx = assertThrows(InventoryException.class, () -> issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_1, PROD_1, bd("2")),
								new IssueLineInput(ITEM_2, PROD_1, bd("3"))))));
		assertEquals("RESERVATION_LINE_MISMATCH", dupProdEx.code());
		assertEquals(0, bd("10").compareTo(store.onHandOf(PROD_1)));
		assertEquals(0, bd("2").compareTo(store.reservedOf(PROD_1)));
		assertEquals(0, bd("3").compareTo(store.reservedOf(PROD_2)));

		// Reordered [B, A] with exact items -> commits SALE_OUT once for each item
		IssueResult reorderedOk = issueService.execute(
				new IssueOrderStock.IssueOrderCommand(TENANT, res.reservationId(), ORDER_1, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), clock.instant(),
						List.of(new IssueLineInput(ITEM_2, PROD_2, bd("3")),
								new IssueLineInput(ITEM_1, PROD_1, bd("2")))));
		assertEquals(2, reorderedOk.orderItemToSaleTxId().size());
		assertEquals(0, bd("8").compareTo(store.onHandOf(PROD_1)));
		assertEquals(0, bd("7").compareTo(store.onHandOf(PROD_2)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_1)));
		assertEquals(0, bd("0").compareTo(store.reservedOf(PROD_2)));
	}

	private static BigDecimal bd(String v) {
		return new BigDecimal(v);
	}

	static final class MutableClock extends Clock {
		private final AtomicReference<Instant> now;

		MutableClock(Instant initial) {
			this.now = new AtomicReference<>(initial);
		}

		void set(Instant next) {
			now.set(next);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}

	static final class StubCatalogClient implements ProductCatalogClient {
		final Map<UUID, ProductSummary> products = new ConcurrentHashMap<>();
		final AtomicInteger lookupCalls = new AtomicInteger();
		final AtomicInteger callCount = new AtomicInteger();
		volatile Runnable secondLookupHook;
		volatile boolean failSecond503;

		void put(UUID id, String unit, int scale, String price, String status, long version) {
			products.put(id, new ProductSummary(id, "SKU", null, "Prod", unit, scale, new BigDecimal(price), "VND", status, version));
		}

		void onSecondLookup(Runnable r) {
			this.secondLookupHook = r;
		}

		void failOnSecondLookupWith503(boolean flag) {
			this.failSecond503 = flag;
		}

		@Override
		public Optional<ProductSummary> getById(UUID tenantId, UUID productId) {
			return Optional.ofNullable(products.get(productId));
		}

		@Override
		public Map<UUID, ProductSummary> findByIds(UUID tenantId, Collection<UUID> productIds) {
			lookupCalls.incrementAndGet();
			int c = callCount.incrementAndGet();
			if (c >= 2) {
				if (failSecond503) {
					throw InventoryException.serviceUnavailable("PRODUCT_SERVICE_UNAVAILABLE", "Product down");
				}
				if (secondLookupHook != null) {
					secondLookupHook.run();
				}
			}
			Map<UUID, ProductSummary> out = new LinkedHashMap<>();
			for (UUID pid : productIds) {
				if (products.containsKey(pid)) {
					out.put(pid, products.get(pid));
				}
			}
			return out;
		}

		@Override
		public Optional<ProductSummary> findByBarcode(UUID tenantId, String barcode, boolean includeDiscontinued) {
			return Optional.empty();
		}

		@Override
		public List<ProductSummary> searchForInventory(UUID tenantId, String query, boolean includeDiscontinued, int limit) {
			return List.of();
		}
	}

	static final class InMemoryReservationStore implements ReservationStore {
		static class Bal {
			BigDecimal s;
			BigDecimal r;
			boolean counting;

			Bal(BigDecimal s, BigDecimal r, boolean counting) {
				this.s = s;
				this.r = r;
				this.counting = counting;
			}
		}

		static class ResRow {
			UUID reservationId;
			UUID orderId;
			UUID reserveOpId;
			UUID issueOpId;
			ReservationStatus status;
			PriceVerificationStatus priceVerificationStatus;
			ReleaseReasonCode releaseReasonCode;
			boolean requiresReconciliation;
			Instant expiresAt;
			Instant createdAt;
			Instant releasedAt;
			Instant committedAt;
			List<ExpectedPriceItem> expectedPrices;
			List<ReservationItemView> items;
		}

		final Map<UUID, Bal> balances = new ConcurrentHashMap<>();
		final Map<UUID, ResRow> reservations = new LinkedHashMap<>();
		final Map<UUID, String> opStatus = new ConcurrentHashMap<>();
		final Map<UUID, ReservationResult> succeededReserves = new ConcurrentHashMap<>();
		final Map<UUID, RuntimeException> failedReserves = new ConcurrentHashMap<>();
		final Map<String, ReleaseResult> releases = new ConcurrentHashMap<>();
		final Map<UUID, IssueResult> issues = new ConcurrentHashMap<>();

		void seedBalance(UUID productId, BigDecimal s, BigDecimal r, boolean counting) {
			balances.put(productId, new Bal(s, r, counting));
		}

		BigDecimal onHandOf(UUID productId) {
			return balances.get(productId).s;
		}

		BigDecimal reservedOf(UUID productId) {
			return balances.get(productId).r;
		}

		String operationStatus(UUID opId) {
			return opStatus.get(opId);
		}

		Optional<ResRow> lastReservation() {
			return reservations.values().stream().reduce((a, b) -> b);
		}

		@Override
		public synchronized ReserveOperationCheck beginOrReplayReserve(UUID tenantId, UUID orderId, UUID operationId, String requestHash, String callerService) {
			if (succeededReserves.containsKey(operationId)) {
				return new ReserveOperationCheck.AlreadySucceeded(succeededReserves.get(operationId));
			}
			if (failedReserves.containsKey(operationId)) {
				throw failedReserves.get(operationId);
			}
			if ("PROCESSING".equals(opStatus.get(operationId))) {
				ResRow row = reservations.values().stream()
						.filter(r -> operationId.equals(r.reserveOpId))
						.findFirst().orElse(null);
				if (row != null && row.status == ReservationStatus.ACTIVE
						&& row.priceVerificationStatus == PriceVerificationStatus.PENDING_POST_CHECK) {
					return new ReserveOperationCheck.ResumePostCheck(
							row.reservationId, row.orderId, row.expiresAt, row.expectedPrices);
				}
			}
			return new ReserveOperationCheck.Fresh();
		}

		@Override
		public synchronized PendingPostCheckRecord holdStockPendingPostCheck(ReserveHoldCommand cmd) {
			boolean activeOrderExists = reservations.values().stream()
					.anyMatch(r -> r.orderId.equals(cmd.orderId()) && r.status == ReservationStatus.ACTIVE);
			if (activeOrderExists) {
				throw InventoryException.conflict("ACTIVE_RESERVATION_EXISTS", "Đơn đã có giữ chỗ ACTIVE.");
			}
			List<LineError> errs = new ArrayList<>();
			for (ReserveLineInput line : cmd.lines()) {
				if (line.preCheckError() != null) {
					errs.add(line.preCheckError());
					continue;
				}
				Bal b = balances.get(line.productId());
				if (b == null) {
					errs.add(new LineError(line.lineIndex(), line.productId(), "BALANCE_NOT_FOUND", "Chưa có tồn kho", BigDecimal.ZERO,
							line.orderItemId(), line.quantity(), null, null));
				} else if (b.counting) {
					errs.add(new LineError(line.lineIndex(), line.productId(), "PRODUCT_COUNT_IN_PROGRESS", "Đang kiểm kê", b.s.subtract(b.r),
							line.orderItemId(), line.quantity(), null, null));
				} else if (b.s.subtract(b.r).compareTo(line.quantity()) < 0) {
					errs.add(new LineError(line.lineIndex(), line.productId(), "INSUFFICIENT_AVAILABLE", "Không đủ khả dụng", b.s.subtract(b.r),
							line.orderItemId(), line.quantity(), null, null));
				}
			}
			if (!errs.isEmpty()) {
				String primaryCode = errs.stream()
						.anyMatch(e -> "PRICE_CHANGED_BEFORE_RESERVE".equals(e.code()))
						? "PRICE_CHANGED_BEFORE_RESERVE"
						: "RESERVATION_REJECTED";
				throw InventoryException.conflictLines(primaryCode, "Không thể giữ hàng.", errs);
			}
			opStatus.put(cmd.operationId(), "PROCESSING");
			ResRow row = new ResRow();
			row.reservationId = UUID.randomUUID();
			row.orderId = cmd.orderId();
			row.reserveOpId = cmd.operationId();
			row.status = ReservationStatus.ACTIVE;
			row.priceVerificationStatus = PriceVerificationStatus.PENDING_POST_CHECK;
			row.expiresAt = cmd.expiresAt();
			row.createdAt = cmd.now();
			row.items = new ArrayList<>();
			row.expectedPrices = new ArrayList<>();
			for (ReserveLineInput line : cmd.lines()) {
				Bal b = balances.get(line.productId());
				b.r = b.r.add(line.quantity());
				row.items.add(new ReservationItemView(UUID.randomUUID(), line.orderItemId(), line.productId(), line.quantity()));
				row.expectedPrices.add(new ExpectedPriceItem(line.lineIndex(), line.orderItemId(), line.productId(),
						line.unitCode(), line.quantityScale(), line.expectedUnitPrice(), line.expectedProductVersion()));
			}
			reservations.put(row.reservationId, row);
			return new PendingPostCheckRecord(cmd.tenantId(), row.reservationId, row.orderId, cmd.operationId(),
					row.expiresAt, row.createdAt, row.expectedPrices);
		}

		@Override
		public synchronized FinalizeVerifyOutcome finalizeVerified(UUID tenantId, UUID reservationId, UUID operationId, Instant now) {
			ResRow row = reservations.get(reservationId);
			if (now != null && !now.isBefore(row.expiresAt)) {
				expireDuringPostCheck(tenantId, reservationId, operationId, now);
				return new FinalizeVerifyOutcome.ExpiredDuringVerification(reservationId, row.expiresAt);
			}
			row.priceVerificationStatus = PriceVerificationStatus.VERIFIED;
			opStatus.put(operationId, "SUCCEEDED");
			ReservationResult res = new ReservationResult(row.reservationId, row.orderId, row.status, row.priceVerificationStatus, row.expiresAt, row.items);
			succeededReserves.put(operationId, res);
			return new FinalizeVerifyOutcome.Verified(res);
		}

		@Override
		public synchronized void compensatePriceMismatch(UUID tenantId, UUID reservationId, UUID operationId, String errorCode, String errorMessage, Instant now, List<LineError> lineErrors) {
			ResRow row = reservations.get(reservationId);
			if (row.status == ReservationStatus.ACTIVE && row.priceVerificationStatus == PriceVerificationStatus.PENDING_POST_CHECK) {
				row.status = ReservationStatus.RELEASED;
				row.priceVerificationStatus = PriceVerificationStatus.PRICE_MISMATCH_RELEASED;
				row.releaseReasonCode = ReleaseReasonCode.PRICE_CHANGED_CONCURRENTLY;
				row.releasedAt = now;
				for (ReservationItemView item : row.items) {
					balances.get(item.productId()).r = balances.get(item.productId()).r.subtract(item.quantity());
				}
				opStatus.put(operationId, "FAILED");
				failedReserves.put(operationId, InventoryException.conflictLines(errorCode, errorMessage, lineErrors));
			}
		}

		@Override
		public synchronized void expireDuringPostCheck(UUID tenantId, UUID reservationId, UUID operationId, Instant now) {
			ResRow row = reservations.get(reservationId);
			if (row.status == ReservationStatus.ACTIVE && row.priceVerificationStatus == PriceVerificationStatus.PENDING_POST_CHECK) {
				row.status = ReservationStatus.EXPIRED;
				row.releaseReasonCode = ReleaseReasonCode.EXPIRED;
				row.releasedAt = now;
				for (ReservationItemView item : row.items) {
					balances.get(item.productId()).r = balances.get(item.productId()).r.subtract(item.quantity());
				}
				opStatus.put(operationId, "FAILED");
				failedReserves.put(operationId, InventoryException.conflict("RESERVATION_EXPIRED_DURING_VERIFICATION", "Hết hạn khi xác minh"));
			}
		}

		@Override
		public synchronized void releaseStalePendingPostCheck(UUID tenantId, UUID reservationId, UUID operationId, Instant now, String detail) {
			ResRow row = reservations.get(reservationId);
			if (row.status == ReservationStatus.ACTIVE && row.priceVerificationStatus == PriceVerificationStatus.PENDING_POST_CHECK) {
				row.status = ReservationStatus.RELEASED;
				row.releaseReasonCode = ReleaseReasonCode.SYSTEM_ERROR;
				row.releasedAt = now;
				for (ReservationItemView item : row.items) {
					balances.get(item.productId()).r = balances.get(item.productId()).r.subtract(item.quantity());
				}
				opStatus.put(operationId, "FAILED");
			}
		}

		@Override public List<PendingPostCheckRecord> findStalePendingPostChecks(Instant createdBefore, int limit) { return List.of(); }

		@Override
		public synchronized ReleaseResult release(ReleaseCommand cmd) {
			if (releases.containsKey(cmd.requestKey())) {
				return releases.get(cmd.requestKey());
			}
			ResRow row = reservations.get(cmd.reservationId());
			if (row == null || !row.orderId.equals(cmd.orderId())) {
				throw InventoryException.notFound("RESERVATION_NOT_FOUND", "Không thấy giữ chỗ");
			}
			if (row.status == ReservationStatus.COMMITTED) {
				throw InventoryException.conflict("RESERVATION_ALREADY_COMMITTED", "Đã xuất bán");
			}
			if (row.status == ReservationStatus.ACTIVE) {
				row.status = ReservationStatus.RELEASED;
				row.releaseReasonCode = cmd.reasonCode();
				row.releasedAt = cmd.now();
				for (ReservationItemView item : row.items) {
					balances.get(item.productId()).r = balances.get(item.productId()).r.subtract(item.quantity());
				}
			}
			ReleaseResult out = new ReleaseResult(row.reservationId, row.status, row.releasedAt);
			releases.put(cmd.requestKey(), out);
			return out;
		}

		@Override
		public synchronized IssueOutcome issue(IssueCommand cmd) {
			if (issues.containsKey(cmd.operationId())) {
				return new IssueOutcome.Committed(issues.get(cmd.operationId()));
			}
			ResRow row = reservations.get(cmd.reservationId());
			if (row == null || !row.orderId.equals(cmd.orderId())) {
				throw InventoryException.notFound("RESERVATION_NOT_FOUND", "Không thấy giữ chỗ");
			}
			if (row.priceVerificationStatus == PriceVerificationStatus.PENDING_POST_CHECK) {
				throw InventoryException.conflict("RESERVATION_NOT_VERIFIED", "Chưa xác minh xong");
			}
			if (row.status != ReservationStatus.ACTIVE) {
				throw InventoryException.conflict("RESERVATION_NOT_ACTIVE", "Không còn ACTIVE");
			}
			boolean mismatch = row.items.size() != cmd.items().size();
			if (!mismatch) {
				Set<UUID> seenOrderItems = new HashSet<>();
				Set<UUID> seenProducts = new HashSet<>();
				for (IssueLineInput li : cmd.items()) {
					if (!seenOrderItems.add(li.orderItemId()) || !seenProducts.add(li.productId())) {
						mismatch = true;
						break;
					}
					boolean ok = row.items.stream().anyMatch(i ->
							i.orderItemId().equals(li.orderItemId())
									&& i.productId().equals(li.productId())
									&& i.quantity().compareTo(li.quantity()) == 0);
					if (!ok) {
						mismatch = true;
						break;
					}
				}
			}
			if (mismatch) {
				row.requiresReconciliation = true;
				return new IssueOutcome.MismatchRecorded(UUID.randomUUID(), row.reservationId, "Dòng xuất bán không khớp giữ chỗ.");
			}
			row.status = ReservationStatus.COMMITTED;
			row.issueOpId = cmd.operationId();
			row.committedAt = cmd.now();
			Map<UUID, UUID> txMap = new LinkedHashMap<>();
			for (ReservationItemView item : row.items) {
				Bal b = balances.get(item.productId());
				b.s = b.s.subtract(item.quantity());
				b.r = b.r.subtract(item.quantity());
				txMap.put(item.orderItemId(), UUID.randomUUID());
			}
			IssueResult result = new IssueResult(cmd.operationId(), row.reservationId, cmd.now(), txMap);
			issues.put(cmd.operationId(), result);
			return new IssueOutcome.Committed(result);
		}

		@Override public List<DueReservationRecord> findDueForReconciliation(Instant now, int limit) { return List.of(); }
		@Override public void expireFromReconciliation(UUID t, UUID r, Instant n, String tt, UUID req, String d) {}
		@Override public void recordReconciliationUnknown(UUID t, UUID r, String tt, UUID req, Instant n, Instant nxt, String d, boolean a) {}
		@Override public void recordReconciliationPaidConfirmed(UUID t, UUID r, String tt, UUID req, Instant n, String d) {}
		@Override public RecheckStartOutcome beginOrReplayRecheck(UUID t, UUID r, UUID a, String k, String h) { return null; }
		@Override public RecheckResult finalizeRecheckOutcome(UUID t, UUID r, UUID a, String k, VerificationOutcome o, Instant n, String d) { return null; }
		@Override public UUID recordLatePaymentAfterRelease(LatePaymentCommand c, Instant n) { return null; }
		@Override public Optional<OrderReservationLookupView> findByOrderId(UUID t, UUID o) { return Optional.empty(); }
		@Override public ProductReservationsView findActiveProductReservations(UUID t, UUID p, Instant n) { return null; }
		@Override public ReservationHistoryPage findReservationHistory(UUID t, Instant f, Instant to, UUID p, UUID o, String a, int pg, int sz) { return null; }
		@Override public ReconciliationQueuePage findReconciliations(UUID t, int pg, int sz) { return null; }
	}
}
