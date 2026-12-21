package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
	void resetMocks() {
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:00:00Z"));
		reset(reconciliationClient, productCatalog);
		when(reconciliationClient.verifyAndCloseUnpaid(any(), any(), any(), any())).thenReturn(VerificationOutcome.UNKNOWN);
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
	void p15RejectsStaleVersionEvenAtSamePriceAndAcceptsReconfirmedQuote() {
		UUID tenant = UUID.randomUUID(), prod = UUID.randomUUID(), order = UUID.randomUUID(), item = UUID.randomUUID();
		var price = new BigDecimal("12500");
		seedStock(tenant, prod, "P15", "chai", 0, price, 2L, BigDecimal.TEN);
		for (var line : List.of(
				new ReserveLine(item, prod, BigDecimal.ONE, "chai", 0, price, 1L),
				new ReserveLine(item, prod, BigDecimal.ONE, "chai", 0, new BigDecimal("12000"), null))) {
			var error = assertThrows(InventoryException.class, () -> reserveOrderStock.execute(new ReserveCommand(
					tenant, order, UUID.randomUUID(), "order-service", List.of(line))));
			assertEquals("PRICE_CHANGED_BEFORE_RESERVE", error.code());
			assertEquals(0, price.compareTo(error.lineErrors().getFirst().currentSellingPrice()));
			assertEquals(0, reservedOf(tenant, prod).signum());
		}
		var accepted = reserveOrderStock.execute(new ReserveCommand(tenant, order, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(item, prod, BigDecimal.ONE, "chai", 0, price, 2L))));
		assertEquals("VERIFIED", accepted.priceVerificationStatus().name());
		assertEquals(0, BigDecimal.ONE.compareTo(reservedOf(tenant, prod)));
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

		// D12-04 (Phuong an A): Active or new COMMITTED reservations CANNOT bypass P15 price_verification_status!
		UUID blockedActive = UUID.randomUUID();
		Instant t0 = TestClockConfig.NOW.get();
		assertThrows(DataAccessException.class, () -> jdbc.update("""
				INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, expires_at, created_at, updated_at)
				VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?)
				""", blockedActive, tenant, UUID.randomUUID(), Timestamp.from(t0.plusSeconds(600)), Timestamp.from(t0), Timestamp.from(t0)));
		assertThrows(DataAccessException.class, () -> jdbc.update("""
				INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, expires_at, created_at, updated_at)
				VALUES (?, ?, ?, 'COMMITTED', ?, ?, ?)
				""", UUID.randomUUID(), tenant, UUID.randomUUID(), Timestamp.from(t0.plusSeconds(600)), Timestamp.from(t0), Timestamp.from(t0)));

		// Legacy terminated RELEASED row with price_verification_status = NULL is preserved safely without fabricated VERIFIED
		UUID legacyRes = UUID.randomUUID();
		UUID legacyOrder = UUID.randomUUID();
		UUID legacyItem = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, price_verification_status, expires_at, released_at, created_at, updated_at)
				VALUES (?, ?, ?, 'RELEASED', NULL, ?, ?, ?, ?)
				""", legacyRes, tenant, legacyOrder, Timestamp.from(t0.plusSeconds(600)), Timestamp.from(t0.plusSeconds(60)), Timestamp.from(t0), Timestamp.from(t0));
		jdbc.update("""
				INSERT INTO stock_reservation_items (tenant_id, reservation_id, order_id, order_item_id, product_id, quantity)
				VALUES (?, ?, ?, ?, ?, 2)
				""", tenant, legacyRes, legacyOrder, legacyItem, prod);
		jdbc.update("""
				INSERT INTO reservation_history (tenant_id, reservation_id, product_id, action, quantity_delta, reserved_before, reserved_after, occurred_at)
				VALUES (?, ?, ?, 'RESERVE', 2, 0, 2, ?)
				""", tenant, legacyRes, prod, Timestamp.from(t0));

		// G4: reservation_history_immutable_trg blocks UPDATE and DELETE
		assertThrows(DataAccessException.class, () -> jdbc.update(
				"UPDATE reservation_history SET reason = 'hacked' WHERE tenant_id = ? AND reservation_id = ?", tenant, legacyRes));
		assertThrows(DataAccessException.class, () -> jdbc.update(
				"DELETE FROM reservation_history WHERE tenant_id = ? AND reservation_id = ?", tenant, legacyRes));

		// Legacy terminated row with NULL priceVerificationStatus loads cleanly via QueryReservations
		var orderView = queryReservations.findByOrderId(tenant, legacyOrder);
		assertNull(orderView.priceVerificationStatus());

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
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(raceOrder), eq(toRace.reservationId()), any()))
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
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ordRec), eq(rActive.reservationId()), any())).thenReturn(VerificationOutcome.UNKNOWN);
		reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:22:00Z"));
		reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
		Integer r15Alerts = jdbc.queryForObject(
				"SELECT count(*) FROM inventory_alerts WHERE tenant_id = ? AND alert_type = 'RECONCILIATION_OVERDUE' AND reference_id = ?",
				Integer.class, tenant, rActive.reservationId());
		assertEquals(1, r15Alerts);

		// OWNER manual recheck (CLOSED_UNPAID) with Idempotency-Key -> expires, queues outbox, replays cleanly
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ordRec), eq(rActive.reservationId()), any())).thenReturn(VerificationOutcome.CLOSED_UNPAID);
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
		var late = new LatePaymentCommand(tenant, rActive.reservationId(), ordRec, UUID.randomUUID(),
				TestClockConfig.NOW.get(), "Late QR", "payment-service");
		UUID r17Alert = reconcileReservations.recordLatePaymentAfterRelease(late);
		assertEquals(r17Alert, reconcileReservations.recordLatePaymentAfterRelease(late));
		assertEquals(1, jdbc.queryForObject("""
				SELECT count(*) FROM reservation_reconciliations
				WHERE tenant_id=? AND reservation_id=? AND trigger_type='LATE_PAYMENT'
				""", Integer.class, tenant, rActive.reservationId()));
		assertEquals(1, jdbc.queryForObject("""
				SELECT count(*) FROM outbox_events WHERE tenant_id=? AND aggregate_id=?
				  AND schema_version=1 AND event_type='RESERVATION_EXPIRED'
				  AND payload->>'tenantId'=tenant_id::text AND event_id IS NOT NULL
				""", Integer.class, tenant, rActive.reservationId()));
		assertNotNull(r17Alert);
		assertEquals(0, new BigDecimal("10").compareTo(onHandOf(tenant, prod)));
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
	}

	@Test
	void d12_01_issueMismatchDuplicateAndReorderedLinesInPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prodA = UUID.randomUUID();
		UUID prodB = UUID.randomUUID();
		UUID orderId = UUID.randomUUID();
		UUID itemA = UUID.randomUUID();
		UUID itemB = UUID.randomUUID();
		seedStock(tenant, prodA, "SP-D1-A", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));
		seedStock(tenant, prodB, "SP-D1-B", "chai", 0, new BigDecimal("15000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(tenant, orderId, UUID.randomUUID(), "order-service",
				List.of(
						new ReserveLine(itemA, prodA, new BigDecimal("2"), "chai", 0, new BigDecimal("10000"), 1L),
						new ReserveLine(itemB, prodB, new BigDecimal("3"), "chai", 0, new BigDecimal("15000"), 1L))));

		// Duplicate product [A, A] -> rejected cleanly via F13 (no SALE_OUT, S/R untouched)
		UUID dupIssueOp = UUID.randomUUID();
		InventoryException dupEx = assertThrows(InventoryException.class, () -> issueOrderStock.execute(
				new IssueOrderCommand(tenant, res.reservationId(), orderId, dupIssueOp, "order-service",
						UUID.randomUUID(), TestClockConfig.NOW.get(),
						List.of(
								new IssueLineInput(itemA, prodA, new BigDecimal("2")),
								new IssueLineInput(itemB, prodA, new BigDecimal("3"))))));
		assertEquals("RESERVATION_LINE_MISMATCH", dupEx.code());
		assertEquals(0, new BigDecimal("10").compareTo(onHandOf(tenant, prodA)));
		assertEquals(0, new BigDecimal("10").compareTo(onHandOf(tenant, prodB)));
		assertEquals(0, new BigDecimal("2").compareTo(reservedOf(tenant, prodA)));
		assertEquals(0, new BigDecimal("3").compareTo(reservedOf(tenant, prodB)));
		Integer saleTxCount = jdbc.queryForObject(
				"SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND reservation_id = ? AND movement_type = 'SALE_OUT'",
				Integer.class, tenant, res.reservationId());
		assertEquals(0, saleTxCount);

		// Retry with same failed operationId -> rejected without creating duplicate mismatch or SALE_OUT
		assertThrows(InventoryException.class, () -> issueOrderStock.execute(
				new IssueOrderCommand(tenant, res.reservationId(), orderId, dupIssueOp, "order-service",
						UUID.randomUUID(), TestClockConfig.NOW.get(),
						List.of(
								new IssueLineInput(itemA, prodA, new BigDecimal("2")),
								new IssueLineInput(itemB, prodA, new BigDecimal("3"))))));

		// Reordered [itemB: prodB, itemA: prodA] with new operationId -> commits SALE_OUT once!
		UUID okIssueOp = UUID.randomUUID();
		IssueResult ok = issueOrderStock.execute(new IssueOrderCommand(
				tenant, res.reservationId(), orderId, okIssueOp, "order-service",
				UUID.randomUUID(), TestClockConfig.NOW.get(),
				List.of(
						new IssueLineInput(itemB, prodB, new BigDecimal("3")),
						new IssueLineInput(itemA, prodA, new BigDecimal("2")))));
		assertEquals(2, ok.orderItemToSaleTxId().size());
		assertEquals(0, new BigDecimal("8").compareTo(onHandOf(tenant, prodA)));
		assertEquals(0, new BigDecimal("7").compareTo(onHandOf(tenant, prodB)));
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prodA)));
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prodB)));
	}

	@Test
	void d12_02And07_blocksPrematureManualRecheckAndCleansQueueOnReleasePreservingR17() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D2-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		// 1. PENDING_POST_CHECK reservation -> manual recheck blocked cleanly without calling Payment
		UUID ordPending = UUID.randomUUID();
		UUID opPending = UUID.randomUUID();
		when(productCatalog.findByIds(eq(tenant), any())).thenAnswer(inv -> {
			// Succeed on pre-check (call 1), fail on post-check (call 2)
			return Map.of(prod, new ProductSummary(prod, "SP-D2-1", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L));
		});
		doAnswer(inv -> Map.of(prod, new ProductSummary(prod, "SP-D2-1", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L)))
				.doThrow(InventoryException.serviceUnavailable("PRODUCT_DOWN", "timeout"))
				.when(productCatalog).findByIds(eq(tenant), any());
		assertThrows(InventoryException.class, () -> reserveOrderStock.execute(new ReserveCommand(
				tenant, ordPending, opPending, "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, BigDecimal.ONE, "chai", 0, new BigDecimal("10000"), 1L)))));
		UUID pendingResId = jdbc.queryForObject(
				"SELECT reservation_id FROM stock_reservations WHERE tenant_id = ? AND reserve_operation_id = ?",
				UUID.class, tenant, opPending);
		InventoryException pendingEx = assertThrows(InventoryException.class, () ->
				reconcileReservations.manualRecheck(tenant, OWNER, pendingResId, "recheck-pending"));
		assertEquals("RESERVATION_NOT_VERIFIED", pendingEx.code());

		// D12-07: Releasing PENDING_POST_CHECK clears queue and transitions dangling RESERVE_ORDER op from PROCESSING -> FAILED
		releaseOrderReservation.execute(new ReleaseOrderCommand(
				tenant, pendingResId, ordPending, "rel-pending", "order-service",
				true, ReleaseReasonCode.CASHIER_MISTAKE, "Huy giu pending", OWNER));
		String reserveOpStatus = jdbc.queryForObject(
				"SELECT status FROM operation_requests WHERE tenant_id = ? AND operation_type = 'RESERVE_ORDER' AND request_key = ?",
				String.class, tenant, opPending.toString());
		assertEquals("FAILED", reserveOpStatus);

		// Restore catalog mock for second scenario on prod2 (prod balance already initialized above)
		reset(productCatalog);
		UUID prod2 = UUID.randomUUID();
		seedStock(tenant, prod2, "SP-D2-2", "chai", 0, new BigDecimal("12000"), 1L, new BigDecimal("10"));
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(
				prod2, new ProductSummary(prod2, "SP-D2-2", null, "SP2", "chai", 0, new BigDecimal("12000"), "VND", "ACTIVE", 1L)));

		// 2. VERIFIED reservation BEFORE expiresAt -> manual recheck rejected (RESERVATION_NOT_EXPIRED) & queue canManualRecheck=false
		UUID ordVerified = UUID.randomUUID();
		ReservationResult verified = reserveOrderStock.execute(new ReserveCommand(
				tenant, ordVerified, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod2, new BigDecimal("2"), "chai", 0, new BigDecimal("12000"), 1L))));

		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:05:00Z")); // before 09:10:00Z
		InventoryException earlyEx = assertThrows(InventoryException.class, () ->
				reconcileReservations.manualRecheck(tenant, OWNER, verified.reservationId(), "recheck-too-early"));
		assertEquals("RESERVATION_NOT_EXPIRED", earlyEx.code());
		verify(reconciliationClient, times(0)).verifyAndCloseUnpaid(any(), eq(ordVerified), eq(verified.reservationId()), any());

		// Mark requires_reconciliation (e.g. via mismatch) and check canManualRecheck=false before expiry, then corrected issue clears queue
		InventoryException mismatchEx = assertThrows(InventoryException.class, () -> issueOrderStock.execute(
				new IssueOrderCommand(tenant, verified.reservationId(), ordVerified, UUID.randomUUID(),
						"order-service", UUID.randomUUID(), TestClockConfig.NOW.get(),
						List.of(new IssueLineInput(verified.items().getFirst().orderItemId(), prod2, new BigDecimal("9"))))));
		assertEquals("RESERVATION_LINE_MISMATCH", mismatchEx.code());
		var queueBeforeRelease = queryReservations.getReconciliations(tenant, true, 0, 20);
		assertEquals(1, queueBeforeRelease.items().size());
		assertFalse(queueBeforeRelease.items().getFirst().canManualRecheck());

		assertEquals("RESERVATION_PAID", assertThrows(InventoryException.class, () ->
				releaseOrderReservation.execute(new ReleaseOrderCommand(
						tenant, verified.reservationId(), ordVerified, "rel-blocked", "order-service",
						true, ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "late", OWNER))).code());
		issueOrderStock.execute(new IssueOrderCommand(tenant, verified.reservationId(), ordVerified, UUID.randomUUID(),
				"order-service", UUID.randomUUID(), TestClockConfig.NOW.get(),
				List.of(new IssueLineInput(verified.items().getFirst().orderItemId(), prod2, new BigDecimal("2")))));
		UUID unpaidOrder = UUID.randomUUID();
		var unpaid = reserveOrderStock.execute(new ReserveCommand(tenant, unpaidOrder, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod2, BigDecimal.ONE, "chai", 0, new BigDecimal("12000"), 1L))));
		releaseOrderReservation.execute(new ReleaseOrderCommand(
				tenant, unpaid.reservationId(), unpaidOrder, "rel-cleared", "order-service",
				true, ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "Khach huy don", OWNER));
		assertEquals(0, queryReservations.getReconciliations(tenant, true, 0, 20).items().size());

		// Late payment after release triggers R17 alert + audit WITHOUT putting terminal row back in active queue
		UUID lateAlert = reconcileReservations.recordLatePaymentAfterRelease(new LatePaymentCommand(
				tenant, unpaid.reservationId(), unpaidOrder, UUID.randomUUID(), TestClockConfig.NOW.get(), "Late QR", "payment-service"));
		assertNotNull(lateAlert);
		assertEquals(0, queryReservations.getReconciliations(tenant, true, 0, 20).items().size());
	}

	@Test
	void d14ConcurrentPaidReleaseAndDuplicateIssue() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID ord1 = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D3-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord1, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		// Advance past 10m expiry
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:11:00Z"));

		UUID id = res.reservationId();
		var start = new CountDownLatch(1);
		var entered = new CountDownLatch(1);
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ord1), eq(id), any())).thenAnswer(call -> {
			entered.countDown();
			assertTrue(start.await(10, TimeUnit.SECONDS));
			return VerificationOutcome.PAID;
		});
		try (var pool = Executors.newFixedThreadPool(3)) {
			var paid = pool.submit(() -> reconcileReservations.manualRecheck(tenant, OWNER, id, "paid-race"));
			assertTrue(entered.await(10, TimeUnit.SECONDS));
			assertFalse(reservationStore.claimDueForReconciliation(TestClockConfig.NOW.get(), "scheduler",
					java.time.Duration.ofSeconds(30), 100).stream().anyMatch(r -> id.equals(r.reservationId())));
			var release = new ReleaseOrderCommand(tenant, id, ord1, "paid-cancel", "order-service", true,
					ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "cancel", OWNER);
			assertEquals("PAYMENT_UNRESOLVED", assertThrows(InventoryException.class,
					() -> releaseOrderReservation.execute(release)).code());
			start.countDown();
			assertEquals("PAID_CONFIRMED", paid.get(10, TimeUnit.SECONDS).outcome());
			var issue = new IssueOrderCommand(tenant, id, ord1, UUID.randomUUID(), "order-service",
					UUID.randomUUID(), TestClockConfig.NOW.get(),
					List.of(new IssueLineInput(res.items().getFirst().orderItemId(), prod, new BigDecimal("3"))));
			var gate = new java.util.concurrent.CyclicBarrier(3);
			var cancel = pool.submit(() -> {
				gate.await(10, TimeUnit.SECONDS);
				return assertThrows(InventoryException.class, () -> releaseOrderReservation.execute(release)).code();
			});
			java.util.concurrent.Callable<UUID> sale = () -> {
				gate.await(10, TimeUnit.SECONDS);
				return issueOrderStock.execute(issue).stockOperationId();
			};
			var one = pool.submit(sale);
			var two = pool.submit(sale);
			assertEquals(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
			assertTrue(Set.of("RESERVATION_PAID", "RESERVATION_ALREADY_COMMITTED").contains(cancel.get()));
		}
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
		assertEquals(0, new BigDecimal("7").compareTo(onHandOf(tenant, prod)));
		assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE tenant_id=? AND product_id=? AND movement_type='SALE_OUT'", Integer.class, tenant, prod));
		assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM reservation_history WHERE tenant_id=? AND reservation_id=? AND action IN ('RELEASE','EXPIRE')", Integer.class, tenant, id));
		assertEquals("COMMITTED", jdbc.queryForObject("SELECT status FROM stock_reservations WHERE tenant_id=? AND reservation_id=?", String.class, tenant, id));
	}

	@Test
	void d14CrashBeforeCheckpointReplaysSameCloseAfterRestart() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID ord1 = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D3-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord1, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		// Advance past 10m expiry
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:11:00Z"));

		UUID id = res.reservationId();
		var remote = ConcurrentHashMap.newKeySet();
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ord1), eq(id), any())).thenAnswer(call -> {
			remote.add(call.getArgument(3));
			if (calls.incrementAndGet() == 1) throw new IllegalStateException("crash before checkpoint");
			return VerificationOutcome.CLOSED_UNPAID;
		});
		assertThrows(IllegalStateException.class, () -> reconcileReservations.manualRecheck(tenant, OWNER, id, "restart"));
		TestClockConfig.NOW.updateAndGet(now -> now.plusSeconds(180));
		var restarted = new ReconcileReservations(reservationStore, reserveOrderStock, reconciliationClient, new TestClockConfig().testClock());
		assertEquals("CLOSED_UNPAID", restarted.manualRecheck(tenant, OWNER, id, "restart").outcome());
		assertEquals("CLOSED_UNPAID", restarted.manualRecheck(tenant, OWNER, id, "restart").outcome());
		assertEquals(2, calls.get());
		assertEquals(1, remote.size());
		assertEquals(0, reservedOf(tenant, prod).signum());
		assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM reservation_history WHERE tenant_id=? AND reservation_id=? AND action='EXPIRE'", Integer.class, tenant, id));
		assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM operation_requests WHERE tenant_id=? AND request_key='restart' AND status='SUCCEEDED'", Integer.class, tenant));
	}

	@Test
	void stableKeyAcrossManualLossSchedulerUnknownAndManualPaid() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID ord1 = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D3-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord1, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		// Advance past 10m expiry
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:11:00Z"));

		UUID id = res.reservationId();
		var attempts = new java.util.ArrayList<String>();
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ord1), eq(id), any())).thenAnswer(call -> {
			attempts.add(call.getArgument(3));
			return switch (attempts.size()) {
				case 1 -> VerificationOutcome.INDETERMINATE;
				case 2 -> VerificationOutcome.UNKNOWN;
				default -> VerificationOutcome.PAID;
			};
		});
		reconcileReservations.manualRecheck(tenant, OWNER, id, "lost-response");
		TestClockConfig.NOW.updateAndGet(now -> now.plusSeconds(310));
		reconcileReservations.processDueReservations(TestClockConfig.NOW.get());
		assertEquals("PAID_CONFIRMED", reconcileReservations.manualRecheck(tenant, OWNER, id, "new-attempt").outcome());
		assertEquals(java.util.Collections.nCopies(3, "close-unpaid:" + id), attempts);
		assertEquals(2, jdbc.queryForObject("""
				SELECT count(*) FROM reservation_history
				WHERE tenant_id=? AND reservation_id=? AND action='RECONCILE'
				  AND quantity_delta=0 AND reserved_before=reserved_after
				""", Integer.class, tenant, id));
		assertEquals(2, jdbc.queryForObject("""
				SELECT count(*) FROM reservation_reconciliations
				WHERE tenant_id=? AND reservation_id=? AND outcome='UNKNOWN'
				""", Integer.class, tenant, id));
		assertEquals(0, new BigDecimal("3").compareTo(reservedOf(tenant, prod)));
	}

	@Test
	void d14LateHttpCannotOverwritePaidCheckpointOrRelease() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID ord1 = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D3-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord1, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		// Advance past 10m expiry
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:11:00Z"));

		UUID id = res.reservationId();
		String key = "d14-recheck";
		String hash = com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher.hash(
				com.ragpos.inventory_service.domain.model.InventoryOperationType.RECHECK_RESERVATION,
				id, "MANUAL_RECHECK", Map.of("reservationId", id.toString()));
		var first = (RecheckStartOutcome.Proceed) reservationStore.beginOrReplayRecheck(tenant, id, OWNER, key, hash);
		TestClockConfig.NOW.updateAndGet(now -> now.plusSeconds(180));
		var second = (RecheckStartOutcome.Proceed) reservationStore.beginOrReplayRecheck(tenant, id, OWNER, key, hash);
		reservationStore.recordRecheckHttpOutcome(tenant, id, OWNER, key, VerificationOutcome.PAID,
				second.lockToken(), second.fenceVersion(), TestClockConfig.NOW.get(), "paid");
		assertThrows(InventoryException.class, () -> reservationStore.recordRecheckHttpOutcome(
				tenant, id, OWNER, key, VerificationOutcome.CLOSED_UNPAID,
				first.lockToken(), first.fenceVersion(), TestClockConfig.NOW.get(), "stale"));
		assertEquals("PAID_CONFIRMED", reconcileReservations.manualRecheck(tenant, OWNER, id, key).outcome());
		assertEquals("RESERVATION_PAID", assertThrows(InventoryException.class, () ->
				releaseOrderReservation.execute(new ReleaseOrderCommand(tenant, id, ord1, "d14-release",
						"order-service", true, ReleaseReasonCode.CUSTOMER_CHANGED_MIND, "late", OWNER))).code());
		assertEquals(0, new BigDecimal("3").compareTo(reservedOf(tenant, prod)));
	}

	@Test
	void d12_03And06_fencedWorkersPaidProtectionAndManualRecheckCrashRecoveryInPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID ord1 = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D3-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		ReservationResult res = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord1, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("3"), "chai", 0, new BigDecimal("10000"), 1L))));

		// Advance past 10m expiry
		TestClockConfig.NOW.set(Instant.parse("2026-12-16T09:11:00Z"));
		var claimA = reservationStore.claimDueForReconciliation(
				TestClockConfig.NOW.get(), "worker-A", java.time.Duration.ofSeconds(30), 50);
		var claimB = reservationStore.claimDueForReconciliation(
				TestClockConfig.NOW.get(), "worker-B", java.time.Duration.ofSeconds(30), 50);
		DueReservationRecord wonByA = claimA.stream()
				.filter(d -> res.reservationId().equals(d.reservationId()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("Worker A must claim overdue reservation"));
		assertTrue(
				claimB.stream().noneMatch(d -> res.reservationId().equals(d.reservationId())),
				"SKIP LOCKED + lease MUST prevent second worker claiming active lease");
		Set<UUID> claimedByAIds = claimA.stream().map(DueReservationRecord::reservationId).collect(java.util.stream.Collectors.toSet());
		assertTrue(
				claimB.stream().map(DueReservationRecord::reservationId).noneMatch(claimedByAIds::contains),
				"Two concurrent workers MUST claim disjoint reservation sets");

		// Simulate lease expired & worker B reclaiming + recording PAID_CONFIRMED while worker A returns stale CLOSED_UNPAID
		Instant afterLease = TestClockConfig.NOW.get().plusSeconds(45);
		TestClockConfig.NOW.set(afterLease);
		var reclaimB = reservationStore.claimDueForReconciliation(
				afterLease, "worker-B", java.time.Duration.ofSeconds(30), 50);
		DueReservationRecord wonByB = reclaimB.stream()
				.filter(d -> res.reservationId().equals(d.reservationId()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("Worker B must reclaim after lease expiry"));
		assertTrue(reservationStore.recordReconciliationPaidConfirmed(
				tenant, res.reservationId(), wonByB.lockToken(), wonByB.fenceVersion(),
				"EXPIRY_CHECK", null, afterLease, "Worker B confirmed PAID"));

		// Stale worker A response (CLOSED_UNPAID or UNKNOWN) MUST be ignored by fence & PAID_CONFIRMED guard!
		assertFalse(reservationStore.expireFromReconciliation(
				tenant, res.reservationId(), wonByA.lockToken(), wonByA.fenceVersion(),
				afterLease.plusSeconds(1), "EXPIRY_CHECK", null, "Stale CLOSED_UNPAID"));
		assertEquals(0, new BigDecimal("3").compareTo(reservedOf(tenant, prod)));

		// D12-06 Crash Point 1/2: Pre-HTTP crash (httpOutcome == null):
		// Active lease blocks concurrent same-key retry with OPERATION_IN_PROGRESS;
		// After lease expiry, same-key retry safely recovers and completes + rejects payload conflict!
		UUID ordPreCrash = UUID.randomUUID();
		ReservationResult resPreCrash = reserveOrderStock.execute(new ReserveCommand(
				tenant, ordPreCrash, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, BigDecimal.ONE, "chai", 0, new BigDecimal("10000"), 1L))));
		Instant pastPreCrash = afterLease.plusSeconds(610);
		TestClockConfig.NOW.set(pastPreCrash);
		String preCrashKey = "recheck-crash-pt1";
		String preHash = com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher.hash(
				com.ragpos.inventory_service.domain.model.InventoryOperationType.RECHECK_RESERVATION,
				resPreCrash.reservationId(), "MANUAL_RECHECK", Map.of("reservationId", resPreCrash.reservationId().toString()));
		reservationStore.beginOrReplayRecheck(tenant, resPreCrash.reservationId(), OWNER, preCrashKey, preHash);
		// Same-key retry during active lease -> OPERATION_IN_PROGRESS
		InventoryException inProg = assertThrows(InventoryException.class, () ->
				reconcileReservations.manualRecheck(tenant, OWNER, resPreCrash.reservationId(), preCrashKey));
		assertEquals("OPERATION_IN_PROGRESS", inProg.code());
		// Same-key with DIFFERENT reservationId -> IDEMPOTENCY_CONFLICT
		InventoryException keyConflict = assertThrows(InventoryException.class, () ->
				reconcileReservations.manualRecheck(tenant, OWNER, res.reservationId(), preCrashKey));
		assertEquals("IDEMPOTENCY_CONFLICT", keyConflict.code());
		// Advance past 30s lease -> same-key recovers cleanly
		TestClockConfig.NOW.set(pastPreCrash.plusSeconds(35));
		when(reconciliationClient.verifyAndCloseUnpaid(eq(tenant), eq(ordPreCrash), eq(resPreCrash.reservationId()), any()))
				.thenReturn(VerificationOutcome.CLOSED_UNPAID);
		RecheckResult preRecovered = reconcileReservations.manualRecheck(tenant, OWNER, resPreCrash.reservationId(), preCrashKey);
		assertEquals(ReservationStatus.EXPIRED, preRecovered.reservationStatus());

		// D12-06 Crash Point 3: Reserve another expired reservation, simulate begin -> HTTP CLOSED_UNPAID checkpoint -> crash before finalize
		UUID ord2 = UUID.randomUUID();
		ReservationResult res2 = reserveOrderStock.execute(new ReserveCommand(
				tenant, ord2, UUID.randomUUID(), "order-service",
				List.of(new ReserveLine(UUID.randomUUID(), prod, new BigDecimal("2"), "chai", 0, new BigDecimal("10000"), 1L))));
		Instant pastOrd2 = TestClockConfig.NOW.get().plusSeconds(610);
		TestClockConfig.NOW.set(pastOrd2);

		String crashKey = "recheck-crash-pt3";
		String reqHash = com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher.hash(
				com.ragpos.inventory_service.domain.model.InventoryOperationType.RECHECK_RESERVATION,
				res2.reservationId(), "MANUAL_RECHECK", Map.of("reservationId", res2.reservationId().toString()));
		var started = (RecheckStartOutcome.Proceed) reservationStore.beginOrReplayRecheck(
				tenant, res2.reservationId(), OWNER, crashKey, reqHash);
		// Persist HTTP outcome CLOSED_UNPAID checkpoint (simulating crash before finalizeRecheckOutcome)
		reservationStore.recordRecheckHttpOutcome(
				tenant, res2.reservationId(), OWNER, crashKey, VerificationOutcome.CLOSED_UNPAID,
				started.lockToken(), started.fenceVersion(), pastOrd2, "Checkpoint saved before crash");

		// Now call manualRecheck with SAME crashKey -> MUST finalize from checkpoint with ZERO extra Payment HTTP calls!
		reset(reconciliationClient);
		RecheckResult recovered = reconcileReservations.manualRecheck(tenant, OWNER, res2.reservationId(), crashKey);
		verify(reconciliationClient, times(0)).verifyAndCloseUnpaid(any(), eq(ord2), eq(res2.reservationId()), any());
		assertEquals(ReservationStatus.EXPIRED, recovered.reservationStatus());
		assertEquals("CLOSED_UNPAID", recovered.outcome());
	}

	@Test
	void d12_05And08_postCheckCommitSafeExpiryAndPreCheckPriceErrorCodeInPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedStock(tenant, prod, "SP-D5-1", "chai", 0, new BigDecimal("10000"), 1L, new BigDecimal("10"));

		// D12-08: Pre-check price mismatch returns primary code PRICE_CHANGED_BEFORE_RESERVE + currentSellingPrice
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(
				prod, new ProductSummary(prod, "SP-D5-1", null, "SP", "chai", 0, new BigDecimal("12500"), "VND", "ACTIVE", 2L)));
		InventoryException prePriceEx = assertThrows(InventoryException.class, () -> reserveOrderStock.execute(
				new ReserveCommand(tenant, UUID.randomUUID(), UUID.randomUUID(), "order-service",
						List.of(new ReserveLine(UUID.randomUUID(), prod, BigDecimal.ONE, "chai", 0, new BigDecimal("10000"), 1L)))));
		assertEquals("PRICE_CHANGED_BEFORE_RESERVE", prePriceEx.code());
		assertEquals(0, new BigDecimal("12500").compareTo(prePriceEx.lineErrors().getFirst().currentSellingPrice()));

		// D12-05: Hold pending at T0, advance clock past expiresAt during lock/post-check, call store.finalizeVerified -> EXPIRED stays committed!
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(
				prod, new ProductSummary(prod, "SP-D5-1", null, "SP", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L)));
		UUID ordExp = UUID.randomUUID();
		UUID opExp = UUID.randomUUID();
		UUID itemExp = UUID.randomUUID();
		PendingPostCheckRecord held = reservationStore.holdStockPendingPostCheck(new ReserveHoldCommand(
				tenant, ordExp, opExp, "hash-d5", "order-service",
				List.of(new ReserveLineInput(0, itemExp, prod, new BigDecimal("4"), "chai", 0, new BigDecimal("10000"), 1L, null)),
				TestClockConfig.NOW.get(), TestClockConfig.NOW.get().plusSeconds(600)));
		assertEquals(0, new BigDecimal("4").compareTo(reservedOf(tenant, prod)));

		// Observe PostgreSQL blocking the actual worker before moving the test clock.
		try (var executor = Executors.newSingleThreadExecutor();
				var blocker = jdbc.getDataSource().getConnection()) {
			blocker.setAutoCommit(false);
			try (var lock = blocker.prepareStatement("SELECT pg_backend_pid() FROM stock_reservations WHERE reservation_id=? FOR UPDATE")) {
				lock.setObject(1, held.reservationId());
				try (var rs = lock.executeQuery()) {
					assertTrue(rs.next());
					int pid = rs.getInt(1);
					var worker = executor.submit(() -> reservationStore.finalizeVerified(
							tenant, held.reservationId(), opExp, TestClockConfig.NOW.get()));
					long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
					while (!jdbc.queryForObject("SELECT EXISTS(SELECT FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))", Boolean.class, pid)) {
						assertTrue(System.nanoTime() < limit, "Worker did not reach row lock");
					}
					TestClockConfig.NOW.set(held.expiresAt().plusSeconds(5));
					blocker.commit();
					assertInstanceOf(FinalizeVerifyOutcome.ExpiredDuringVerification.class, worker.get(10, TimeUnit.SECONDS));
				}
			}
		}
		String dbStatus = jdbc.queryForObject(
				"SELECT status FROM stock_reservations WHERE tenant_id = ? AND reservation_id = ?",
				String.class, tenant, held.reservationId());
		assertEquals("EXPIRED", dbStatus);
		assertEquals(0, BigDecimal.ZERO.compareTo(reservedOf(tenant, prod)));
	}
}
