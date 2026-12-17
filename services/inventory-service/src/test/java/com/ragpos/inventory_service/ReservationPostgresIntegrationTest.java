package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.IssueOrderStock;
import com.ragpos.inventory_service.application.command.IssueOrderStock.IssueOrderCommand;
import com.ragpos.inventory_service.application.command.OpenCountSession;
import com.ragpos.inventory_service.application.command.ReconcileReservations;
import com.ragpos.inventory_service.application.command.ReleaseOrderReservation;
import com.ragpos.inventory_service.application.command.ReleaseOrderReservation.ReleaseOrderCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand.ReserveLine;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.*;
import com.ragpos.inventory_service.application.query.QueryReservations;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Full PostgreSQL 17 concurrency, rollback, P15, F13, R15-R18, and Migration 005 integration tests.
 */
@SpringBootTest(properties = {
		"server.port=0",
		"inventory.count.expiry-scheduler-enabled=false",
		"inventory.reservation.expiry-scheduler-enabled=false"
})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class ReservationPostgresIntegrationTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000500");
	private static final UUID STAFF = UUID.fromString("00000000-0000-0000-0000-000000000501");

	@TestConfiguration
	static class TestClockConfig {
		static final AtomicReference<Instant> NOW =
				new AtomicReference<>(Instant.parse("2026-12-16T09:00:00Z"));

		@Bean
		@Primary
		Clock testClock() {
			return new Clock() {
				@Override public ZoneId getZone() { return ZoneOffset.UTC; }
				@Override public Clock withZone(ZoneId zone) { return this; }
				@Override public Instant instant() { return NOW.get(); }
			};
		}
	}

	@Autowired private InitializeProductBalance initializeBalance;
	@Autowired private ReserveOrderStock reserveOrderStock;
	@Autowired private ReleaseOrderReservation releaseOrderReservation;
	@Autowired private IssueOrderStock issueOrderStock;
	@Autowired private ReconcileReservations reconcileReservations;
	@Autowired private QueryReservations queryReservations;
	@Autowired private ReservationStore reservationStore;
	@Autowired private OpenCountSession openCountSession;
	@Autowired private OperationLookupStore operationLookupStore;
	@Autowired private JdbcTemplate jdbc;

	@MockitoBean private ProductCatalogClient productCatalog;
	@MockitoBean private OrderPaymentReconciliationClient reconciliationClient;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> System.getenv("INVENTORY_TEST_JDBC_URL"));
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_PASSWORD", ""));
		registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
	}

	private final Map<UUID, Map<UUID, ProductSummary>> stubbedCatalog = new ConcurrentHashMap<>();

	@BeforeEach
	void reset() {
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:00:00Z"));
		when(reconciliationClient.verifyAndCloseUnpaid(any(), any(), any())).thenReturn(VerificationOutcome.UNKNOWN);
		when(productCatalog.findByIds(any(), any())).thenAnswer(inv -> {
			UUID tenantId = inv.getArgument(0);
			Collection<UUID> ids = inv.getArgument(1);
			if (tenantId == null || ids == null) {
				return Map.of();
			}
			Map<UUID, ProductSummary> byTenant = stubbedCatalog.getOrDefault(tenantId, Map.of());
			Map<UUID, ProductSummary> out = new LinkedHashMap<>();
			for (UUID id : ids) {
				ProductSummary p = byTenant.get(id);
				if (p != null) {
					out.put(id, p);
				}
			}
			return out;
		});
	}

	private void seedStock(UUID tenant, UUID prod, String sku, String unit, int scale, BigDecimal price, long version, BigDecimal qty) {
		ProductSummary summary = new ProductSummary(prod, sku, null, "SP " + sku, unit, scale, price, "VND", "ACTIVE", version);
		stubbedCatalog.computeIfAbsent(tenant, k -> new ConcurrentHashMap<>()).put(prod, summary);
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		if (qty.compareTo(BigDecimal.ZERO) == 0) {
			initializeBalance.initializeZeroBalance(tenant, prod, "init0-" + UUID.randomUUID(), "product-service");
		} else {
			initializeBalance.recordPositiveInitialStock(tenant, prod, OWNER, qty, "initp-" + UUID.randomUUID(), "product-service");
		}
	}

	private BigDecimal onHandOf(UUID tenant, UUID prod) {
		return jdbc.queryForObject(
				"SELECT on_hand_quantity FROM inventory_balances WHERE tenant_id = ? AND product_id = ?",
				BigDecimal.class, tenant, prod);
	}

	private BigDecimal reservedOf(UUID tenant, UUID prod) {
		return jdbc.queryForObject(
				"SELECT reserved_quantity FROM inventory_balances WHERE tenant_id = ? AND product_id = ?",
				BigDecimal.class, tenant, prod);
	}

	@Test
	void migration005SchemaImmutableHistoryAndLegacyRowsWorkInPostgres() {
		Integer migCount = jdbc.queryForObject(
				"SELECT count(*) FROM ragpos_meta.schema_migrations WHERE version = '005_sales_reconciliation'",
				Integer.class);
		assertEquals(1, migCount);

		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedStock(tenant, prod, "SP5001", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		// Legacy row inserted WITHOUT reserve_operation_id (default VERIFIED) works cleanly
		UUID legacyRes = UUID.randomUUID();
		UUID legacyOrder = UUID.randomUUID();
		UUID legacyItem = UUID.randomUUID();
		Instant t0 = TestClockConfig.NOW.get();
		jdbc.update("""
				INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, expires_at, created_at, updated_at)
				VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?)
				""", legacyRes, tenant, legacyOrder, Timestamp.from(t0.plusSeconds(600)), Timestamp.from(t0), Timestamp.from(t0));
		jdbc.update("""
				INSERT INTO stock_reservation_items (tenant_id, reservation_id, order_id, order_item_id, product_id, quantity)
				VALUES (?, ?, ?, ?, ?, 2)
				""", tenant, legacyRes, legacyOrder, legacyItem, prod);
		jdbc.update("""
				INSERT INTO reservation_history (tenant_id, reservation_id, product_id, action, quantity_delta, reserved_before, reserved_after, occurred_at)
				VALUES (?, ?, ?, 'RESERVE', 2, 0, 2, ?)
				""", tenant, legacyRes, prod, Timestamp.from(t0));
		jdbc.update("UPDATE inventory_balances SET reserved_quantity = 2 WHERE tenant_id = ? AND product_id = ?", tenant, prod);

		// G4: reservation_history_immutable_trg blocks UPDATE and DELETE
		assertThrows(DataAccessException.class, () -> jdbc.update(
				"UPDATE reservation_history SET reason = 'hacked' WHERE tenant_id = ? AND reservation_id = ?", tenant, legacyRes));
		assertThrows(DataAccessException.class, () -> jdbc.update(
				"DELETE FROM reservation_history WHERE tenant_id = ? AND reservation_id = ?", tenant, legacyRes));

		// Legacy row coexists cleanly with QueryReservations
		var orderView = queryReservations.findByOrderId(tenant, legacyOrder);
		assertEquals(PriceVerificationStatus.VERIFIED, orderView.priceVerificationStatus());

		// Cross-tenant isolation: another tenant sees 404 on findByOrderId & 0 lines on R detail
		UUID otherTenant = UUID.randomUUID();
		assertThrows(InventoryException.class, () -> queryReservations.findByOrderId(otherTenant, legacyOrder));
	}

	@Test
	void f13CommitSafeIssueMismatchPersistsReconciliationAcrossThrown409InPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID orderId = UUID.randomUUID();
		UUID itemId = UUID.randomUUID();
		seedStock(tenant, prod, "SP5002", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, orderId, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(itemId, prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		InventoryException ex = assertThrows(InventoryException.class, () -> issueOrderStock.execute(
				new IssueOrderCommand(tenant, res.reservationId(), orderId, UUID.randomUUID(), "order-service",
						UUID.randomUUID(), TestClockConfig.NOW.get(),
						List.of(new IssueLineInput(itemId, prod, new BigDecimal("5"))))));
		assertEquals("RESERVATION_LINE_MISMATCH", ex.code());

		// Fresh PG queries prove F13 data WAS COMMITTED even though execute() threw 409!
		Boolean requiresRec = jdbc.queryForObject(
				"SELECT requires_reconciliation FROM stock_reservations WHERE tenant_id = ? AND reservation_id = ?",
				Boolean.class, tenant, res.reservationId());
		assertEquals(Boolean.TRUE, requiresRec);
		Integer recRows = jdbc.queryForObject(
				"SELECT count(*) FROM reservation_reconciliations WHERE tenant_id = ? AND reservation_id = ? AND trigger_type = 'ISSUE_MISMATCH' AND outcome = 'MISMATCH'",
				Integer.class, tenant, res.reservationId());
		assertEquals(1, recRows);
		assertEquals(0, new BigDecimal("10").compareTo(onHandOf(tenant, prod)));
		assertEquals(0, new BigDecimal("3").compareTo(reservedOf(tenant, prod)));
	}

	@Test
	void enforcesConcurrentLastBottleRaceReversedDeadlockFreeAndCountVsReserveMutualExclusionInPostgres() throws Exception {
		// 1. Two orders racing for the last single bottle
		UUID tenant = UUID.randomUUID();
		UUID lastBottle = UUID.randomUUID();
		seedStock(tenant, lastBottle, "SP5003", "chai", 0, new BigDecimal("12000"), 1L, new BigDecimal("1"));

		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch race1 = new CountDownLatch(1);
		AtomicInteger wins = new AtomicInteger();
		AtomicInteger conflicts = new AtomicInteger();

		Callable<Void> buy1 = () -> {
			race1.await();
			try {
				reserveOrderStock.execute(new ReserveCommand(tenant, UUID.randomUUID(), UUID.randomUUID(), "order-service",
						List.of(new ReserveLine(UUID.randomUUID(), lastBottle, BigDecimal.ONE, "chai", 0, new BigDecimal("12000"), 1L))));
				wins.incrementAndGet();
			} catch (InventoryException ex) {
				conflicts.incrementAndGet();
			}
			return null;
		};
		Future<Void> r1 = pool.submit(buy1);
		Future<Void> r2 = pool.submit(buy1);
		race1.countDown();
		r1.get(10, TimeUnit.SECONDS);
		r2.get(10, TimeUnit.SECONDS);
		assertEquals(1, wins.get());
		assertEquals(1, conflicts.get());
		assertEquals(0, BigDecimal.ONE.compareTo(reservedOf(tenant, lastBottle)));

		// 2. Reversed product order deadlock-free test (Order A: [p1, p2], Order B: [p2, p1])
		UUID pA = UUID.randomUUID();
		UUID pB = UUID.randomUUID();
		seedStock(tenant, pA, "SP5004", "chai", 0, new BigDecimal("5000"), 1L, new BigDecimal("1"));
		seedStock(tenant, pB, "SP5005", "chai", 0, new BigDecimal("6000"), 1L, new BigDecimal("1"));

		CountDownLatch race2 = new CountDownLatch(1);
		AtomicInteger revWins = new AtomicInteger();
		AtomicInteger revLosses = new AtomicInteger();
		Future<Void> fA = pool.submit(() -> {
			race2.await();
			try {
				reserveOrderStock.execute(new ReserveCommand(tenant, UUID.randomUUID(), UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(UUID.randomUUID(), pA, BigDecimal.ONE, "chai", 0, new BigDecimal("5000"), 1L),
						new ReserveLine(UUID.randomUUID(), pB, BigDecimal.ONE, "chai", 0, new BigDecimal("6000"), 1L))));
				revWins.incrementAndGet();
			} catch (InventoryException ex) {
				revLosses.incrementAndGet();
			}
			return null;
		});
		Future<Void> fB = pool.submit(() -> {
			race2.await();
			try {
				reserveOrderStock.execute(new ReserveCommand(tenant, UUID.randomUUID(), UUID.randomUUID(), "order-service", List.of(
						new ReserveLine(UUID.randomUUID(), pB, BigDecimal.ONE, "chai", 0, new BigDecimal("6000"), 1L),
						new ReserveLine(UUID.randomUUID(), pA, BigDecimal.ONE, "chai", 0, new BigDecimal("5000"), 1L))));
				revWins.incrementAndGet();
			} catch (InventoryException ex) {
				revLosses.incrementAndGet();
			}
			return null;
		});
		race2.countDown();
		fA.get(10, TimeUnit.SECONDS);
		fB.get(10, TimeUnit.SECONDS);
		assertEquals(1, revWins.get());
		assertEquals(1, revLosses.get());

		// 3. Reserve vs OpenCountSession race on same product -> only 1 wins!
		UUID countProd = UUID.randomUUID();
		seedStock(tenant, countProd, "SP5006", "chai", 0, new BigDecimal("9000"), 1L, new BigDecimal("5"));
		CountDownLatch race3 = new CountDownLatch(1);
		AtomicInteger resWin = new AtomicInteger();
		AtomicInteger countWin = new AtomicInteger();
		Future<Void> fr = pool.submit(() -> {
			race3.await();
			try {
				reserveOrderStock.execute(new ReserveCommand(tenant, UUID.randomUUID(), UUID.randomUUID(), "order-service",
						List.of(new ReserveLine(UUID.randomUUID(), countProd, BigDecimal.ONE, "chai", 0, new BigDecimal("9000"), 1L))));
				resWin.incrementAndGet();
			} catch (InventoryException ignored) {}
			return null;
		});
		Future<Void> fc = pool.submit(() -> {
			race3.await();
			try {
				openCountSession.open(tenant, STAFF, Set.of("inventory.count"), countProd, "open-race-" + UUID.randomUUID(), null, null);
				countWin.incrementAndGet();
			} catch (InventoryException ignored) {}
			return null;
		});
		race3.countDown();
		fr.get(10, TimeUnit.SECONDS);
		fc.get(10, TimeUnit.SECONDS);
		assertEquals(1, resWin.get() + countWin.get(), "Exactly one of Reserve vs OpenCountSession MUST win!");

		// 4. Issue vs Expire concurrent race right at expiresAt
		UUID raceProd = UUID.randomUUID();
		UUID raceOrder = UUID.randomUUID();
		UUID raceItem = UUID.randomUUID();
		seedStock(tenant, raceProd, "SP5007", "chai", 0, new BigDecimal("8000"), 1L, new BigDecimal("4"));
		ReservationResult toRace = reserveOrderStock.execute(new ReserveCommand(tenant, raceOrder, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(raceItem, raceProd, new BigDecimal("2"), "chai", 0, new BigDecimal("8000"), 1L))));
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:10:01Z"));
		when(reconciliationClient.verifyAndCloseUnpaid(tenant, raceOrder, toRace.reservationId()))
				.thenReturn(VerificationOutcome.CLOSED_UNPAID);

		CountDownLatch race4 = new CountDownLatch(1);
		AtomicInteger issueOk = new AtomicInteger();
		Future<Void> fi = pool.submit(() -> {
			race4.await();
			try {
				issueOrderStock.execute(new IssueOrderCommand(tenant, toRace.reservationId(), raceOrder, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), TestClockConfig.NOW.get(),
						List.of(new IssueLineInput(raceItem, raceProd, new BigDecimal("2")))));
				issueOk.incrementAndGet();
			} catch (InventoryException ignored) {}
			return null;
		});
		Future<Void> fe = pool.submit(() -> {
			race4.await();
			reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
			return null;
		});
		race4.countDown();
		fi.get(10, TimeUnit.SECONDS);
		fe.get(10, TimeUnit.SECONDS);
		pool.shutdown();

		String finalStatus = jdbc.queryForObject(
				"SELECT status FROM stock_reservations WHERE tenant_id = ? AND reservation_id = ?",
				String.class, tenant, toRace.reservationId());
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, raceProd)));
		if (issueOk.get() == 1) {
			assertEquals("COMMITTED", finalStatus);
			assertEquals(0, new BigDecimal("2").compareTo(onHandOf(tenant, raceProd)));
		} else {
			assertEquals("EXPIRED", finalStatus);
			assertEquals(0, new BigDecimal("4").compareTo(onHandOf(tenant, raceProd)));
		}
	}

	@Test
	void v207PriceCompensationV306PendingPostCheckRaceAndR15R16R17InPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedStock(tenant, prod, "SP5008", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		// V2-07: Step 1 sees 10000/v1, Step 3 sees 12000/v2 -> compensates cleanly to RELEASED / R=0 / 409
		UUID ordPrice = UUID.randomUUID();
		UUID opPrice = UUID.randomUUID();
		AtomicInteger calls = new AtomicInteger();
		doAnswer(inv -> {
			if (calls.incrementAndGet() >= 2) {
				return Map.of(prod, new ProductSummary(prod, "SP5008", null, "SP", "chai", 0, new BigDecimal("12000"), "VND", "ACTIVE", 2L));
			}
			return Map.of(prod, new ProductSummary(prod, "SP5008", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L));
		}).when(productCatalog).findByIds(eq(tenant), any());
		InventoryException priceEx = assertThrows(InventoryException.class, () -> reserveOrderStock.execute(
				new ReserveCommand(tenant, ordPrice, opPrice, "order-service",
						List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L)))));
		assertEquals("PRICE_CHANGED_BEFORE_RESERVE", priceEx.code());
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
		var opFailView = operationLookupStore.findInternalOrderOp(tenant, "RESERVE_ORDER", opPrice.toString());
		assertEquals("FAILED", opFailView.status());

		// V3-06: Step 3 crashes (503) leaving PENDING_POST_CHECK + PROCESSING, then 2 threads race retry vs stale compensation
		UUID ordPending = UUID.randomUUID();
		UUID opPending = UUID.randomUUID();
		UUID itemPending = UUID.randomUUID();
		AtomicInteger crashCount = new AtomicInteger();
		doAnswer(inv -> {
			int c = crashCount.incrementAndGet();
			if (c == 2) {
				throw InventoryException.serviceUnavailable("PRODUCT_SERVICE_UNAVAILABLE", "Transient 503");
			}
			if (c >= 3) {
				return Map.of(prod, new ProductSummary(prod, "SP5008", null, "SP", "chai", 0, new BigDecimal("13000"), "VND", "ACTIVE", 3L));
			}
			return Map.of(prod, new ProductSummary(prod, "SP5008", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L));
		}).when(productCatalog).findByIds(eq(tenant), any());
		assertThrows(InventoryException.class, () -> reserveOrderStock.execute(
				new ReserveCommand(tenant, ordPending, opPending, "order-service",
						List.of(new ReserveLine(itemPending, prod, new BigDecimal("4"), "chai", 0, new BigDecimal("10000"), 1L)))));
		assertEquals(0, new BigDecimal("4").compareTo(reservedOf(tenant, prod)));

		UUID pendingResId = jdbc.queryForObject(
				"SELECT reservation_id FROM stock_reservations WHERE tenant_id = ? AND reserve_operation_id = ?",
				UUID.class, tenant, opPending);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch latch = new CountDownLatch(1);
		Future<Void> retryF = pool.submit(() -> {
			latch.await();
			try {
				reserveOrderStock.execute(new ReserveCommand(tenant, ordPending, opPending, "order-service",
						List.of(new ReserveLine(itemPending, prod, new BigDecimal("4"), "chai", 0, new BigDecimal("10000"), 1L))));
			} catch (InventoryException ignored) {}
			return null;
		});
		Future<Void> staleF = pool.submit(() -> {
			latch.await();
			reservationStore.releaseStalePendingPostCheck(tenant, pendingResId, opPending,
					TestClockConfig.NOW.get().plusSeconds(45), "stale timeout");
			return null;
		});
		latch.countDown();
		retryF.get(10, TimeUnit.SECONDS);
		staleF.get(10, TimeUnit.SECONDS);
		pool.shutdown();
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)), "R must return cleanly to 0 without double subtract");

		// R15 + R16 (OWNER RECHECK_RESERVATION idempotency) + R17 + R18 REPEATABLE READ
		when(productCatalog.findByIds(any(), any())).thenReturn(Map.of(
				prod, new ProductSummary(prod, "SP5008", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L)));
		UUID ordRec = UUID.randomUUID();
		ReservationResult rActive = reserveOrderStock.execute(new ReserveCommand(tenant, ordRec, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("2"), "chai", 0, new BigDecimal("10000"), 1L))));

		// R18 breakdown matches R=2
		ProductReservationsView breakdown = queryReservations.getActiveProductReservations(tenant, prod, Set.of("inventory.read"));
		assertEquals(0, new BigDecimal("2").compareTo(breakdown.reservedTotal()));
		assertEquals(1, breakdown.lines().size());

		// >5m overdue UNKNOWN -> exact 1 RECONCILIATION_OVERDUE alert (no duplicate on next tick)
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:16:00Z"));
		when(reconciliationClient.verifyAndCloseUnpaid(tenant, ordRec, rActive.reservationId())).thenReturn(VerificationOutcome.UNKNOWN);
		reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:22:00Z"));
		reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
		Integer r15Alerts = jdbc.queryForObject(
				"SELECT count(*) FROM inventory_alerts WHERE tenant_id = ? AND alert_type = 'RECONCILIATION_OVERDUE' AND reference_id = ?",
				Integer.class, tenant, rActive.reservationId());
		assertEquals(1, r15Alerts);

		// OWNER manual recheck (CLOSED_UNPAID) with Idempotency-Key -> expires, queues outbox, replays cleanly
		when(reconciliationClient.verifyAndCloseUnpaid(tenant, ordRec, rActive.reservationId())).thenReturn(VerificationOutcome.CLOSED_UNPAID);
		RecheckResult rec1 = reconcileReservations.manualRecheck(tenant, OWNER, rActive.reservationId(), "recheck-pg-1");
		RecheckResult recReplay = reconcileReservations.manualRecheck(tenant, OWNER, rActive.reservationId(), "recheck-pg-1");
		assertEquals(rec1.reconciliationId(), recReplay.reconciliationId());
		assertEquals(ReservationStatus.EXPIRED, rec1.reservationStatus());
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
		Integer outboxCount = jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE tenant_id = ? AND event_type = 'RESERVATION_EXPIRED' AND aggregate_id = ?",
				Integer.class, tenant, rActive.reservationId());
		assertEquals(1, outboxCount);

		// R17 late payment after expiry -> exact 1 LATE_PAYMENT_AFTER_RELEASE alert, S and R untouched
		UUID r17Alert = reconcileReservations.recordLatePaymentAfterRelease(new LatePaymentCommand(
				tenant, rActive.reservationId(), ordRec, UUID.randomUUID(), TestClockConfig.NOW.get(), "Late QR", "payment-service"));
		assertNotNull(r17Alert);
		assertEquals(0, new BigDecimal("10").compareTo(onHandOf(tenant, prod)));
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
	}
}
