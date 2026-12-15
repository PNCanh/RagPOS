package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.ragpos.inventory_service.adapter.out.persistence.JdbcActiveCountLockChecker;
import com.ragpos.inventory_service.application.command.CompensateStockTransaction;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.ManageCountSession;
import com.ragpos.inventory_service.application.command.OpenCountSession;
import com.ragpos.inventory_service.application.command.ProcessAdjustmentRequest;
import com.ragpos.inventory_service.application.command.SubmitCountResult;
import com.ragpos.inventory_service.application.command.SubmitCountResult.SubmitCommand;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory.ApproverAvailability;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryStockCounts;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.RejectionClass;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL concurrency & integration suite for Plan 04 Tasks 1-3 using the REAL Spring-wired
 * JdbcActiveCountLockChecker (NO mock on ActiveCountLockChecker).
 */
@SpringBootTest(properties = {
		"server.port=0",
		"inventory.count.expiry-scheduler-enabled=false"
})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class StockCountPostgresIntegrationTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000400");
	private static final UUID USER_A = UUID.fromString("00000000-0000-0000-0000-000000000401");
	private static final UUID USER_B = UUID.fromString("00000000-0000-0000-0000-000000000402");

	@TestConfiguration
	static class TestClockConfig {
		static final AtomicReference<Instant> NOW =
				new AtomicReference<>(Instant.parse("2026-12-15T08:00:00Z"));

		@Bean
		@Primary
		Clock testClock() {
			return new Clock() {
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
					return NOW.get();
				}
			};
		}
	}

	@Autowired
	private ActiveCountLockChecker activeCountLocks;

	@Autowired
	private OpenCountSession openSession;

	@Autowired
	private ManageCountSession manageSession;

	@Autowired
	private SubmitCountResult submitCount;

	@Autowired
	private ProcessAdjustmentRequest processAdjustment;

	@Autowired
	private QueryStockCounts queryStockCounts;

	@Autowired
	private StockCountQueryStore stockCountQueryStore;

	@Autowired
	private BalanceStore balanceStore;

	@Autowired
	private InitializeProductBalance initializeBalance;

	@Autowired
	private CreateStockInVoucher createStockIn;

	@Autowired
	private CreateStockOutVoucher createStockOut;

	@Autowired
	private CompensateStockTransaction compensateStock;

	@Autowired
	private QueryInventoryBalances queryBalances;

	@Autowired
	private OperationLookupStore operationLookup;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@MockitoBean
	private ProductCatalogClient productCatalog;

	@MockitoBean
	private TenantApproverDirectory approverDirectory;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> System.getenv("INVENTORY_TEST_JDBC_URL"));
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_PASSWORD", ""));
		registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
	}

	private final Map<UUID, Map<UUID, ProductSummary>> stubbedCatalog = new ConcurrentHashMap<>();

	@BeforeEach
	void resetClock() {
		TestClockConfig.NOW.set(Instant.parse("2026-12-15T08:00:00Z"));
		when(approverDirectory.checkOtherOwnerApprover(any(), any())).thenReturn(new ApproverAvailability.Available());
		when(productCatalog.findByIds(any(), any())).thenAnswer(inv -> {
			UUID tenantId = inv.getArgument(0);
			Collection<UUID> ids = inv.getArgument(1);
			Map<UUID, ProductSummary> byTenant = stubbedCatalog.getOrDefault(tenantId, Map.of());
			Map<UUID, ProductSummary> result = new LinkedHashMap<>();
			for (UUID id : ids) {
				ProductSummary summary = byTenant.get(id);
				if (summary != null) {
					result.put(id, summary);
				}
			}
			return result;
		});
	}

	private ProductSummary stubProduct(UUID tenant, UUID prod, String sku, String unit, int scale) {
		ProductSummary summary = new ProductSummary(
				prod, sku, null, "SP " + sku, unit, scale, new BigDecimal("10000"), "VND", "ACTIVE");
		stubbedCatalog.computeIfAbsent(tenant, k -> new ConcurrentHashMap<>()).put(prod, summary);
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		return summary;
	}

	private void seedProductWithStock(UUID tenant, UUID prod, String sku, BigDecimal qty) {
		stubProduct(tenant, prod, sku, "cai", 0);
		if (qty.compareTo(BigDecimal.ZERO) == 0) {
			initializeBalance.initializeZeroBalance(tenant, prod, "init0-" + UUID.randomUUID(), "product-service");
		} else {
			initializeBalance.recordPositiveInitialStock(
					tenant, prod, OWNER, qty, "initp-" + UUID.randomUUID(), "product-service");
		}
	}

	@Test
	void verifiesRealJdbcActiveCountLockWiringFailClosedT14AndCrossTenantIsolation() {
		assertInstanceOf(JdbcActiveCountLockChecker.class, activeCountLocks);

		UUID tenant1 = UUID.randomUUID();
		UUID tenant2 = UUID.randomUUID();
		UUID sharedProdId = UUID.randomUUID();
		seedProductWithStock(tenant1, sharedProdId, "SP000101", new BigDecimal("10"));
		seedProductWithStock(tenant2, sharedProdId, "SP000101", new BigDecimal("20"));

		// Fail-closed T14 when Phase 4 incident module is absent
		UUID fakeIncident = UUID.randomUUID();
		assertEquals("RETURN_INCIDENT_VERIFICATION_UNAVAILABLE",
				assertThrows(InventoryException.class, () -> openSession.open(
						tenant1, USER_A, Set.of("inventory.count"), sharedProdId,
						"open-t14-" + UUID.randomUUID(), null, fakeIncident)).code());

		// Open same productId & same userId in two separate tenants -> both succeed independently
		String kT1 = "open-t1-" + UUID.randomUUID();
		CountSessionView s1 = openSession.open(tenant1, USER_A, Set.of("inventory.count"), sharedProdId, kT1, null, null);
		CountSessionView s2 = openSession.open(tenant2, USER_A, Set.of("inventory.count"), sharedProdId, "open-t2-" + UUID.randomUUID(), null, null);
		assertNotEquals(s1.sessionId(), s2.sessionId());
		assertTrue(activeCountLocks.isLockedForCount(tenant1, sharedProdId));
		assertTrue(activeCountLocks.isLockedForCount(tenant2, sharedProdId));
		assertTrue(queryBalances.getDetail(tenant1, sharedProdId).activeCountLocked());

		// Operation lookup works with inventory.count and isolates actor
		var lookupOwner = operationLookup.findPublicByKey(tenant1, "OPEN_COUNT_SESSION", kT1, USER_A, false, Set.of("inventory.count"));
		assertTrue(lookupOwner.isPresent());
		assertEquals(s1.sessionId(), lookupOwner.get().resourceId());
		assertTrue(operationLookup.findPublicByKey(tenant1, "OPEN_COUNT_SESSION", kT1, USER_B, false, Set.of("inventory.count")).isEmpty());
	}

	@Test
	void enforcesOneOpenPerProductOneOpenPerUserAndParallelDifferentProductsConcurrency() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod1 = UUID.randomUUID();
		UUID prod2 = UUID.randomUUID();
		UUID prod3 = UUID.randomUUID();
		seedProductWithStock(tenant, prod1, "SP000201", new BigDecimal("10"));
		seedProductWithStock(tenant, prod2, "SP000202", new BigDecimal("10"));
		seedProductWithStock(tenant, prod3, "SP000203", new BigDecimal("10"));

		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			// 1. Two users race on SAME product -> strictly 1 OPEN, 1 CONFLICT
			CountDownLatch start1 = new CountDownLatch(1);
			Future<Object> f1 = pool.submit(() -> {
				start1.await(5, TimeUnit.SECONDS);
				try {
					return openSession.open(tenant, USER_A, Set.of("inventory.count"), prod1, "race-p1-a", null, null);
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> f2 = pool.submit(() -> {
				start1.await(5, TimeUnit.SECONDS);
				try {
					return openSession.open(tenant, USER_B, Set.of("inventory.count"), prod1, "race-p1-b", null, null);
				} catch (Exception ex) {
					return ex;
				}
			});
			start1.countDown();
			Object r1 = f1.get(10, TimeUnit.SECONDS);
			Object r2 = f2.get(10, TimeUnit.SECONDS);
			long openWins1 = List.of(r1, r2).stream().filter(CountSessionView.class::isInstance).count();
			long conflictWins1 = List.of(r1, r2).stream().filter(InventoryException.class::isInstance).count();
			assertEquals(1, openWins1);
			assertEquals(1, conflictWins1);

			// Cleanup winner on prod1
			CountSessionView winner = r1 instanceof CountSessionView v ? v : (CountSessionView) r2;
			manageSession.cancel(tenant, OWNER, true, Set.of(), winner.sessionId(), "Reset race", "can-race-1");

			// 2. One user races on TWO different products -> strictly 1 OPEN
			CountDownLatch start2 = new CountDownLatch(1);
			Future<Object> u1 = pool.submit(() -> {
				start2.await(5, TimeUnit.SECONDS);
				try {
					return openSession.open(tenant, USER_A, Set.of("inventory.count"), prod2, "race-u-p2", null, null);
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> u2 = pool.submit(() -> {
				start2.await(5, TimeUnit.SECONDS);
				try {
					return openSession.open(tenant, USER_A, Set.of("inventory.count"), prod3, "race-u-p3", null, null);
				} catch (Exception ex) {
					return ex;
				}
			});
			start2.countDown();
			Object ur1 = u1.get(10, TimeUnit.SECONDS);
			Object ur2 = u2.get(10, TimeUnit.SECONDS);
			assertEquals(1, List.of(ur1, ur2).stream().filter(CountSessionView.class::isInstance).count());
			assertEquals(1, List.of(ur1, ur2).stream().filter(InventoryException.class::isInstance).count());

			CountSessionView uWinner = ur1 instanceof CountSessionView v ? v : (CountSessionView) ur2;
			UUID remainingProd = uWinner.productId().equals(prod2) ? prod3 : prod2;

			// 3. Another user opens the OTHER product concurrently -> succeeds in parallel!
			CountSessionView parallelB = openSession.open(
					tenant, USER_B, Set.of("inventory.count"), remainingProd, "parallel-b", null, null);
			assertEquals("OPEN", parallelB.status());
			assertTrue(activeCountLocks.isLockedForCount(tenant, uWinner.productId()));
			assertTrue(activeCountLocks.isLockedForCount(tenant, remainingProd));
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void blocksActiveReservationPendingAdjustmentAndSerializesOpenVsVoucherWithPgLockAgainstToctou() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		UUID otherProd = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP000301", new BigDecimal("10"));
		seedProductWithStock(tenant, otherProd, "SP000302", new BigDecimal("10"));

		// Replay stock-in committed BEFORE count opens still works after count opens
		String priorInKey = "prior-in-" + UUID.randomUUID();
		var priorIn = createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, OWNER, priorInKey, "NEW_PURCHASE",
				null, "NCC", null, List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("2")))));
		assertFalse(priorIn.replayed());
		assertEquals(new BigDecimal("12.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());

		// Also create a manual STOCK_OUT line for later compensation test
		var outForComp = createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, OWNER, "out-comp-" + UUID.randomUUID(),
				"INTERNAL_USE", null, null, List.of(new CreateStockOutVoucher.LineInput(prod, new BigDecimal("2")))));
		UUID outTxId = outForComp.lines().getFirst().transactionId();
		assertEquals(new BigDecimal("10.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());

		// TOCTOU Proof: Hold inventory_balances FOR UPDATE inside uncommitted StockIn Tx A,
		// start OpenCountSession Tx B concurrently, verify Tx B genuinely blocks on pg_blocking_pids,
		// commit Tx A (S=15), then Tx B unblocks and captures cutoff_on_hand = 15 (NOT stale 10)!
		TransactionTemplate txNew = new TransactionTemplate(transactionManager);
		txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch txALocked = new CountDownLatch(1);
		CountDownLatch releaseTxA = new CountDownLatch(1);
		AtomicInteger holderPid = new AtomicInteger(-1);
		AtomicInteger waiterPid = new AtomicInteger(-1);
		try {
			Future<Void> txA = pool.submit(() -> txNew.execute(status -> {
				Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
				holderPid.set(pid == null ? -1 : pid);
				jdbc.queryForMap(
						"SELECT on_hand_quantity FROM inventory_balances WHERE tenant_id = ? AND product_id = ? FOR UPDATE",
						tenant, prod);
				jdbc.update(
						"UPDATE inventory_balances SET on_hand_quantity = 15.000, version = version + 1 WHERE tenant_id = ? AND product_id = ?",
						tenant, prod);
				txALocked.countDown();
				try {
					releaseTxA.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return null;
			}));
			assertTrue(txALocked.await(10, TimeUnit.SECONDS));

			Future<CountSessionView> txB = pool.submit(() -> txNew.execute(status -> {
				Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
				waiterPid.set(pid == null ? -1 : pid);
				return openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "toctou-open", null, null);
			}));

			boolean blocked = false;
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < deadline) {
				int h = holderPid.get();
				int w = waiterPid.get();
				if (h > 0 && w > 0) {
					Integer cnt = jdbc.queryForObject("""
							SELECT count(*) FROM pg_stat_activity
							WHERE datname = current_database() AND pid = ? AND state = 'active'
							  AND wait_event_type = 'Lock' AND ? = ANY(pg_blocking_pids(pid))
							""", Integer.class, w, h);
					if (cnt != null && cnt >= 1) {
						blocked = true;
						break;
					}
				}
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
			}
			assertTrue(blocked, "OpenCountSession must serialize on inventory_balances FOR UPDATE lock");

			releaseTxA.countDown();
			txA.get(10, TimeUnit.SECONDS);
			CountSessionView opened = txB.get(10, TimeUnit.SECONDS);
			BigDecimal storedCutoff = jdbc.queryForObject(
					"SELECT cutoff_on_hand FROM stock_count_sessions WHERE session_id = ?",
					BigDecimal.class, opened.sessionId());
			assertEquals(new BigDecimal("15.000"), storedCutoff);

			// While OPEN: prior stock-in REPLAY still succeeds idempotently
			var replayPrior = createStockIn.execute(new CreateStockInVoucher.Command(
					tenant, OWNER, priorInKey, "NEW_PURCHASE",
					null, "NCC", null, List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("2")))));
			assertTrue(replayPrior.replayed());
			assertEquals(priorIn.voucherId(), replayPrior.voucherId());

			// While OPEN: new StockIn, StockOut, Compensation, and multi-line voucher rollback all fail 409 PRODUCT_COUNT_IN_PROGRESS
			long vouchersBefore = jdbc.queryForObject(
					"SELECT count(*) FROM stock_vouchers WHERE tenant_id = ?", Long.class, tenant);
			assertEquals("VOUCHER_VALIDATION_FAILED",
					assertThrows(InventoryException.class, () -> createStockIn.execute(new CreateStockInVoucher.Command(
							tenant, OWNER, "blocked-in-" + UUID.randomUUID(),
							"NEW_PURCHASE", null, "NCC", null,
							List.of(
									new CreateStockInVoucher.LineInput(otherProd, new BigDecimal("1")),
									new CreateStockInVoucher.LineInput(prod, new BigDecimal("1")))))).code());
			assertEquals("VOUCHER_VALIDATION_FAILED",
					assertThrows(InventoryException.class, () -> createStockOut.execute(new CreateStockOutVoucher.Command(
							tenant, OWNER, "blocked-out-" + UUID.randomUUID(),
							"INTERNAL_USE", null, null,
							List.of(new CreateStockOutVoucher.LineInput(prod, new BigDecimal("1")))))).code());
			assertEquals("PRODUCT_COUNT_IN_PROGRESS",
					assertThrows(InventoryException.class, () -> compensateStock.execute(new CompensateStockTransaction.Command(
							tenant, OWNER, true, outTxId, "blocked-comp-" + UUID.randomUUID(),
							new BigDecimal("1"), "CORRECTION", "Thử bù khi đang kiểm"))).code());
			assertEquals(vouchersBefore, jdbc.queryForObject(
					"SELECT count(*) FROM stock_vouchers WHERE tenant_id = ?", Long.class, tenant));
			assertEquals(new BigDecimal("10.000"), queryBalances.getDetail(tenant, otherProd).onHandQuantity());

			// Cancel session -> S/R unchanged & stock-in succeeds again
			manageSession.cancel(tenant, USER_A, false, Set.of("inventory.count"), opened.sessionId(), null, "can-after-block");
			assertFalse(activeCountLocks.isLockedForCount(tenant, prod));
			var afterCancelIn = createStockIn.execute(new CreateStockInVoucher.Command(
					tenant, OWNER, "ok-in-" + UUID.randomUUID(),
					"NEW_PURCHASE", null, "NCC", null, List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("1")))));
			assertFalse(afterCancelIn.replayed());
			assertEquals(new BigDecimal("16.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());

			// Active reservation (even with requires_reconciliation=true) blocks OpenCountSession
			UUID resId = UUID.randomUUID();
			UUID orderId = UUID.randomUUID();
			jdbc.update("""
					INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, requires_reconciliation, expires_at)
					VALUES (?, ?, ?, 'ACTIVE', true, now() + interval '10 minutes')
					""", resId, tenant, orderId);
			jdbc.update("""
					INSERT INTO stock_reservation_items (tenant_id, reservation_id, order_id, order_item_id, product_id, quantity)
					VALUES (?, ?, ?, ?, ?, 1.000)
					""", tenant, resId, orderId, UUID.randomUUID(), prod);
			assertEquals("PRODUCT_HAS_ACTIVE_RESERVATION",
					assertThrows(InventoryException.class, () -> openSession.open(
							tenant, USER_A, Set.of("inventory.count"), prod, "blocked-res", null, null)).code());
		} finally {
			releaseTxA.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void enforcesIdempotentExtendCommitSafeExpiredF13AndConcurrentSchedulerCleanup() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP000401", new BigDecimal("25"));
		Instant t0 = Instant.parse("2026-12-15T09:00:00Z");
		TestClockConfig.NOW.set(t0);

		CountSessionView opened = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prod, "open-f13-1", null, null);
		assertEquals(t0.plusSeconds(900), opened.expiresAt());

		// Extend #1 at 09:14 -> 09:25
		TestClockConfig.NOW.set(t0.plusSeconds(840));
		CountSessionView ext1 = manageSession.extend(
				tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-k1");
		assertEquals(1, ext1.extensionCount());
		assertEquals(t0.plusSeconds(1500), ext1.expiresAt());

		// Replay same key at 09:14:30 -> still 1 extension & 09:25
		TestClockConfig.NOW.set(t0.plusSeconds(870));
		CountSessionView ext1Replay = manageSession.extend(
				tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-k1");
		assertEquals(1, ext1Replay.extensionCount());
		assertEquals(t0.plusSeconds(1500), ext1Replay.expiresAt());

		// Race two DIFFERENT extension keys when only 1 extension left -> strictly 1 succeeds, extension_count == 2
		TestClockConfig.NOW.set(t0.plusSeconds(1440));
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch startExt = new CountDownLatch(1);
			Future<Object> e1 = pool.submit(() -> {
				startExt.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-race-a");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> e2 = pool.submit(() -> {
				startExt.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-race-b");
				} catch (Exception ex) {
					return ex;
				}
			});
			startExt.countDown();
			Object er1 = e1.get(10, TimeUnit.SECONDS);
			Object er2 = e2.get(10, TimeUnit.SECONDS);
			assertEquals(1, List.of(er1, er2).stream().filter(CountSessionView.class::isInstance).count());
			assertEquals(1, List.of(er1, er2).stream().filter(InventoryException.class::isInstance).count());

			// Late extend at 09:35:00 -> MUST throw 409 SESSION_EXPIRED AND COMMIT EXPIRED in PostgreSQL (F13)!
			Instant tExp = t0.plusSeconds(2100);
			TestClockConfig.NOW.set(tExp);
			InventoryException lateEx = assertThrows(
					InventoryException.class,
					() -> manageSession.extend(tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-late-commit"));
			assertEquals(HttpStatus.CONFLICT, lateEx.status());
			assertEquals("SESSION_EXPIRED", lateEx.code());

			// Verify durable EXPIRED commit in fresh SQL query + product unlocked + ledger untouched
			String persistedStatus = jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?",
					String.class, opened.sessionId());
			assertEquals("EXPIRED", persistedStatus);
			assertFalse(activeCountLocks.isLockedForCount(tenant, prod));
			var opRow = operationLookup.findPublicByKey(tenant, "EXTEND_COUNT_SESSION", "ext-late-commit", USER_A, false, Set.of("inventory.count"));
			assertTrue(opRow.isPresent());
			assertEquals("FAILED", opRow.get().status());
			assertEquals("SESSION_EXPIRED", opRow.get().errorCode());

			// S / R / ledger unchanged by entire session lifecycle
			assertEquals(new BigDecimal("25.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
			assertEquals(1, jdbc.queryForObject(
					"SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND product_id = ?",
					Integer.class, tenant, prod));

			// Re-open on same product after expiry succeeds cleanly
			TestClockConfig.NOW.set(tExp.plusSeconds(10));
			CountSessionView reopened = openSession.open(
					tenant, USER_B, Set.of("inventory.count"), prod, "reopen-after-exp", null, null);
			assertEquals("OPEN", reopened.status());

			// Concurrent cancel vs expiry race -> strictly 1 terminal outcome
			TestClockConfig.NOW.set(reopened.expiresAt());
			CountDownLatch startRace = new CountDownLatch(1);
			Future<Integer> cleaner = pool.submit(() -> {
				startRace.await(5, TimeUnit.SECONDS);
				return manageSession.expireOverdueSessions(100);
			});
			Future<Object> canceller = pool.submit(() -> {
				startRace.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.cancel(tenant, USER_B, false, Set.of("inventory.count"), reopened.sessionId(), null, "can-race-exp");
				} catch (Exception ex) {
					return ex;
				}
			});
			startRace.countDown();
			int expCleaned = cleaner.get(10, TimeUnit.SECONDS);
			Object cancelRes = canceller.get(10, TimeUnit.SECONDS);
			String finalStatus = jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?",
					String.class, reopened.sessionId());
			assertTrue("EXPIRED".equals(finalStatus) || "CANCELLED".equals(finalStatus));
			if ("EXPIRED".equals(finalStatus)) {
				assertTrue(expCleaned >= 1 || cancelRes instanceof InventoryException);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void twoWorkersRunningScheduledExpiryProcessEachOverdueSessionOnceViaSkipLocked() throws Exception {
		UUID tenant = UUID.randomUUID();
		List<UUID> sessions = new ArrayList<>();
		Instant t0 = Instant.parse("2026-12-15T10:00:00Z");
		TestClockConfig.NOW.set(t0);

		for (int i = 0; i < 6; i++) {
			UUID prod = UUID.randomUUID();
			UUID actor = UUID.randomUUID();
			seedProductWithStock(tenant, prod, "SP-SCH-" + i, new BigDecimal("5"));
			CountSessionView s = openSession.open(
					tenant, actor, Set.of("inventory.count"), prod, "open-sch-" + i, null, null);
			sessions.add(s.sessionId());
		}

		// Jump past expiry (+16 min) and trigger two cleanup workers in parallel
		TestClockConfig.NOW.set(t0.plusSeconds(960));
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch latch = new CountDownLatch(1);
			Future<Integer> w1 = pool.submit(() -> {
				latch.await(5, TimeUnit.SECONDS);
				return manageSession.expireOverdueSessions(100);
			});
			Future<Integer> w2 = pool.submit(() -> {
				latch.await(5, TimeUnit.SECONDS);
				return manageSession.expireOverdueSessions(100);
			});
			latch.countDown();
			int c1 = w1.get(10, TimeUnit.SECONDS);
			int c2 = w2.get(10, TimeUnit.SECONDS);
			// SKIP LOCKED + status='OPEN' guarantees zero double-processing across workers
			assertEquals(6, c1 + c2);
			Integer remainingOpen = jdbc.queryForObject(
					"SELECT count(*) FROM stock_count_sessions WHERE tenant_id = ? AND status = 'OPEN'",
					Integer.class, tenant);
			assertEquals(0, remainingOpen);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void d801BlocksPositiveInitialStockDuringOpenCountPreservesReplayAndSerializesAgainstOpen() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP-D801-A", BigDecimal.ZERO);

		// 1. Open session first -> positive initial stock attempt must fail transiently without changing S or creating voucher
		CountSessionView s1 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "open-d801-1", null, null);
		String initKey = "init-d801-" + UUID.randomUUID();
		InventoryException blocked = assertThrows(InventoryException.class, () -> initializeBalance.recordPositiveInitialStock(
				tenant, prod, OWNER, new BigDecimal("8"), initKey, "product-service"));
		assertEquals("PRODUCT_COUNT_IN_PROGRESS", blocked.code());
		assertEquals(RejectionClass.TRANSIENT_OR_UNCERTAIN, blocked.rejectionClass());
		assertEquals(new BigDecimal("0.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
		assertEquals(0, jdbc.queryForObject(
				"SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND product_id = ?", Integer.class, tenant, prod));

		// 2. Cancel session -> same/retried positive initial stock now succeeds cleanly
		manageSession.cancel(tenant, OWNER, true, Set.of(), s1.sessionId(), "Hủy để nhập tồn đầu", "can-d801-1");
		var initRes = initializeBalance.recordPositiveInitialStock(
				tenant, prod, OWNER, new BigDecimal("8"), initKey, "product-service");
		assertTrue(initRes.newlyRecorded());
		assertEquals(new BigDecimal("8.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());

		// 3. Re-open count session -> replay of ALREADY-SUCCEEDED initial stock still works idempotently without mutating balance!
		CountSessionView s2 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "open-d801-2", null, null);
		var replay = initializeBalance.recordPositiveInitialStock(
				tenant, prod, OWNER, new BigDecimal("8"), initKey, "product-service");
		assertFalse(replay.newlyRecorded());
		assertEquals(initRes.voucherId(), replay.voucherId());
		assertEquals(new BigDecimal("8.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
		assertEquals(1, jdbc.queryForObject(
				"SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND product_id = ?", Integer.class, tenant, prod));
		manageSession.cancel(tenant, OWNER, true, Set.of(), s2.sessionId(), "Reset", "can-d801-2");

		// 4. Deterministic PG lock proof: InitialStock holds balance lock -> concurrent openSession blocks until commit
		UUID prod2 = UUID.randomUUID();
		seedProductWithStock(tenant, prod2, "SP-D801-B", BigDecimal.ZERO);
		TransactionTemplate txNew = new TransactionTemplate(transactionManager);
		txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger holderPid = new AtomicInteger(-1);
		AtomicInteger waiterPid = new AtomicInteger(-1);
		try {
			Future<Void> txInitLock = pool.submit(() -> txNew.execute(status -> {
				holderPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
				jdbc.queryForMap(
						"SELECT on_hand_quantity FROM inventory_balances WHERE tenant_id = ? AND product_id = ? FOR UPDATE",
						tenant, prod2);
				jdbc.update(
						"UPDATE inventory_balances SET on_hand_quantity = 12.000, version = version + 1 WHERE tenant_id = ? AND product_id = ?",
						tenant, prod2);
				locked.countDown();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (release.getCount() > 0 && System.nanoTime() < deadline) {
					LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
				}
				return null;
			}));
			assertTrue(locked.await(5, TimeUnit.SECONDS));

			Future<CountSessionView> opener = pool.submit(() -> {
				waiterPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
				return openSession.open(tenant, USER_B, Set.of("inventory.count"), prod2, "open-d801-race", null, null);
			});

			boolean blockedOnPgLock = false;
			long blockDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < blockDeadline) {
				int w = waiterPid.get();
				if (w > 0) {
					Boolean isBlocked = jdbc.queryForObject(
							"SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holderPid.get(), w);
					if (Boolean.TRUE.equals(isBlocked)) {
						blockedOnPgLock = true;
						break;
					}
				}
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15));
			}
			assertTrue(blockedOnPgLock, "OpenCountSession must wait on inventory_balances lock");
			release.countDown();
			txInitLock.get(10, TimeUnit.SECONDS);
			CountSessionView opened = opener.get(10, TimeUnit.SECONDS);
			BigDecimal cutoff = jdbc.queryForObject(
					"SELECT cutoff_on_hand FROM stock_count_sessions WHERE session_id = ?",
					BigDecimal.class, opened.sessionId());
			assertEquals(new BigDecimal("12.000"), cutoff);
		} finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void d802PreventsStalePreLockClockRevivalWhenBalanceLockHeldAcrossExpiryAndD803ReplaysResumedExisting() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP-D802", new BigDecimal("10"));

		Instant t0 = Instant.parse("2026-12-15T12:00:00Z");
		TestClockConfig.NOW.set(t0);
		String openKey = "open-d802-" + UUID.randomUUID();
		CountSessionView opened = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, openKey, null, null);
		assertFalse(opened.resumedExisting());

		// D8-03: Resume with a new key -> resumedExisting=true; replay SAME resume key -> STILL resumedExisting=true & same snapshot
		String resumeKey = "resume-d802-" + UUID.randomUUID();
		CountSessionView resumed = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, resumeKey, null, null);
		assertTrue(resumed.resumedExisting());
		assertEquals(opened.sessionId(), resumed.sessionId());
		assertEquals(opened.expiresAt(), resumed.expiresAt());

		CountSessionView replayedResume = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, resumeKey, null, null);
		assertTrue(replayedResume.resumedExisting(), "D8-03: Replay of resume key MUST preserve resumedExisting=true");
		assertEquals(resumed, replayedResume);

		// D8-02: Thread A holds inventory_balances FOR UPDATE BEFORE expiresAt, Thread B calls extend BEFORE expiresAt
		// (waits on lock), clock crosses expiresAt, Thread A commits balance change (stock movement),
		// Thread B unblocks AFTER expiresAt and MUST evaluate post-lock clock -> commit EXPIRED & throw SESSION_EXPIRED!
		TestClockConfig.NOW.set(opened.expiresAt().minusSeconds(1));
		TransactionTemplate txNew = new TransactionTemplate(transactionManager);
		txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch txALocked = new CountDownLatch(1);
		CountDownLatch releaseTxA = new CountDownLatch(1);
		AtomicInteger holderPid = new AtomicInteger(-1);
		AtomicInteger waiterPid = new AtomicInteger(-1);
		try {
			Future<Void> stockMoveTx = pool.submit(() -> txNew.execute(status -> {
				holderPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
				jdbc.queryForMap(
						"SELECT on_hand_quantity FROM inventory_balances WHERE tenant_id = ? AND product_id = ? FOR UPDATE",
						tenant, prod);
				txALocked.countDown();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (releaseTxA.getCount() > 0 && System.nanoTime() < deadline) {
					LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
				}
				// Advance clock past expiry while still holding balance lock (simulates movement winning at/after expiry)
				TestClockConfig.NOW.set(opened.expiresAt().plusSeconds(1));
				assertFalse(activeCountLocks.isLockedForCount(tenant, prod));
				jdbc.update(
						"UPDATE inventory_balances SET on_hand_quantity = 20.000, version = version + 1 WHERE tenant_id = ? AND product_id = ?",
						tenant, prod);
				return null;
			}));
			assertTrue(txALocked.await(5, TimeUnit.SECONDS));

			Future<Object> extender = pool.submit(() -> {
				waiterPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-race-" + UUID.randomUUID());
				} catch (Exception ex) {
					return ex;
				}
			});

			boolean extendWaitedOnBalance = false;
			long blockDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < blockDeadline) {
				int w = waiterPid.get();
				if (w > 0) {
					Boolean blocked = jdbc.queryForObject(
							"SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holderPid.get(), w);
					if (Boolean.TRUE.equals(blocked)) {
						extendWaitedOnBalance = true;
						break;
					}
				}
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15));
			}
			assertTrue(extendWaitedOnBalance, "Extend MUST serialize on inventory_balances lock BEFORE reading post-lock time");
			releaseTxA.countDown();
			stockMoveTx.get(10, TimeUnit.SECONDS);

			Object extOutcome = extender.get(10, TimeUnit.SECONDS);
			InventoryException extEx = assertInstanceOf(InventoryException.class, extOutcome);
			assertEquals("SESSION_EXPIRED", extEx.code());
			assertEquals("EXPIRED", jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, opened.sessionId()));
			assertEquals(new BigDecimal("20.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
		} finally {
			releaseTxA.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void task4BlindPreviewSubmitCommitSafeLateExpiryAndSoleOwnerNoApproverInPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP-T4", new BigDecimal("100"));

		CountSessionView s1 = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prod, "t4-open-" + UUID.randomUUID(), null, null);
		InventoryException badPreview = assertThrows(InventoryException.class, () -> submitCount.previewDelta(
				tenant, USER_A, Set.of("inventory.count"), s1.sessionId(), new BigDecimal("-1")));
		assertEquals(HttpStatus.BAD_REQUEST, badPreview.status());
		assertFalse(badPreview.getMessage().contains("100"));

		CountPreviewResult preview = submitCount.previewDelta(
				tenant, USER_A, Set.of("inventory.count"), s1.sessionId(), new BigDecimal("95"));
		assertEquals(0, new BigDecimal("100").compareTo(preview.cutoffSystemQuantity()));
		assertEquals(0, new BigDecimal("-5").compareTo(preview.deltaQuantity()));
		assertTrue(preview.reasonRequired());

		String subKey = "t4-sub-" + UUID.randomUUID();
		CountSubmissionResult sub1 = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s1.sessionId(), subKey,
				new BigDecimal("95"), DiscrepancyReason.DAMAGED, "Vỡ chai"));
		assertTrue(sub1.newlySubmitted());
		assertEquals("COMPLETED", sub1.sessionStatus());
		assertEquals("PENDING", sub1.adjustmentStatus());
		assertNotNull(sub1.adjustmentId());
		assertFalse(activeCountLocks.isLockedForCount(tenant, prod));
		assertEquals(0, new BigDecimal("100").compareTo(queryBalances.getDetail(tenant, prod).onHandQuantity()));

		CountSubmissionResult subReplay = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s1.sessionId(), subKey,
				new BigDecimal("95"), DiscrepancyReason.DAMAGED, "Vỡ chai"));
		assertFalse(subReplay.newlySubmitted());
		assertEquals(sub1.countId(), subReplay.countId());
		assertEquals(sub1.adjustmentId(), subReplay.adjustmentId());

		// Commit-safe EXPIRED on late preview and late submit (F13) using a separate product without PENDING adj
		UUID prod2 = UUID.randomUUID();
		seedProductWithStock(tenant, prod2, "SP-T4-EXP", new BigDecimal("50"));
		CountSessionView s2 = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prod2, "t4-open2-" + UUID.randomUUID(), null, null);
		TestClockConfig.NOW.set(s2.expiresAt());
		InventoryException latePrevEx = assertThrows(InventoryException.class, () -> submitCount.previewDelta(
				tenant, USER_A, Set.of("inventory.count"), s2.sessionId(), new BigDecimal("49")));
		assertEquals("SESSION_EXPIRED", latePrevEx.code());
		assertEquals("EXPIRED", jdbc.queryForObject(
				"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s2.sessionId()));
		assertFalse(activeCountLocks.isLockedForCount(tenant, prod2));

		TestClockConfig.NOW.set(Instant.parse("2026-12-15T10:00:00Z"));
		CountSessionView s3 = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prod2, "t4-open3-" + UUID.randomUUID(), null, null);
		TestClockConfig.NOW.set(s3.expiresAt());
		InventoryException lateSubEx = assertThrows(InventoryException.class, () -> submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s3.sessionId(), "t4-late-sub-" + UUID.randomUUID(),
				new BigDecimal("50"), null, null)));
		assertEquals("SESSION_EXPIRED", lateSubEx.code());
		assertEquals("EXPIRED", jdbc.queryForObject(
				"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s3.sessionId()));

		// Sole owner with no other approver -> completes count without creating adjustment request
		TestClockConfig.NOW.set(Instant.parse("2026-12-15T11:00:00Z"));
		when(approverDirectory.checkOtherOwnerApprover(tenant, OWNER)).thenReturn(new ApproverAvailability.NoneFound());
		CountSessionView sOwner = openSession.open(
				tenant, OWNER, Set.of("inventory.count"), prod2, "t4-owner-" + UUID.randomUUID(), null, null);
		CountSubmissionResult ownerRes = submitCount.submit(new SubmitCommand(
				tenant, OWNER, true, Set.of("inventory.count"), sOwner.sessionId(), "t4-owner-sub-" + UUID.randomUUID(),
				new BigDecimal("48"), DiscrepancyReason.LOST, "Thất thoát"));
		assertNull(ownerRes.adjustmentId());
		assertEquals("NO_OTHER_OWNER_APPROVER", ownerRes.approvalBlockedReason());
		assertEquals("COMPLETED", ownerRes.sessionStatus());
	}

	@Test
	void task5ApproveAfterSaleRejectWithdrawRecountAndConcurrentRacesInPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prodA = UUID.randomUUID();
		UUID prodB = UUID.randomUUID();
		seedProductWithStock(tenant, prodA, "SP-T5A", new BigDecimal("100"));
		seedProductWithStock(tenant, prodB, "SP-T5B", new BigDecimal("4"));

		// 1. Cutoff 100 -> count 95 (-5) -> sale/stock-out 10 (S=90) -> approve -> S=85 + outbox + replay
		CountSessionView sa = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodA, "t5a-open-" + UUID.randomUUID(), null, null);
		CountSubmissionResult subA = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sa.sessionId(), "t5a-sub-" + UUID.randomUUID(),
				new BigDecimal("95"), DiscrepancyReason.DAMAGED, "Hư hỏng"));

		createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, USER_B, "t5a-out-" + UUID.randomUUID(), "INTERNAL_USE", null, "Xuất 10",
				List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("10")))));
		assertEquals(0, new BigDecimal("90").compareTo(queryBalances.getDetail(tenant, prodA).onHandQuantity()));

		String appKey = "t5a-app-" + UUID.randomUUID();
		AdjustmentDecisionResult appRes = processAdjustment.approve(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), subA.adjustmentId(), appKey);
		assertEquals("APPROVED", appRes.status());
		assertEquals(0, new BigDecimal("90").compareTo(appRes.onHandBefore()));
		assertEquals(0, new BigDecimal("85").compareTo(appRes.onHandAfter()));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND product_id = ? AND movement_type = 'ADJUSTMENT'",
				Integer.class, tenant, prodA));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'STOCK_ADJUSTMENT_APPROVED'",
				Integer.class, subA.adjustmentId()));

		AdjustmentDecisionResult appReplay = processAdjustment.approve(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), subA.adjustmentId(), appKey);
		assertTrue(appReplay.replayed());
		assertEquals(appRes.transactionId(), appReplay.transactionId());

		// 2. Below reserved (S=4, R=3, delta=-2) -> self-approval 403, other owner 409, reject & recount chain
		jdbc.update(
				"UPDATE inventory_balances SET reserved_quantity = 3.000 WHERE tenant_id = ? AND product_id = ?",
				tenant, prodB);
		CountSessionView sb1 = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodB, "t5b-open1-" + UUID.randomUUID(), null, null);
		CountSubmissionResult subB1 = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sb1.sessionId(), "t5b-sub1-" + UUID.randomUUID(),
				new BigDecimal("2"), DiscrepancyReason.LOST, "Thiếu 2"));

		InventoryException selfEx = assertThrows(InventoryException.class, () -> processAdjustment.approve(
				tenant, USER_A, true, Set.of("inventory.adjust.approve"), subB1.adjustmentId(), "self-app"));
		assertEquals("SELF_APPROVAL_FORBIDDEN", selfEx.code());

		InventoryException belowResEx = assertThrows(InventoryException.class, () -> processAdjustment.approve(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), subB1.adjustmentId(), "below-res"));
		assertEquals("ADJUSTMENT_BELOW_RESERVED", belowResEx.code());
		assertEquals("PENDING", jdbc.queryForObject(
				"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, subB1.adjustmentId()));

		AdjustmentDecisionResult rejRes = processAdjustment.reject(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), subB1.adjustmentId(), "Đếm lại giúp anh", "rej-1");
		assertEquals("REJECTED", rejRes.status());

		// Recount linked to REJECTED adjustment records supersedes_id & recount_of_count_id (SC13)
		CountSessionView sbRecount = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodB, "t5b-recount-" + UUID.randomUUID(),
				subB1.adjustmentId(), null);
		assertEquals(subB1.countId(), sbRecount.recountOfCountId());
		CountSubmissionResult subB2 = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sbRecount.sessionId(), "t5b-sub2-" + UUID.randomUUID(),
				new BigDecimal("4"), null, null));
		assertEquals(subB1.countId(), jdbc.queryForObject(
				"SELECT recount_of_count_id FROM stock_counts WHERE count_id = ?", UUID.class, subB2.countId()));
		assertEquals(subB1.adjustmentId(), jdbc.queryForObject(
				"SELECT recount_of_adjustment_id FROM stock_counts WHERE count_id = ?", UUID.class, subB2.countId()));

		// 3. Concurrent Postgres lock races: Approve vs Withdraw on SAME PENDING adjustment -> strictly 1 winner
		UUID prodRace = UUID.randomUUID();
		seedProductWithStock(tenant, prodRace, "SP-T5RACE", new BigDecimal("50"));
		CountSessionView sRace = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodRace, "race-open-" + UUID.randomUUID(), null, null);
		CountSubmissionResult subRace = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sRace.sessionId(), "race-sub-" + UUID.randomUUID(),
				new BigDecimal("45"), DiscrepancyReason.DAMAGED, "Hỏng 5"));

		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch go = new CountDownLatch(1);
		try {
			Future<Object> fApprove = pool.submit(() -> {
				go.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(
							tenant, OWNER, true, Set.of("inventory.adjust.approve"), subRace.adjustmentId(),
							"race-app-" + UUID.randomUUID());
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fWithdraw = pool.submit(() -> {
				go.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.withdraw(
							tenant, USER_A, Set.of("inventory.count"), subRace.adjustmentId(), "Nhầm số",
							"race-wdr-" + UUID.randomUUID());
				} catch (Exception ex) {
					return ex;
				}
			});
			go.countDown();

			Object r1 = fApprove.get(10, TimeUnit.SECONDS);
			Object r2 = fWithdraw.get(10, TimeUnit.SECONDS);
			int okCount = (r1 instanceof AdjustmentDecisionResult ? 1 : 0) + (r2 instanceof AdjustmentDecisionResult ? 1 : 0);
			assertEquals(1, okCount, "Strictly ONE of parallel Approve vs Withdraw may win");
			InventoryException loser = r1 instanceof InventoryException ? (InventoryException) r1 : (InventoryException) r2;
			assertEquals("ALREADY_DECIDED", loser.code());

			String finalAdjStatus = jdbc.queryForObject(
					"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, subRace.adjustmentId());
			int adjLedgerRows = jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND product_id = ? AND movement_type = 'ADJUSTMENT'",
					Integer.class, tenant, prodRace);
			if ("APPROVED".equals(finalAdjStatus)) {
				assertEquals(1, adjLedgerRows);
				assertEquals(0, new BigDecimal("45").compareTo(queryBalances.getDetail(tenant, prodRace).onHandQuantity()));
			} else {
				assertEquals("WITHDRAWN", finalAdjStatus);
				assertEquals(0, adjLedgerRows);
				assertEquals(0, new BigDecimal("50").compareTo(queryBalances.getDetail(tenant, prodRace).onHandQuantity()));
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void task6QueriesRbacOverdueBoundaryBlindPrivacyPosStatusAndD805LookupIsolationInPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prodOpen = UUID.randomUUID();
		UUID prodPendingNeg = UUID.randomUUID();
		seedProductWithStock(tenant, prodOpen, "SP-T6-OPEN", new BigDecimal("25"));
		seedProductWithStock(tenant, prodPendingNeg, "SP-T6-NEG", new BigDecimal("30"));

		Instant baseTime = Instant.parse("2026-12-10T00:00:00Z");
		TestClockConfig.NOW.set(baseTime);

		// Pending negative adjustment created at baseTime
		String openNegKey = "t6-open-neg-" + UUID.randomUUID();
		CountSessionView sNeg = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodPendingNeg, openNegKey, null, null);
		String subNegKey = "t6-sub-neg-" + UUID.randomUUID();
		CountSubmissionResult resNeg = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sNeg.sessionId(), subNegKey,
				new BigDecimal("27"), DiscrepancyReason.DAMAGED, "Bẹp hộp"));

		// Active OPEN session by USER_A on prodOpen
		String openActKey = "t6-open-act-" + UUID.randomUUID();
		CountSessionView sOpen = openSession.open(
				tenant, USER_A, Set.of("inventory.count"), prodOpen, openActKey, null, null);

		// Blind count privacy: OPEN detail omits system/actual/delta
		var openDetail = queryStockCounts.getSessionDetail(
				tenant, USER_A, false, Set.of("inventory.count", "inventory.history.read"), sOpen.sessionId());
		assertEquals("OPEN", openDetail.status());
		assertNull(openDetail.systemQuantity());
		assertNull(openDetail.actualQuantity());
		assertNull(openDetail.deltaQuantity());

		// Active session lock & POS count-status while OPEN before expiry (baseTime + 60s)
		TestClockConfig.NOW.set(baseTime.plusSeconds(60));
		assertTrue(queryBalances.getDetail(tenant, prodOpen).activeCountLocked());
		assertTrue(queryBalances.getDetail(tenant, prodPendingNeg).hasPendingNegativeAdjustment());
		Map<UUID, Instant> expiries = stockCountQueryStore.findActiveCountExpiries(tenant, List.of(prodOpen, prodPendingNeg));
		assertEquals(sOpen.expiresAt(), expiries.get(prodOpen));
		assertNull(expiries.get(prodPendingNeg));
		Set<UUID> negProds = balanceStore.findPendingNegativeAdjustmentProductIds(tenant, List.of(prodOpen, prodPendingNeg));
		assertTrue(negProds.contains(prodPendingNeg));
		assertFalse(negProds.contains(prodOpen));

		// Overdue boundary: exactly 72h00m00s -> NOT overdue; 72h01m00s -> OVERDUE (SC12)
		TestClockConfig.NOW.set(baseTime.plusSeconds(72 * 3600L));
		assertFalse(queryStockCounts.getAdjustmentDetail(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), resNeg.adjustmentId()).isOverdue());
		TestClockConfig.NOW.set(baseTime.plusSeconds(72 * 3600L + 60));
		var overdueDetail = queryStockCounts.getAdjustmentDetail(
				tenant, OWNER, true, Set.of("inventory.adjust.approve"), resNeg.adjustmentId());
		assertTrue(overdueDetail.isOverdue());
		assertEquals(0, new BigDecimal("30").compareTo(overdueDetail.currentOnHand()));
		assertEquals(0, new BigDecimal("27").compareTo(overdueDetail.projectedOnHand()));

		// Staff Binh CANNOT access An's session, adjustment, or operations (D8-05, SC17, V2-05)
		assertThrows(InventoryException.class, () -> queryStockCounts.getSessionDetail(
				tenant, USER_B, false, Set.of("inventory.count", "inventory.history.read"), sOpen.sessionId()));
		assertThrows(InventoryException.class, () -> queryStockCounts.getAdjustmentDetail(
				tenant, USER_B, false, Set.of("inventory.history.read"), resNeg.adjustmentId()));
		assertEquals(0, queryStockCounts.listSessions(
				tenant, USER_B, false, Set.of("inventory.count", "inventory.history.read"), null, null, 0, 20).totalElements());
		assertEquals(0, queryStockCounts.listAdjustments(
				tenant, USER_B, false, Set.of("inventory.history.read"), null, null, 0, 20).totalElements());

		assertTrue(operationLookup.findPublicByKey(
				tenant, "OPEN_COUNT_SESSION", openActKey, USER_B, false, Set.of("inventory.count")).isEmpty());
		assertTrue(operationLookup.findPublicByKey(
				tenant, "SUBMIT_COUNT", subNegKey, USER_B, false, Set.of("inventory.count")).isEmpty());
		assertThrows(InventoryException.class, () -> operationLookup.findPublicByKey(
				tenant, "APPROVE_ADJUSTMENT", "any-key", USER_A, false, Set.of("inventory.count")));
		assertThrows(InventoryException.class, () -> operationLookup.findPublicByKey(
				tenant, "REJECT_ADJUSTMENT", "any-key", USER_A, false, Set.of("inventory.count")));

		// Owner sees full tenant operations & overdue session no longer active past expiresAt
		assertTrue(operationLookup.findPublicByKey(
				tenant, "SUBMIT_COUNT", subNegKey, OWNER, true,
				Set.of("inventory.count", "inventory.adjust.approve")).isPresent());
		assertFalse(queryBalances.getDetail(tenant, prodOpen).activeCountLocked());
		assertTrue(stockCountQueryStore.findActiveCountExpiries(tenant, List.of(prodOpen)).isEmpty());
	}
}
