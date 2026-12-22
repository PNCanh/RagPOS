package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.ragpos.inventory_service.adapter.out.persistence.JdbcActiveCountLockChecker;
import com.ragpos.inventory_service.adapter.out.persistence.JdbcStockCountStore;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.command.CompensateStockTransaction;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.ManageCountSession;
import com.ragpos.inventory_service.application.command.ManageThreshold;
import com.ragpos.inventory_service.application.command.OpenCountSession;
import com.ragpos.inventory_service.application.command.ProcessAdjustmentRequest;
import com.ragpos.inventory_service.application.command.SubmitCountResult;
import com.ragpos.inventory_service.application.command.SubmitCountResult.SubmitCommand;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SubmitOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SubmitPersistenceCommand;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory.ApproverAvailability;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryStockCounts;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;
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
    @Autowired private com.ragpos.inventory_service.application.command.ManageReservations reservations;
    @Autowired private com.ragpos.inventory_service.application.command.ManageReturnReceipts receipts;
    @MockitoBean private com.ragpos.inventory_service.application.port.out.ReturnSalesPort sales;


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
	private ManageThreshold manageThreshold;

	@Autowired
	private JdbcClient jdbcClient;

	@Autowired
	private OperationRequestSupport operationRequestSupport;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private ReturnIncidentLinkPort returnIncidentLinkPort;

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

		// Reject unknown incident IDs
		UUID fakeIncident = UUID.randomUUID();
		assertEquals("INVALID_RETURN_INCIDENT",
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
					INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, price_verification_status, requires_reconciliation, expires_at)
					VALUES (?, ?, ?, 'ACTIVE', 'VERIFIED', true, now() + interval '10 minutes')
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
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), opened.sessionId(), "ext-race-" + UUID.randomUUID());
				} catch (Exception ex) {
					return ex;
				}
			});

			// D9-04: Query pg_stat_activity directly for ANY active session waiting on holderPid (no standalone pre-TX PID assumption).
			boolean extendWaitedOnBalance = false;
			long blockDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < blockDeadline) {
				Boolean blocked = jdbc.queryForObject("""
						SELECT EXISTS (
						    SELECT 1
						    FROM pg_stat_activity
						    WHERE pid <> ?
						      AND state = 'active'
						      AND ? = ANY(pg_blocking_pids(pid))
						      AND query ILIKE '%inventory_balances%'
						)
						""", Boolean.class, holderPid.get(), holderPid.get());
				if (Boolean.TRUE.equals(blocked)) {
					extendWaitedOnBalance = true;
					break;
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
	void posRejectsEntireCartDuringCountButPendingReductionDoesNotReduceAvailable() {
		UUID tenant = UUID.randomUUID(), counted = UUID.randomUUID(), other = UUID.randomUUID();
		seedProductWithStock(tenant, counted, "SP000038", BigDecimal.TEN);
		seedProductWithStock(tenant, other, "SP000035", BigDecimal.TEN);
		var session = openSession.open(tenant, USER_A, Set.of("inventory.count"), counted, "pos-open", null, null);
		var line = new ReservationStore.ReservationLine(UUID.randomUUID(), counted, BigDecimal.valueOf(3),
				"cai", 0, BigDecimal.valueOf(10000), null);
		var second = new ReservationStore.ReservationLine(UUID.randomUUID(), other, BigDecimal.ONE,
				"cai", 0, BigDecimal.valueOf(10000), null);
		var locked = assertThrows(InventoryException.class, () -> reservations.reserve(tenant, USER_A,
				"order-service", UUID.randomUUID().toString(),
				new ManageReservations.ReserveRequest(UUID.randomUUID(), List.of(second, line))));
		assertTrue(locked.lineErrors().stream().anyMatch(e -> "PRODUCT_COUNT_IN_PROGRESS".equals(e.code())));
		for (UUID id : List.of(counted, other)) {
			assertEquals(0, queryBalances.getDetail(tenant, id).reservedQuantity().signum());
			assertEquals(0, queryBalances.getDetail(tenant, id).availableQuantity().compareTo(BigDecimal.TEN));
		}
		submitCount.submit(new SubmitCommand(tenant, USER_A, false, Set.of("inventory.count"), session.sessionId(),
				"pos-submit", BigDecimal.valueOf(8), DiscrepancyReason.DAMAGED, "Hỏng hai hộp"));
		reservations.reserve(tenant, USER_A, "order-service", UUID.randomUUID().toString(),
				new ManageReservations.ReserveRequest(UUID.randomUUID(), List.of(line)));
		var balance = queryBalances.getDetail(tenant, counted);
		assertTrue(balance.hasPendingNegativeAdjustment());
		assertEquals(0, balance.onHandQuantity().compareTo(BigDecimal.TEN));
		assertEquals(0, balance.reservedQuantity().compareTo(BigDecimal.valueOf(3)));
		assertEquals(0, balance.availableQuantity().compareTo(BigDecimal.valueOf(7)));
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

	@Test
	void d901EnforcesRecountOwnershipStatusTenantProductAndWithdrawConcurrencyInPostgres() throws Exception {
		UUID tenant1 = UUID.randomUUID();
		UUID tenant2 = UUID.randomUUID();
		UUID prodRej = UUID.randomUUID();
		UUID prodWdr = UUID.randomUUID();
		UUID prodApp = UUID.randomUUID();
		UUID prodPend = UUID.randomUUID();
		UUID prodOther = UUID.randomUUID();
		seedProductWithStock(tenant1, prodRej, "SP-D901-REJ", new BigDecimal("20"));
		seedProductWithStock(tenant1, prodWdr, "SP-D901-WDR", new BigDecimal("20"));
		seedProductWithStock(tenant1, prodApp, "SP-D901-APP", new BigDecimal("20"));
		seedProductWithStock(tenant1, prodPend, "SP-D901-PND", new BigDecimal("20"));
		seedProductWithStock(tenant1, prodOther, "SP-D901-OTH", new BigDecimal("20"));
		seedProductWithStock(tenant2, prodRej, "SP-D901-T2", new BigDecimal("20"));

		// 1. Create REJECTED, WITHDRAWN, APPROVED, PENDING adjustments owned by USER_A
		CountSessionView sRej = openSession.open(tenant1, USER_A, Set.of("inventory.count"), prodRej, "d901-o-rej", null, null);
		CountSubmissionResult subRej = submitCount.submit(new SubmitCommand(
				tenant1, USER_A, false, Set.of("inventory.count"), sRej.sessionId(), "d901-s-rej",
				new BigDecimal("18"), DiscrepancyReason.DAMAGED, "Hỏng"));
		processAdjustment.reject(tenant1, OWNER, true, Set.of("inventory.adjust.approve"), subRej.adjustmentId(), "Đếm lại", "d901-rj");

		CountSessionView sWdr = openSession.open(tenant1, USER_A, Set.of("inventory.count"), prodWdr, "d901-o-wdr", null, null);
		CountSubmissionResult subWdr = submitCount.submit(new SubmitCommand(
				tenant1, USER_A, false, Set.of("inventory.count"), sWdr.sessionId(), "d901-s-wdr",
				new BigDecimal("19"), DiscrepancyReason.DAMAGED, "Hỏng"));
		processAdjustment.withdraw(tenant1, USER_A, Set.of("inventory.count"), subWdr.adjustmentId(), "Nhập nhầm", "d901-wd");

		CountSessionView sApp = openSession.open(tenant1, USER_A, Set.of("inventory.count"), prodApp, "d901-o-app", null, null);
		CountSubmissionResult subApp = submitCount.submit(new SubmitCommand(
				tenant1, USER_A, false, Set.of("inventory.count"), sApp.sessionId(), "d901-s-app",
				new BigDecimal("21"), DiscrepancyReason.WRONG_RECORD, "Dư"));
		processAdjustment.approve(tenant1, OWNER, true, Set.of("inventory.adjust.approve"), subApp.adjustmentId(), "d901-ap");

		CountSessionView sPend = openSession.open(tenant1, USER_A, Set.of("inventory.count"), prodPend, "d901-o-pnd", null, null);
		CountSubmissionResult subPend = submitCount.submit(new SubmitCommand(
				tenant1, USER_A, false, Set.of("inventory.count"), sPend.sessionId(), "d901-s-pnd",
				new BigDecimal("17"), DiscrepancyReason.LOST, "Thiếu"));

		// Cross-actor same tenant (USER_B -> USER_A REJECTED/APPROVED) MUST return 403 without disclosing status
		String kFail1 = "d901-fail-b-" + UUID.randomUUID();
		InventoryException bEx = assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_B, Set.of("inventory.count"), prodRej, kFail1, subRej.adjustmentId(), null));
		assertEquals(HttpStatus.FORBIDDEN, bEx.status());
		InventoryException bAppEx = assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_B, Set.of("inventory.count"), prodApp, "d901-fail-b2", subApp.adjustmentId(), null));
		assertEquals(HttpStatus.FORBIDDEN, bAppEx.status());

		// Owner cannot recount staff's adjustment either (SC04/SC17 actor ownership)
		InventoryException ownerRecountEx = assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, OWNER, Set.of("inventory.count"), prodRej, "d901-fail-own", subRej.adjustmentId(), null));
		assertEquals(HttpStatus.FORBIDDEN, ownerRecountEx.status());

		// Cross-tenant, cross-product, nonexistent -> 404 ADJUSTMENT_NOT_FOUND
		assertEquals("ADJUSTMENT_NOT_FOUND", assertThrows(InventoryException.class, () -> openSession.open(
				tenant2, USER_A, Set.of("inventory.count"), prodRej, "d901-fail-t2", subRej.adjustmentId(), null)).code());
		assertEquals("ADJUSTMENT_NOT_FOUND", assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodOther, "d901-fail-p2", subRej.adjustmentId(), null)).code());
		assertEquals("ADJUSTMENT_NOT_FOUND", assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodOther, "d901-fail-404", UUID.randomUUID(), null)).code());

		// Same requester recounting APPROVED or PENDING -> rejected cleanly, no fake session or SUCCEEDED operation
		assertEquals("RECOUNT_NOT_ALLOWED_FOR_APPROVED", assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodApp, "d901-fail-app", subApp.adjustmentId(), null)).code());
		assertThrows(InventoryException.class, () -> openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodPend, "d901-fail-pnd", subPend.adjustmentId(), null));
		assertTrue(operationLookup.findPublicByKey(
				tenant1, "OPEN_COUNT_SESSION", kFail1, USER_B, false, Set.of("inventory.count")).isEmpty());
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM stock_count_sessions WHERE tenant_id = ? AND status = 'OPEN'",
				Integer.class, tenant1));

		// Requester recounting REJECTED -> succeeds + supersedes_id chain on new adjustment
		CountSessionView rRej = openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodRej, "d901-ok-rej", subRej.adjustmentId(), null);
		assertEquals(subRej.adjustmentId(), rRej.recountOfAdjustmentId());
		assertEquals(subRej.countId(), rRej.recountOfCountId());
		CountSubmissionResult subRej2 = submitCount.submit(new SubmitCommand(
				tenant1, USER_A, false, Set.of("inventory.count"), rRej.sessionId(), "d901-sub-rej2",
				new BigDecimal("19"), DiscrepancyReason.DAMAGED, "Xác nhận lại"));
		assertEquals(subRej.adjustmentId(), jdbc.queryForObject(
				"SELECT supersedes_id FROM stock_adjustment_requests WHERE adjustment_id = ?",
				UUID.class, subRej2.adjustmentId()));

		// Requester recounting WITHDRAWN -> succeeds cleanly
		CountSessionView rWdr = openSession.open(
				tenant1, USER_A, Set.of("inventory.count"), prodWdr, "d901-ok-wdr", subWdr.adjustmentId(), null);
		assertEquals(subWdr.countId(), rWdr.recountOfCountId());
		manageSession.cancel(tenant1, USER_A, false, Set.of("inventory.count"), rWdr.sessionId(), null, "d901-cancel-wdr");

		// Concurrent Withdraw vs Open recount on prodPend -> zero deadlock, valid serialized state
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch go = new CountDownLatch(1);
		try {
			Future<Object> fWithdraw = pool.submit(() -> {
				go.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.withdraw(
							tenant1, USER_A, Set.of("inventory.count"), subPend.adjustmentId(), "Rút gấp", "d901-race-wd");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fOpenRecount = pool.submit(() -> {
				go.await(5, TimeUnit.SECONDS);
				try {
					return openSession.open(
							tenant1, USER_A, Set.of("inventory.count"), prodPend, "d901-race-op", subPend.adjustmentId(), null);
				} catch (Exception ex) {
					return ex;
				}
			});
			go.countDown();
			Object wOut = fWithdraw.get(10, TimeUnit.SECONDS);
			Object oOut = fOpenRecount.get(10, TimeUnit.SECONDS);
			assertInstanceOf(AdjustmentDecisionResult.class, wOut);
			assertEquals("WITHDRAWN", jdbc.queryForObject(
					"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, subPend.adjustmentId()));
			if (oOut instanceof CountSessionView v) {
				assertEquals(subPend.adjustmentId(), v.recountOfAdjustmentId());
			} else {
				assertInstanceOf(InventoryException.class, oOut);
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_count_sessions WHERE tenant_id = ? AND recount_of_adjustment_id = ?",
						Integer.class, tenant1, subPend.adjustmentId()));
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void d902MapsExactResourceIdPerOperationTypeAndPreservesPhase1ContractsInPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP-D902", new BigDecimal("20"));

		// Phase 1 operations: STOCK_IN, STOCK_OUT, COMPENSATE_STOCK, UPDATE_THRESHOLD
		String kIn = "d902-in-" + UUID.randomUUID();
		var inRes = createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, USER_A, kIn, "NEW_PURCHASE", null, "NCC A", "Nhập",
				List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("5")))));
		String kOut = "d902-out-" + UUID.randomUUID();
		var outRes = createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, USER_A, kOut, "INTERNAL_USE", null, "Xuất",
				List.of(new CreateStockOutVoucher.LineInput(prod, new BigDecimal("2")))));
		String kComp = "d902-cmp-" + UUID.randomUUID();
		var compRes = compensateStock.execute(new CompensateStockTransaction.Command(
				tenant, OWNER, true, outRes.lines().getFirst().transactionId(), kComp,
				new BigDecimal("1"), "WRONG_QUANTITY", "Nhập dư"));
		String kThr = "d902-thr-" + UUID.randomUUID();
		manageThreshold.update(tenant, OWNER, true, prod, kThr, new BigDecimal("3"));

		assertEquals(inRes.voucherId(), operationLookup.findPublicByKey(
				tenant, "STOCK_IN", kIn, USER_A, false, Set.of("inventory.stock_in")).orElseThrow().resourceId());
		assertEquals(outRes.voucherId(), operationLookup.findPublicByKey(
				tenant, "STOCK_OUT", kOut, USER_A, false, Set.of("inventory.stock_out")).orElseThrow().resourceId());
		assertEquals(compRes.compensationTransactionId(), operationLookup.findPublicByKey(
				tenant, "COMPENSATE_STOCK", kComp, OWNER, true, Set.of()).orElseThrow().resourceId());
		assertEquals(prod, operationLookup.findPublicByKey(
				tenant, "UPDATE_THRESHOLD", kThr, OWNER, true, Set.of("inventory.threshold.manage")).orElseThrow().resourceId());

		// Phase 2: OPEN, EXTEND, CANCEL -> sessionId; SUBMIT -> countId; APPROVE/REJECT/WITHDRAW -> adjustmentId (NOT countId!)
		String kOpen1 = "d902-op1-" + UUID.randomUUID();
		CountSessionView s1 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, kOpen1, null, null);
		String kExt = "d902-ext-" + UUID.randomUUID();
		manageSession.extend(tenant, USER_A, Set.of("inventory.count"), s1.sessionId(), kExt);
		String kCan = "d902-can-" + UUID.randomUUID();
		manageSession.cancel(tenant, USER_A, false, Set.of("inventory.count"), s1.sessionId(), null, kCan);

		assertEquals(s1.sessionId(), operationLookup.findPublicByKey(
				tenant, "OPEN_COUNT_SESSION", kOpen1, USER_A, false, Set.of("inventory.count")).orElseThrow().resourceId());
		assertEquals(s1.sessionId(), operationLookup.findPublicByKey(
				tenant, "EXTEND_COUNT_SESSION", kExt, USER_A, false, Set.of("inventory.count")).orElseThrow().resourceId());
		assertEquals(s1.sessionId(), operationLookup.findPublicByKey(
				tenant, "CANCEL_COUNT_SESSION", kCan, USER_A, false, Set.of("inventory.count")).orElseThrow().resourceId());

		CountSessionView s2 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "d902-op2", null, null);
		String kSubApp = "d902-sub1-" + UUID.randomUUID();
		CountSubmissionResult subApp = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s2.sessionId(), kSubApp,
				new BigDecimal("21"), DiscrepancyReason.DAMAGED, "Hỏng"));
		String kApp = "d902-app-" + UUID.randomUUID();
		processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subApp.adjustmentId(), kApp);

		assertEquals(subApp.countId(), operationLookup.findPublicByKey(
				tenant, "SUBMIT_COUNT", kSubApp, USER_A, false, Set.of("inventory.count")).orElseThrow().resourceId());
		assertEquals(subApp.adjustmentId(), operationLookup.findPublicByKey(
				tenant, "APPROVE_ADJUSTMENT", kApp, OWNER, true, Set.of("inventory.adjust.approve")).orElseThrow().resourceId());
		assertNotEquals(subApp.countId(), subApp.adjustmentId());

		CountSessionView s3 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "d902-op3", null, null);
		CountSubmissionResult subRej = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s3.sessionId(), "d902-sub2",
				new BigDecimal("20"), DiscrepancyReason.LOST, "Thiếu"));
		String kRej = "d902-rej-" + UUID.randomUUID();
		processAdjustment.reject(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subRej.adjustmentId(), "Đếm lại", kRej);
		assertEquals(subRej.adjustmentId(), operationLookup.findPublicByKey(
				tenant, "REJECT_ADJUSTMENT", kRej, OWNER, true, Set.of("inventory.adjust.approve")).orElseThrow().resourceId());

		CountSessionView s4 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "d902-op4", null, null);
		CountSubmissionResult subWdr = submitCount.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), s4.sessionId(), "d902-sub3",
				new BigDecimal("19"), DiscrepancyReason.LOST, "Nhầm"));
		String kWdr = "d902-wdr-" + UUID.randomUUID();
		processAdjustment.withdraw(tenant, USER_A, Set.of("inventory.count"), subWdr.adjustmentId(), "Rút", kWdr);
		assertEquals(subWdr.adjustmentId(), operationLookup.findPublicByKey(
				tenant, "WITHDRAW_ADJUSTMENT", kWdr, USER_A, false, Set.of("inventory.count")).orElseThrow().resourceId());

		// Cross-tenant & corrupt missing-evidence row check (D9-02)
		assertTrue(operationLookup.findPublicByKey(
				UUID.randomUUID(), "APPROVE_ADJUSTMENT", kApp, OWNER, true, Set.of("inventory.adjust.approve")).isEmpty());
		String corruptKey = "d902-corrupt-" + UUID.randomUUID();
		jdbc.update("""
				INSERT INTO operation_requests (
				    operation_id, tenant_id, operation_type, request_key, request_hash,
				    status, actor_user_id, source_service, result_data
				) VALUES (
				    gen_random_uuid(), ?, 'APPROVE_ADJUSTMENT', ?, repeat('c', 64),
				    'SUCCEEDED', ?, 'inventory-service', '{"countId":"00000000-0000-0000-0000-000000000999"}'::jsonb
				)
				""", tenant, corruptKey, OWNER);
		var corruptLookup = operationLookup.findPublicByKey(
				tenant, "APPROVE_ADJUSTMENT", corruptKey, OWNER, true, Set.of("inventory.adjust.approve")).orElseThrow();
		assertEquals("NEEDS_RECONCILIATION", corruptLookup.status());
		assertNull(corruptLookup.resourceId());
		assertEquals("MISSING_OPERATION_EVIDENCE", corruptLookup.errorCode());
	}

	@Test
	void d903IncidentLinkAtomicRollbackAndRecoveryOnRealPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		seedProductWithStock(tenant, prod, "SP-D903", new BigDecimal("15"));

		// Production ReturnIncidentLinkPort remains fail-closed
		UUID unverifiedInc = UUID.randomUUID();
		assertEquals("INVALID_RETURN_INCIDENT", assertThrows(InventoryException.class,
				() -> openSession.open(tenant, USER_A, Set.of("inventory.count"), prod, "d903-fc", null, unverifiedInc))
				.code());
		assertEquals("INCIDENT_COUNT_CONFLICT", assertThrows(InventoryException.class,
				() -> returnIncidentLinkPort.attachCompletedCount(tenant, unverifiedInc, UUID.randomUUID()))
				.code());

		// In-memory incident registry simulating Plan 07 DB/port contract
		Map<UUID, UUID> linkedCountByIncident = new ConcurrentHashMap<>();
		AtomicInteger failOnce = new AtomicInteger(1);
		ReturnIncidentLinkPort testIncidents = new ReturnIncidentLinkPort() {
			@Override
			public void validateIncidentForProduct(UUID t, UUID incId, UUID p) {
				if (!tenant.equals(t) || !prod.equals(p)) {
					throw InventoryException.notFound("RETURN_INCIDENT_NOT_FOUND", "Không tìm thấy sự cố trả hàng.");
				}
			}

			@Override
			public void attachCompletedCount(UUID t, UUID incId, UUID countId) {
				if (failOnce.getAndDecrement() > 0) {
					throw InventoryException.serviceUnavailable("INCIDENT_LINK_FAILED", "Lỗi tạm khi liên kết sự cố.");
				}
				returnIncidentLinkPort.attachCompletedCount(t,incId,countId);
                UUID existing = linkedCountByIncident.putIfAbsent(incId, countId);
				if (existing != null && !existing.equals(countId)) {
					throw InventoryException.conflict(
							"RETURN_INCIDENT_ALREADY_LINKED", "Sự cố đã gắn với kết quả kiểm kê khác.");
				}
			}
		};

		JdbcStockCountStore rawStore = new JdbcStockCountStore(
				jdbcClient,
				operationRequestSupport,
				objectMapper,
				new Clock() {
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
						return TestClockConfig.NOW.get();
					}
				},
				testIncidents);
		org.springframework.aop.framework.ProxyFactory pf = new org.springframework.aop.framework.ProxyFactory(rawStore);
		pf.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
				(org.springframework.transaction.TransactionManager) transactionManager,
				new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
		com.ragpos.inventory_service.application.port.out.StockCountStore storeWithIncidents =
				(com.ragpos.inventory_service.application.port.out.StockCountStore) pf.getProxy();
		OpenCountSession openWithInc = new OpenCountSession(storeWithIncidents, productCatalog, testIncidents, Clock.fixed(TestClockConfig.NOW.get(), ZoneOffset.UTC));
		SubmitCountResult submitWithInc = new SubmitCountResult(storeWithIncidents, approverDirectory, testIncidents);

		UUID order = UUID.randomUUID(), item = UUID.randomUUID(), ret = UUID.randomUUID(), line = UUID.randomUUID();
        stubbedCatalog.get(tenant).put(prod,new ProductSummary(prod,"SP-D903",null,"SP","cai",0,BigDecimal.TEN,"VND","ACTIVE",1L));
        var hold=reservations.reserve(tenant,USER_A,"order-service",UUID.randomUUID().toString(),new ManageReservations.ReserveRequest(
                order,java.util.List.of(new ReservationStore.ReservationLine(item,prod,BigDecimal.ONE,"cai",0,BigDecimal.TEN,1L))));
        reservations.commit(tenant,USER_A,"order-service",hold.reservationId(),new ManageReservations.CommitRequest(
                order,UUID.randomUUID(),UUID.randomUUID(),TestClockConfig.NOW.get(),
                java.util.List.of(new ReservationStore.IssueLineInput(item,prod,BigDecimal.ONE))));
        when(sales.findReturn(tenant,ret)).thenReturn(Optional.of(new ReturnSalesPort.ReturnSnapshot(ret,order,"D903","APPROVED",
                java.util.List.of(new ReturnSalesPort.ReturnLine(line,item,prod,"SP","cai",BigDecimal.ONE,BigDecimal.ZERO)),"PENDING","NONE",true)));
        var receipt=receipts.receive(tenant,USER_A,"d903-in",new ManageReturnReceipts.ReceiveRequest(ret,null,
                java.util.List.of(new ManageReturnReceipts.LineRequest(line,BigDecimal.ONE,BigDecimal.ZERO,null))));
        UUID inc1=receipts.report(tenant,USER_A,"d903-report",receipt.receiptId(),new ReturnReceiptStore.Report(
                receipt.items().getFirst().receiptItemId(),com.ragpos.inventory_service.domain.model.ReturnDiscrepancyType.WRONG_QUANTITY,
                "Kiểm tra lại")).incidentId();
		// Cancel does NOT attach incident
		CountSessionView sCan = openWithInc.open(tenant, USER_A, Set.of("inventory.count"), prod, "d903-op-can", null, inc1);
		manageSession.cancel(tenant, USER_A, false, Set.of("inventory.count"), sCan.sessionId(), null, "d903-can");
		assertNull(linkedCountByIncident.get(inc1));

		// Expired does NOT attach incident
		CountSessionView sExp = openWithInc.open(tenant, USER_A, Set.of("inventory.count"), prod, "d903-op-exp", null, inc1);
		Instant prev = TestClockConfig.NOW.get();
		TestClockConfig.NOW.set(sExp.expiresAt());
		assertEquals("SESSION_EXPIRED", assertThrows(InventoryException.class, () -> submitWithInc.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sExp.sessionId(), "d903-sub-exp",
				new BigDecimal("15"), null, null))).code());
		assertNull(linkedCountByIncident.get(inc1));
		TestClockConfig.NOW.set(prev);

		// Delta = 0 submit: first attempt fails inside TX on attach -> rolls back count/session/op cleanly; retry commits & links
		CountSessionView sOk = openWithInc.open(tenant, USER_A, Set.of("inventory.count"), prod, "d903-op-ok", null, inc1);
		String subKey = "d903-sub-ok-" + UUID.randomUUID();
		assertEquals("INCIDENT_LINK_FAILED", assertThrows(InventoryException.class, () -> submitWithInc.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sOk.sessionId(), subKey,
				new BigDecimal("15"), null, null))).code());
		assertEquals("OPEN", jdbc.queryForObject(
				"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, sOk.sessionId()));
		assertEquals(0, jdbc.queryForObject(
				"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, sOk.sessionId()));

		// Retry succeeds cleanly, links incident once, and idempotent replay succeeds while different countId is rejected
		CountSubmissionResult committed = submitWithInc.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sOk.sessionId(), subKey,
				new BigDecimal("15"), null, null));
		assertEquals(committed.countId(), linkedCountByIncident.get(inc1));
		assertEquals(1, jdbc.queryForObject(
				"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, sOk.sessionId()));

		CountSubmissionResult replay = submitWithInc.submit(new SubmitCommand(
				tenant, USER_A, false, Set.of("inventory.count"), sOk.sessionId(), subKey,
				new BigDecimal("15"), null, null));
		assertEquals(committed.countId(), replay.countId());
		assertEquals(committed.countId(), receipts.incidents(tenant,receipt.receiptId()).getFirst().linkedCountId());
        returnIncidentLinkPort.attachCompletedCount(tenant,inc1,committed.countId());
        assertEquals("INCIDENT_COUNT_CONFLICT", assertThrows(InventoryException.class,
				() -> testIncidents.attachCompletedCount(tenant, inc1, UUID.randomUUID())).code());
	}

	@Test
	void d904ConcurrencyAndRollbackAtomicityMatrixInPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			// 1. Session concurrency: Submit vs Submit (different keys) + Submit vs Cancel + Extend vs Extend
			UUID prodSub = UUID.randomUUID();
			seedProductWithStock(tenant, prodSub, "SP-D904-S", new BigDecimal("10"));
			CountSessionView sSub = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodSub, "d904-o-sub", null, null);
			CountDownLatch goSub = new CountDownLatch(1);
			Future<Object> subF1 = pool.submit(() -> {
				goSub.await(5, TimeUnit.SECONDS);
				try {
					return submitCount.submit(new SubmitCommand(
							tenant, USER_A, false, Set.of("inventory.count"), sSub.sessionId(), "d904-s1",
							new BigDecimal("9"), DiscrepancyReason.DAMAGED, "Vỡ"));
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> subF2 = pool.submit(() -> {
				goSub.await(5, TimeUnit.SECONDS);
				try {
					return submitCount.submit(new SubmitCommand(
							tenant, USER_A, false, Set.of("inventory.count"), sSub.sessionId(), "d904-s2",
							new BigDecimal("8"), DiscrepancyReason.DAMAGED, "Vỡ"));
				} catch (Exception ex) {
					return ex;
				}
			});
			goSub.countDown();
			Object rSub1 = subF1.get(10, TimeUnit.SECONDS);
			Object rSub2 = subF2.get(10, TimeUnit.SECONDS);
			assertEquals(1, (rSub1 instanceof CountSubmissionResult ? 1 : 0) + (rSub2 instanceof CountSubmissionResult ? 1 : 0));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, sSub.sessionId()));

			// Submit vs Cancel race
			UUID prodSC = UUID.randomUUID();
			seedProductWithStock(tenant, prodSC, "SP-D904-SC", new BigDecimal("10"));
			CountSessionView sSC = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodSC, "d904-o-sc", null, null);
			CountDownLatch goSC = new CountDownLatch(1);
			Future<Object> scSub = pool.submit(() -> {
				goSC.await(5, TimeUnit.SECONDS);
				try {
					return submitCount.submit(new SubmitCommand(
							tenant, USER_A, false, Set.of("inventory.count"), sSC.sessionId(), "d904-sc-s",
							new BigDecimal("10"), null, null));
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> scCan = pool.submit(() -> {
				goSC.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.cancel(tenant, OWNER, true, Set.of("inventory.count"), sSC.sessionId(), "Hủy", "d904-sc-c");
				} catch (Exception ex) {
					return ex;
				}
			});
			goSC.countDown();
			Object oSc1 = scSub.get(10, TimeUnit.SECONDS);
			Object oSc2 = scCan.get(10, TimeUnit.SECONDS);
			assertEquals(1, (oSc1 instanceof CountSubmissionResult ? 1 : 0) + (oSc2 instanceof CountSessionView ? 1 : 0));
			String scFinal = jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, sSC.sessionId());
			assertEquals("COMPLETED".equals(scFinal) ? 1 : 0, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, sSC.sessionId()));

			// 2. Adjustment concurrency: Approve vs Approve (different keys), Reject vs Withdraw, and Approve vs StockIn + StockOut
			UUID prodAdjRace = UUID.randomUUID();
			seedProductWithStock(tenant, prodAdjRace, "SP-D904-AR", new BigDecimal("30"));
			CountSessionView sAr = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodAdjRace, "d904-o-ar", null, null);
			CountSubmissionResult subAr = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), sAr.sessionId(), "d904-s-ar",
					new BigDecimal("26"), DiscrepancyReason.LOST, "Thiếu 4"));

			// Idempotency conflict: same key, different action payload -> 409 IDEMPOTENCY_CONFLICT
			processAdjustment.reject(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subAr.adjustmentId(), "Lý do 1", "d904-rej-key");
			InventoryException conflictEx = assertThrows(InventoryException.class, () -> processAdjustment.reject(
					tenant, OWNER, true, Set.of("inventory.adjust.approve"), subAr.adjustmentId(), "Lý do 2", "d904-rej-key"));
			assertEquals("IDEMPOTENCY_CONFLICT", conflictEx.code());

			// Approve vs Approve race on fresh adjustment
			CountSessionView sAr2 = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodAdjRace, "d904-o-ar2", subAr.adjustmentId(), null);
			CountSubmissionResult subAr2 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), sAr2.sessionId(), "d904-s-ar2",
					new BigDecimal("27"), DiscrepancyReason.DAMAGED, "Hỏng 3"));
			CountDownLatch goAA = new CountDownLatch(1);
			Future<Object> aa1 = pool.submit(() -> {
				goAA.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subAr2.adjustmentId(), "d904-aa1");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> aa2 = pool.submit(() -> {
				goAA.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subAr2.adjustmentId(), "d904-aa2");
				} catch (Exception ex) {
					return ex;
				}
			});
			goAA.countDown();
			Object rAa1 = aa1.get(10, TimeUnit.SECONDS);
			Object rAa2 = aa2.get(10, TimeUnit.SECONDS);
			assertEquals(1, (rAa1 instanceof AdjustmentDecisionResult ? 1 : 0) + (rAa2 instanceof AdjustmentDecisionResult ? 1 : 0));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND adjustment_id = ?",
					Integer.class, tenant, subAr2.adjustmentId()));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'STOCK_ADJUSTMENT_APPROVED'",
					Integer.class, subAr2.adjustmentId()));

			// Approve vs StockIn + StockOut concurrent serialization: S0=27, StockIn(+10), Approve(-2) -> final S must equal 35
			CountSessionView sMove = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodAdjRace, "d904-o-mv", null, null);
			CountSubmissionResult subMove = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), sMove.sessionId(), "d904-s-mv",
					new BigDecimal("25"), DiscrepancyReason.LOST, "Thiếu 2"));
			CountDownLatch goMove = new CountDownLatch(1);
			Future<Object> fAppMove = pool.submit(() -> {
				goMove.await(5, TimeUnit.SECONDS);
				return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subMove.adjustmentId(), "d904-mv-app");
			});
			Future<Object> fStockIn = pool.submit(() -> {
				goMove.await(5, TimeUnit.SECONDS);
				return createStockIn.execute(new CreateStockInVoucher.Command(
						tenant, USER_B, "d904-mv-in", "NEW_PURCHASE", null, "NCC", null,
						List.of(new CreateStockInVoucher.LineInput(prodAdjRace, new BigDecimal("10")))));
			});
			goMove.countDown();
			assertNotNull(fAppMove.get(10, TimeUnit.SECONDS));
			assertNotNull(fStockIn.get(10, TimeUnit.SECONDS));
			assertEquals(0, new BigDecimal("35").compareTo(queryBalances.getDetail(tenant, prodAdjRace).onHandQuantity()));

			// 3. Transaction rollback atomicity: mid-TX fault in outbox_events & stock_counts MUST roll back balance & session cleanly
			UUID prodRb = UUID.randomUUID();
			seedProductWithStock(tenant, prodRb, "SP-D904-RB", new BigDecimal("40"));
			CountSessionView sRb = openSession.open(tenant, USER_A, Set.of("inventory.count"), prodRb, "d904-o-rb", null, null);
			CountSubmissionResult subRb = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), sRb.sessionId(), "d904-s-rb",
					new BigDecimal("36"), DiscrepancyReason.DAMAGED, "Hỏng 4"));

			String failFunc = "pg_temp_d904_fail_" + UUID.randomUUID().toString().replace("-", "");
			jdbc.execute("CREATE OR REPLACE FUNCTION public." + failFunc + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'SIMULATED_OUTBOX_FAILURE'; END $$");
			try {
				jdbc.execute("CREATE TRIGGER trg_d904_fail BEFORE INSERT ON outbox_events FOR EACH ROW WHEN (NEW.event_type = 'STOCK_ADJUSTMENT_APPROVED') EXECUTE FUNCTION public." + failFunc + "()");
				String rbAppKey = "d904-rb-app-" + UUID.randomUUID();
				assertThrows(Exception.class, () -> processAdjustment.approve(
						tenant, OWNER, true, Set.of("inventory.adjust.approve"), subRb.adjustmentId(), rbAppKey));

				// Balance, adjustment status, stock_transactions, outbox_events, operation_requests MUST ALL remain clean/unmodified
				assertEquals(0, new BigDecimal("40").compareTo(queryBalances.getDetail(tenant, prodRb).onHandQuantity()));
				assertEquals("PENDING", jdbc.queryForObject(
						"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, subRb.adjustmentId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND adjustment_id = ?",
						Integer.class, tenant, subRb.adjustmentId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'STOCK_ADJUSTMENT_APPROVED'",
						Integer.class, subRb.adjustmentId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM operation_requests WHERE tenant_id = ? AND request_key = ?",
						Integer.class, tenant, rbAppKey));
			} finally {
				jdbc.execute("DROP TRIGGER IF EXISTS trg_d904_fail ON outbox_events");
				jdbc.execute("DROP FUNCTION IF EXISTS public." + failFunc + "()");
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void d1008ExtendedConcurrencyAndFailureRollbackMatrixInPostgres() throws Exception {
		UUID tenant = UUID.randomUUID();
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			// 1. Approve vs Reject concurrent race
			UUID pApproveReject = UUID.randomUUID();
			seedProductWithStock(tenant, pApproveReject, "SP-D1008-AR", new BigDecimal("50"));
			CountSessionView s1 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pApproveReject, "d1008-o1", null, null);
			CountSubmissionResult sub1 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s1.sessionId(), "d1008-s1",
					new BigDecimal("45"), DiscrepancyReason.DAMAGED, "Hư 5"));

			CountDownLatch goAR = new CountDownLatch(1);
			Future<Object> fApp1 = pool.submit(() -> {
				goAR.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub1.adjustmentId(), "d1008-ar-app");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fRej1 = pool.submit(() -> {
				goAR.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.reject(tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub1.adjustmentId(), "Từ chối", "d1008-ar-rej");
				} catch (Exception ex) {
					return ex;
				}
			});
			goAR.countDown();
			Object rApp1 = fApp1.get(10, TimeUnit.SECONDS);
			Object rRej1 = fRej1.get(10, TimeUnit.SECONDS);
			assertEquals(1, (rApp1 instanceof AdjustmentDecisionResult ? 1 : 0) + (rRej1 instanceof AdjustmentDecisionResult ? 1 : 0));
			String st1 = jdbc.queryForObject(
					"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, sub1.adjustmentId());
			assertTrue("APPROVED".equals(st1) || "REJECTED".equals(st1));
			assertEquals("APPROVED".equals(st1) ? 1 : 0, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND adjustment_id = ?",
					Integer.class, tenant, sub1.adjustmentId()));

			// 2. Reject vs Withdraw concurrent race
			UUID pRejWd = UUID.randomUUID();
			seedProductWithStock(tenant, pRejWd, "SP-D1008-RW", new BigDecimal("30"));
			CountSessionView s2 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pRejWd, "d1008-o2", null, null);
			CountSubmissionResult sub2 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s2.sessionId(), "d1008-s2",
					new BigDecimal("28"), DiscrepancyReason.LOST, "Thiếu 2"));

			CountDownLatch goRW = new CountDownLatch(1);
			Future<Object> fRej2 = pool.submit(() -> {
				goRW.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.reject(tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub2.adjustmentId(), "Không hợp lệ", "d1008-rw-rej");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fWd2 = pool.submit(() -> {
				goRW.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.withdraw(tenant, USER_A, Set.of("inventory.count"), sub2.adjustmentId(), "Đếm lại", "d1008-rw-wd");
				} catch (Exception ex) {
					return ex;
				}
			});
			goRW.countDown();
			Object rRej2 = fRej2.get(10, TimeUnit.SECONDS);
			Object rWd2 = fWd2.get(10, TimeUnit.SECONDS);
			assertEquals(1, (rRej2 instanceof AdjustmentDecisionResult ? 1 : 0) + (rWd2 instanceof AdjustmentDecisionResult ? 1 : 0));
			String st2 = jdbc.queryForObject(
					"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, sub2.adjustmentId());
			assertTrue("REJECTED".equals(st2) || "WITHDRAWN".equals(st2));
			assertEquals(0, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND adjustment_id = ?",
					Integer.class, tenant, sub2.adjustmentId()));

			// 3. Approve vs Withdraw concurrent race
			UUID pAppWd = UUID.randomUUID();
			seedProductWithStock(tenant, pAppWd, "SP-D1008-AW", new BigDecimal("30"));
			CountSessionView s3 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pAppWd, "d1008-o3", null, null);
			CountSubmissionResult sub3 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s3.sessionId(), "d1008-s3",
					new BigDecimal("26"), DiscrepancyReason.WRONG_RECORD, "Sai số liệu"));

			CountDownLatch goAW = new CountDownLatch(1);
			Future<Object> fApp3 = pool.submit(() -> {
				goAW.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub3.adjustmentId(), "d1008-aw-app");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fWd3 = pool.submit(() -> {
				goAW.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.withdraw(tenant, USER_A, Set.of("inventory.count"), sub3.adjustmentId(), "Hủy nhầm", "d1008-aw-wd");
				} catch (Exception ex) {
					return ex;
				}
			});
			goAW.countDown();
			Object rApp3 = fApp3.get(10, TimeUnit.SECONDS);
			Object rWd3 = fWd3.get(10, TimeUnit.SECONDS);
			assertEquals(1, (rApp3 instanceof AdjustmentDecisionResult ? 1 : 0) + (rWd3 instanceof AdjustmentDecisionResult ? 1 : 0));
			String st3 = jdbc.queryForObject(
					"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, sub3.adjustmentId());
			assertTrue("APPROVED".equals(st3) || "WITHDRAWN".equals(st3));
			assertEquals("APPROVED".equals(st3) ? 1 : 0, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_transactions WHERE tenant_id = ? AND adjustment_id = ?",
					Integer.class, tenant, sub3.adjustmentId()));

			// 4. Approve vs StockOut concurrent serialization:
			// 4a. Sufficient available balance (S0=20, R=0, Approve -3 + StockOut -5 -> final S=12, no lost update)
			UUID pAppOut = UUID.randomUUID();
			seedProductWithStock(tenant, pAppOut, "SP-D1008-AO", new BigDecimal("20"));
			CountSessionView s4 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pAppOut, "d1008-o4", null, null);
			CountSubmissionResult sub4 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s4.sessionId(), "d1008-s4",
					new BigDecimal("17"), DiscrepancyReason.LOST, "Thiếu 3"));

			CountDownLatch goAO = new CountDownLatch(1);
			Future<Object> fApp4 = pool.submit(() -> {
				goAO.await(5, TimeUnit.SECONDS);
				return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub4.adjustmentId(), "d1008-ao-app");
			});
			Future<Object> fOut4 = pool.submit(() -> {
				goAO.await(5, TimeUnit.SECONDS);
				return createStockOut.execute(new CreateStockOutVoucher.Command(
						tenant, USER_B, "d1008-ao-out", "INTERNAL_USE", null, "Xuất nội bộ",
						List.of(new CreateStockOutVoucher.LineInput(pAppOut, new BigDecimal("5")))));
			});
			goAO.countDown();
			assertNotNull(fApp4.get(10, TimeUnit.SECONDS));
			assertNotNull(fOut4.get(10, TimeUnit.SECONDS));
			assertEquals(0, new BigDecimal("12").compareTo(queryBalances.getDetail(tenant, pAppOut).onHandQuantity()));

			// 4b. Tight reserve contention (S=20, R=10, delta=-8 vs StockOut -5 -> combined -13 < R=10 so at most 1 succeeds, S >= R always holds!)
			UUID pTight = UUID.randomUUID();
			seedProductWithStock(tenant, pTight, "SP-D1008-AOT", new BigDecimal("20"));
			CountSessionView sTight = openSession.open(tenant, USER_A, Set.of("inventory.count"), pTight, "d1008-ot", null, null);
			CountSubmissionResult subTight = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), sTight.sessionId(), "d1008-st",
					new BigDecimal("12"), DiscrepancyReason.LOST, "Thiếu 8"));
			jdbc.update("UPDATE inventory_balances SET reserved_quantity = 10 WHERE tenant_id = ? AND product_id = ?", tenant, pTight);

			CountDownLatch goTight = new CountDownLatch(1);
			Future<Object> fAppTight = pool.submit(() -> {
				goTight.await(5, TimeUnit.SECONDS);
				try {
					return processAdjustment.approve(tenant, OWNER, true, Set.of("inventory.adjust.approve"), subTight.adjustmentId(), "d1008-aot-app");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fOutTight = pool.submit(() -> {
				goTight.await(5, TimeUnit.SECONDS);
				try {
					return createStockOut.execute(new CreateStockOutVoucher.Command(
							tenant, USER_B, "d1008-aot-out", "INTERNAL_USE", null, "Xuất nội bộ",
							List.of(new CreateStockOutVoucher.LineInput(pTight, new BigDecimal("5")))));
				} catch (Exception ex) {
					return ex;
				}
			});
			goTight.countDown();
			Object rAppTight = fAppTight.get(10, TimeUnit.SECONDS);
			Object rOutTight = fOutTight.get(10, TimeUnit.SECONDS);
			var tightBal = queryBalances.getDetail(tenant, pTight);
			assertTrue(tightBal.onHandQuantity().compareTo(tightBal.reservedQuantity()) >= 0);
			assertTrue(!(rAppTight instanceof AdjustmentDecisionResult) || !(rOutTight instanceof VoucherResult),
					"Both concurrent -8 and -5 cannot both commit when S=20, R=10");

			// 5. Submit vs Scheduler expiry race
			UUID pSubExp = UUID.randomUUID();
			seedProductWithStock(tenant, pSubExp, "SP-D1008-SE", new BigDecimal("25"));
			Instant tBase = TestClockConfig.NOW.get();
			CountSessionView s5 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pSubExp, "d1008-o5", null, null);
			TestClockConfig.NOW.set(tBase.plusSeconds(16 * 60L));

			CountDownLatch goSE = new CountDownLatch(1);
			Future<Object> fSub5 = pool.submit(() -> {
				goSE.await(5, TimeUnit.SECONDS);
				try {
					return submitCount.submit(new SubmitCommand(
							tenant, USER_A, false, Set.of("inventory.count"), s5.sessionId(), "d1008-s5",
							new BigDecimal("24"), DiscrepancyReason.LOST, "Thiếu 1"));
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Integer> fExp5 = pool.submit(() -> {
				goSE.await(5, TimeUnit.SECONDS);
				return manageSession.expireOverdueSessions(50);
			});
			goSE.countDown();
			Object rSub5 = fSub5.get(10, TimeUnit.SECONDS);
			fExp5.get(10, TimeUnit.SECONDS);
			String st5 = jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s5.sessionId());
			if ("COMPLETED".equals(st5)) {
				assertInstanceOf(CountSubmissionResult.class, rSub5);
				assertEquals(1, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s5.sessionId()));
			} else {
				assertEquals("EXPIRED", st5);
				assertInstanceOf(InventoryException.class, rSub5);
				assertEquals("SESSION_EXPIRED", ((InventoryException) rSub5).code());
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s5.sessionId()));
			}

			// 6. Extend vs Cancel race
			TestClockConfig.NOW.set(tBase.plusSeconds(17 * 60L));
			UUID pExtCan = UUID.randomUUID();
			seedProductWithStock(tenant, pExtCan, "SP-D1008-EC", new BigDecimal("15"));
			CountSessionView s6 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pExtCan, "d1008-o6", null, null);
			CountDownLatch goEC = new CountDownLatch(1);
			Future<Object> fExt6 = pool.submit(() -> {
				goEC.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), s6.sessionId(), "d1008-ec-ext");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Object> fCan6 = pool.submit(() -> {
				goEC.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.cancel(tenant, USER_A, false, Set.of("inventory.count"), s6.sessionId(), "Đóng phiên", "d1008-ec-can");
				} catch (Exception ex) {
					return ex;
				}
			});
			goEC.countDown();
			fExt6.get(10, TimeUnit.SECONDS);
			Object rCan6 = fCan6.get(10, TimeUnit.SECONDS);
			assertInstanceOf(CountSessionView.class, rCan6);
			assertEquals("CANCELLED", jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s6.sessionId()));
			assertFalse(activeCountLocks.isLockedForCount(tenant, pExtCan));

			// 7. Extend vs Scheduler expiry race at boundary
			TestClockConfig.NOW.set(tBase.plusSeconds(20 * 60L));
			UUID pExtExp = UUID.randomUUID();
			seedProductWithStock(tenant, pExtExp, "SP-D1008-EE", new BigDecimal("18"));
			CountSessionView s7 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pExtExp, "d1008-o7", null, null);
			TestClockConfig.NOW.set(s7.expiresAt().plusSeconds(1));
			CountDownLatch goEE = new CountDownLatch(1);
			Future<Object> fExt7 = pool.submit(() -> {
				goEE.await(5, TimeUnit.SECONDS);
				try {
					return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), s7.sessionId(), "d1008-ee-ext");
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<Integer> fExp7 = pool.submit(() -> {
				goEE.await(5, TimeUnit.SECONDS);
				return manageSession.expireOverdueSessions(50);
			});
			goEE.countDown();
			Object rExt7 = fExt7.get(10, TimeUnit.SECONDS);
			fExp7.get(10, TimeUnit.SECONDS);
			assertEquals("EXPIRED", jdbc.queryForObject(
					"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s7.sessionId()));
			assertInstanceOf(InventoryException.class, rExt7);
			assertEquals("SESSION_EXPIRED", ((InventoryException) rExt7).code());

			// 8. Extend near deadline vs concurrent StockIn movement (SC21: counted product stays blocked, other product succeeds, then unlocked after expiry)
			TestClockConfig.NOW.set(tBase.plusSeconds(25 * 60L));
			UUID pExtMov = UUID.randomUUID();
			UUID pExtOther = UUID.randomUUID();
			seedProductWithStock(tenant, pExtMov, "SP-D1008-EM", new BigDecimal("10"));
			seedProductWithStock(tenant, pExtOther, "SP-D1008-EMO", new BigDecimal("10"));
			CountSessionView s8 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pExtMov, "d1008-o8", null, null);
			TestClockConfig.NOW.set(s8.expiresAt().minusSeconds(30));
			CountDownLatch goEM = new CountDownLatch(1);
			Future<CountSessionView> fExt8 = pool.submit(() -> {
				goEM.await(5, TimeUnit.SECONDS);
				return manageSession.extend(tenant, USER_A, Set.of("inventory.count"), s8.sessionId(), "d1008-em-ext");
			});
			Future<Object> fIn8Blocked = pool.submit(() -> {
				goEM.await(5, TimeUnit.SECONDS);
				try {
					return createStockIn.execute(new CreateStockInVoucher.Command(
							tenant, USER_B, "d1008-em-in-blk", "NEW_PURCHASE", null, "NCC", null,
							List.of(new CreateStockInVoucher.LineInput(pExtMov, new BigDecimal("6")))));
				} catch (Exception ex) {
					return ex;
				}
			});
			Future<VoucherResult> fIn8Other = pool.submit(() -> {
				goEM.await(5, TimeUnit.SECONDS);
				return createStockIn.execute(new CreateStockInVoucher.Command(
						tenant, USER_B, "d1008-em-in-ok", "NEW_PURCHASE", null, "NCC", null,
						List.of(new CreateStockInVoucher.LineInput(pExtOther, new BigDecimal("4")))));
			});
			goEM.countDown();
			CountSessionView extended8 = fExt8.get(10, TimeUnit.SECONDS);
			Object rIn8Blocked = fIn8Blocked.get(10, TimeUnit.SECONDS);
			assertNotNull(fIn8Other.get(10, TimeUnit.SECONDS));
			InventoryException blockedEx8 = assertInstanceOf(InventoryException.class, rIn8Blocked);
			assertEquals("VOUCHER_VALIDATION_FAILED", blockedEx8.code());
			assertEquals("PRODUCT_COUNT_IN_PROGRESS", blockedEx8.lineErrors().getFirst().code());
			assertEquals(1, extended8.extensionCount());
			assertEquals(0, new BigDecimal("10").compareTo(queryBalances.getDetail(tenant, pExtMov).onHandQuantity()));
			assertEquals(0, new BigDecimal("14").compareTo(queryBalances.getDetail(tenant, pExtOther).onHandQuantity()));
			// Once extended session expires, StockIn on pExtMov succeeds cleanly
			TestClockConfig.NOW.set(extended8.expiresAt().plusSeconds(1));
			manageSession.expireOverdueSessions(50);
			assertNotNull(createStockIn.execute(new CreateStockInVoucher.Command(
					tenant, USER_B, "d1008-em-in-after", "NEW_PURCHASE", null, "NCC", null,
					List.of(new CreateStockInVoucher.LineInput(pExtMov, new BigDecimal("6"))))));
			assertEquals(0, new BigDecimal("16").compareTo(queryBalances.getDetail(tenant, pExtMov).onHandQuantity()));

			// 9. Failure at stock_transactions INSERT -> full rollback + clean same-key retry
			UUID pFailLedger = UUID.randomUUID();
			seedProductWithStock(tenant, pFailLedger, "SP-D1008-FL", new BigDecimal("30"));
			CountSessionView s9 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pFailLedger, "d1008-o9", null, null);
			CountSubmissionResult sub9 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s9.sessionId(), "d1008-s9",
					new BigDecimal("27"), DiscrepancyReason.DAMAGED, "Hư 3"));
			String ledgerFailFn = "pg_temp_d1008_ledger_" + UUID.randomUUID().toString().replace("-", "");
			String ledgerApproveKey = "d1008-fl-app-" + UUID.randomUUID();
			jdbc.execute("CREATE OR REPLACE FUNCTION public." + ledgerFailFn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'SIMULATED_LEDGER_FAILURE'; END $$");
			try {
				jdbc.execute("CREATE TRIGGER trg_d1008_ledger_fail BEFORE INSERT ON stock_transactions FOR EACH ROW WHEN (NEW.movement_type = 'ADJUSTMENT') EXECUTE FUNCTION public." + ledgerFailFn + "()");
				assertThrows(Exception.class, () -> processAdjustment.approve(
						tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub9.adjustmentId(), ledgerApproveKey));
				assertEquals("PENDING", jdbc.queryForObject(
						"SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?", String.class, sub9.adjustmentId()));
				assertEquals(0, new BigDecimal("30").compareTo(queryBalances.getDetail(tenant, pFailLedger).onHandQuantity()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM operation_requests WHERE tenant_id = ? AND request_key = ?", Integer.class, tenant, ledgerApproveKey));
			} finally {
				jdbc.execute("DROP TRIGGER IF EXISTS trg_d1008_ledger_fail ON stock_transactions");
				jdbc.execute("DROP FUNCTION IF EXISTS public." + ledgerFailFn + "()");
			}
			// Retry with SAME requestKey after fault clears -> must succeed cleanly
			AdjustmentDecisionResult retriedApprove = processAdjustment.approve(
					tenant, OWNER, true, Set.of("inventory.adjust.approve"), sub9.adjustmentId(), ledgerApproveKey);
			assertEquals("APPROVED", retriedApprove.status());
			assertEquals(0, new BigDecimal("27").compareTo(retriedApprove.onHandAfter()));

			// 10. Failure at stock_counts INSERT (before adjustment) -> session stays OPEN + clean same-key retry
			UUID pFailCount = UUID.randomUUID();
			seedProductWithStock(tenant, pFailCount, "SP-D1008-FC", new BigDecimal("40"));
			CountSessionView s10 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pFailCount, "d1008-o10", null, null);
			String countFailFn = "pg_temp_d1008_count_" + UUID.randomUUID().toString().replace("-", "");
			String countSubmitKey = "d1008-fc-sub-" + UUID.randomUUID();
			jdbc.execute("CREATE OR REPLACE FUNCTION public." + countFailFn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'SIMULATED_COUNT_INSERT_FAILURE'; END $$");
			try {
				jdbc.execute("CREATE TRIGGER trg_d1008_count_fail BEFORE INSERT ON stock_counts FOR EACH ROW WHEN (NEW.count_session_id = '" + s10.sessionId() + "'::uuid) EXECUTE FUNCTION public." + countFailFn + "()");
				assertThrows(Exception.class, () -> submitCount.submit(new SubmitCommand(
						tenant, USER_A, false, Set.of("inventory.count"), s10.sessionId(), countSubmitKey,
						new BigDecimal("35"), DiscrepancyReason.LOST, "Thiếu 5")));
				assertEquals("OPEN", jdbc.queryForObject(
						"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s10.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s10.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_adjustment_requests WHERE tenant_id = ? AND product_id = ?", Integer.class, tenant, pFailCount));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM operation_requests WHERE tenant_id = ? AND request_key = ?", Integer.class, tenant, countSubmitKey));
			} finally {
				jdbc.execute("DROP TRIGGER IF EXISTS trg_d1008_count_fail ON stock_counts");
				jdbc.execute("DROP FUNCTION IF EXISTS public." + countFailFn + "()");
			}
			// Retry submit with SAME key succeeds cleanly
			CountSubmissionResult retriedSubmit10 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s10.sessionId(), countSubmitKey,
					new BigDecimal("35"), DiscrepancyReason.LOST, "Thiếu 5"));
			assertEquals("COMPLETED", retriedSubmit10.sessionStatus());
			assertNotNull(retriedSubmit10.adjustmentId());

			// 11. Failure between saving count/adjustment and closing session (UPDATE stock_count_sessions -> COMPLETED) -> full rollback + clean same-key retry
			UUID pFailClose = UUID.randomUUID();
			seedProductWithStock(tenant, pFailClose, "SP-D1008-FCL", new BigDecimal("50"));
			CountSessionView s11 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pFailClose, "d1008-o11", null, null);
			String closeFailFn = "pg_temp_d1008_close_" + UUID.randomUUID().toString().replace("-", "");
			String closeSubmitKey = "d1008-fcl-sub-" + UUID.randomUUID();
			jdbc.execute("CREATE OR REPLACE FUNCTION public." + closeFailFn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'SIMULATED_SESSION_CLOSE_FAILURE'; END $$");
			try {
				jdbc.execute("CREATE TRIGGER trg_d1008_close_fail BEFORE UPDATE ON stock_count_sessions FOR EACH ROW WHEN (NEW.session_id = '" + s11.sessionId() + "'::uuid AND NEW.status = 'COMPLETED') EXECUTE FUNCTION public." + closeFailFn + "()");
				assertThrows(Exception.class, () -> submitCount.submit(new SubmitCommand(
						tenant, USER_A, false, Set.of("inventory.count"), s11.sessionId(), closeSubmitKey,
						new BigDecimal("47"), DiscrepancyReason.WRONG_RECORD, "Sai 3")));
				assertEquals("OPEN", jdbc.queryForObject(
						"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s11.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s11.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_adjustment_requests WHERE tenant_id = ? AND product_id = ?", Integer.class, tenant, pFailClose));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM operation_requests WHERE tenant_id = ? AND request_key = ?", Integer.class, tenant, closeSubmitKey));
			} finally {
				jdbc.execute("DROP TRIGGER IF EXISTS trg_d1008_close_fail ON stock_count_sessions");
				jdbc.execute("DROP FUNCTION IF EXISTS public." + closeFailFn + "()");
			}
			// Retry submit with SAME key recovers cleanly
			CountSubmissionResult retriedSubmit11 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s11.sessionId(), closeSubmitKey,
					new BigDecimal("47"), DiscrepancyReason.WRONG_RECORD, "Sai 3"));
			assertEquals("COMPLETED", retriedSubmit11.sessionStatus());
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_adjustment_requests WHERE adjustment_id = ?", Integer.class, retriedSubmit11.adjustmentId()));

			// 12. D11-05: Failure directly at stock_adjustment_requests INSERT AFTER stock_counts has already been inserted -> full rollback + clean same-key retry
			UUID pFailAdjIns = UUID.randomUUID();
			seedProductWithStock(tenant, pFailAdjIns, "SP-D1105-FA", new BigDecimal("60"));
			CountSessionView s12 = openSession.open(tenant, USER_A, Set.of("inventory.count"), pFailAdjIns, "d1105-o12", null, null);
			String adjFailFn = "pg_temp_d1105_adj_" + UUID.randomUUID().toString().replace("-", "");
			String adjSubmitKey = "d1105-fa-sub-" + UUID.randomUUID();
			jdbc.execute("CREATE OR REPLACE FUNCTION public." + adjFailFn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'SIMULATED_ADJUSTMENT_INSERT_FAILURE'; END $$");
			try {
				jdbc.execute("CREATE TRIGGER trg_d1105_adj_fail BEFORE INSERT ON stock_adjustment_requests FOR EACH ROW WHEN (NEW.product_id = '" + pFailAdjIns + "'::uuid) EXECUTE FUNCTION public." + adjFailFn + "()");
				assertThrows(Exception.class, () -> submitCount.submit(new SubmitCommand(
						tenant, USER_A, false, Set.of("inventory.count"), s12.sessionId(), adjSubmitKey,
						new BigDecimal("54"), DiscrepancyReason.DAMAGED, "Hư 6")));
				assertEquals("OPEN", jdbc.queryForObject(
						"SELECT status FROM stock_count_sessions WHERE session_id = ?", String.class, s12.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s12.sessionId()));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM stock_adjustment_requests WHERE tenant_id = ? AND product_id = ?", Integer.class, tenant, pFailAdjIns));
				assertEquals(0, jdbc.queryForObject(
						"SELECT COUNT(*) FROM operation_requests WHERE tenant_id = ? AND request_key = ?", Integer.class, tenant, adjSubmitKey));
				assertTrue(activeCountLocks.isLockedForCount(tenant, pFailAdjIns));
			} finally {
				jdbc.execute("DROP TRIGGER IF EXISTS trg_d1105_adj_fail ON stock_adjustment_requests");
				jdbc.execute("DROP FUNCTION IF EXISTS public." + adjFailFn + "()");
			}
			// Retry submit with SAME key succeeds cleanly with 1 count & 1 adjustment
			CountSubmissionResult retriedSubmit12 = submitCount.submit(new SubmitCommand(
					tenant, USER_A, false, Set.of("inventory.count"), s12.sessionId(), adjSubmitKey,
					new BigDecimal("54"), DiscrepancyReason.DAMAGED, "Hư 6"));
			assertEquals("COMPLETED", retriedSubmit12.sessionStatus());
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_counts WHERE count_session_id = ?", Integer.class, s12.sessionId()));
			assertEquals(1, jdbc.queryForObject(
					"SELECT COUNT(*) FROM stock_adjustment_requests WHERE adjustment_id = ? AND status = 'PENDING'",
					Integer.class, retriedSubmit12.adjustmentId()));
			assertFalse(activeCountLocks.isLockedForCount(tenant, pFailAdjIns));
		} finally {
			pool.shutdownNow();
		}
	}
}
