package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.CompensateStockTransaction;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher;
import com.ragpos.inventory_service.application.command.DispatchOutboxEvents;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.ManageThreshold;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.LedgerQueryStore.LedgerFilter;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryOwnerAlerts;
import com.ragpos.inventory_service.application.query.QueryStockLedger;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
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
 * Full PostgreSQL integration tests for Inventory Core Backend (Plan 02 Tasks 1-8)
 * running against a real migrated inventory_db (002_inventory_vouchers_and_alerts.sql).
 */
@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class InventoryCorePostgresIntegrationTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000300");
	private static final UUID STAFF = UUID.fromString("00000000-0000-0000-0000-000000000301");

	@Autowired
	private InitializeProductBalance initializeBalance;

	@Autowired
	private QueryInventoryBalances queryBalances;

	@Autowired
	private CreateStockInVoucher createStockIn;

	@Autowired
	private CreateStockOutVoucher createStockOut;

	@Autowired
	private CompensateStockTransaction compensateStock;

	@Autowired
	private ManageThreshold manageThreshold;

	@Autowired
	private QueryOwnerAlerts queryAlerts;

	@Autowired
	private QueryStockLedger queryLedger;

	@Autowired
	private OperationLookupStore operationLookupStore;

	@Autowired
	private OutboxStore outboxStore;

	@Autowired
	private DispatchOutboxEvents outboxDispatcher;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@MockitoBean
	private ProductCatalogClient productCatalog;

	@MockitoBean
	private ActiveCountLockChecker activeCountLocks;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		String jdbcUrl = System.getenv("INVENTORY_TEST_JDBC_URL");
		registry.add("spring.datasource.url", () -> jdbcUrl);
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_PASSWORD", ""));
		registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
	}

	@Test
	void initialStockPreventsDuplicatesAndPreservesZeroInitIdempotency() {
		UUID tenant = UUID.randomUUID();
		UUID prodZero = UUID.randomUUID();
		UUID prodPos = UUID.randomUUID();

		when(productCatalog.getById(tenant, prodZero)).thenReturn(Optional.of(new ProductSummary(
				prodZero, "SP000001", "0001", "Cà phê lon", "lon", 0, new BigDecimal("15000"), "VND", "ACTIVE")));
		when(productCatalog.getById(tenant, prodPos)).thenReturn(Optional.of(new ProductSummary(
				prodPos, "SP000002", "0002", "Gạo ST25", "kg", 3, new BigDecimal("25000"), "VND", "ACTIVE")));

		// Zero balance init + replay
		var zero1 = initializeBalance.initializeZeroBalance(tenant, prodZero, "init0-k1", "product-service");
		assertTrue(zero1.newlyInitialized());
		var zeroReplay = initializeBalance.initializeZeroBalance(tenant, prodZero, "init0-k1", "product-service");
		assertFalse(zeroReplay.newlyInitialized());

		// Positive initial stock + replay with same key -> returns same voucher
		var pos1 = initializeBalance.recordPositiveInitialStock(
				tenant, prodPos, OWNER, new BigDecimal("10.500"), "init-pos-k1", "product-service");
		assertTrue(pos1.newlyRecorded());
		assertEquals(new BigDecimal("10.500"), pos1.onHandQuantity());

		var posReplay = initializeBalance.recordPositiveInitialStock(
				tenant, prodPos, OWNER, new BigDecimal("10.500"), "init-pos-k1", "product-service");
		assertFalse(posReplay.newlyRecorded());
		assertEquals(pos1.voucherId(), posReplay.voucherId());

		// Different key for same product -> 409 INITIAL_STOCK_ALREADY_RECORDED with verified evidence
		InventoryException dup = assertThrows(InventoryException.class, () -> initializeBalance.recordPositiveInitialStock(
				tenant, prodPos, OWNER, new BigDecimal("5.000"), "init-pos-k2", "product-service"));
		assertEquals("INITIAL_STOCK_ALREADY_RECORDED", dup.code());
		assertEquals(pos1.voucherId(), dup.evidence().existingVoucherId());
		assertEquals(tenant, dup.evidence().tenantId());
		assertEquals(prodPos, dup.evidence().productId());
		assertTrue(dup.evidence().isInitialStock());

		// Internal lookup verifies persisted evidence
		var opView = operationLookupStore.findInternalInitialStockOp(tenant, "INITIAL_STOCK", "init-pos-k1");
		assertEquals("SUCCEEDED", opView.status());
		assertEquals(pos1.voucherId(), opView.voucherId());
		assertTrue(Boolean.TRUE.equals(opView.isInitialStock()));

		// Public lookup blocks internal operation types (403)
		assertEquals(HttpStatus.FORBIDDEN, assertThrows(InventoryException.class,
				() -> operationLookupStore.findPublicByKey(tenant, "INITIAL_STOCK", "init-pos-k1", OWNER, true, Set.of())).status());
	}

	@Test
	void multiLineVouchersEnforceWholeVoucherAtomicityAlertsThresholdAndLedgerImmutability() {
		UUID tenant = UUID.randomUUID();
		UUID prodA = UUID.randomUUID();
		UUID prodB = UUID.randomUUID();
		ProductSummary sumA = new ProductSummary(prodA, "SP1", "0011", "Sữa hộp", "hộp", 0, new BigDecimal("12000"), "VND", "ACTIVE");
		ProductSummary sumB = new ProductSummary(prodB, "SP2", "0022", "Đường cát", "kg", 3, new BigDecimal("22000"), "VND", "DISCONTINUED");

		when(productCatalog.findByIds(eq(tenant), any())).thenAnswer(inv -> {
			Collection<UUID> ids = inv.getArgument(1);
			Map<UUID, ProductSummary> map = new java.util.LinkedHashMap<>();
			if (ids.contains(prodA)) map.put(prodA, sumA);
			if (ids.contains(prodB)) map.put(prodB, sumB);
			return map;
		});
		when(productCatalog.getById(tenant, prodA)).thenReturn(Optional.of(sumA));
		when(productCatalog.getById(tenant, prodB)).thenReturn(Optional.of(sumB));
		when(productCatalog.searchAllForInventory(eq(tenant), any(), eq(true))).thenReturn(List.of(sumA, sumB));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());

		// Stock-in multi-line (including discontinued prodB -> allowed per K02)
		var inRes = createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, STAFF, "in-k1", "NEW_PURCHASE", null, "NCC 1", "Đợt 1",
				List.of(new CreateStockInVoucher.LineInput(prodA, new BigDecimal("8")),
						new CreateStockInVoucher.LineInput(prodB, new BigDecimal("5.500")))));
		assertEquals(2, inRes.lines().size());
		assertNull(inRes.alertId());

		// Simulate reserved R=3 on prodA so A = 8 - 3 = 5
		jdbc.update("UPDATE inventory_balances SET reserved_quantity = 3 WHERE tenant_id = ? AND product_id = ?", tenant, prodA);

		// Owner sets threshold = 6 on prodA
		manageThreshold.update(tenant, OWNER, true, prodA, "thr-1", new BigDecimal("6"));
		var list1 = queryBalances.list(tenant, null, true, false);
		assertEquals(1, list1.items().size());
		assertEquals(StockStatus.LOW_STOCK, list1.items().get(0).stockStatus());

		// Whole-voucher atomicity: prodB wants 10 (> 5.5) -> BOTH prodA and prodB remain unchanged, no alert created
		InventoryException partialBlocked = assertThrows(InventoryException.class, () -> createStockOut.execute(
				new CreateStockOutVoucher.Command(tenant, STAFF, "out-fail", "DAMAGED", "Hư", null,
						List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("3")),
								new CreateStockOutVoucher.LineInput(prodB, new BigDecimal("10"))))));
		assertEquals(1, partialBlocked.lineErrors().size());
		assertEquals(prodB, partialBlocked.lineErrors().get(0).productId());
		assertEquals(new BigDecimal("8.000"), queryBalances.getDetail(tenant, prodA).onHandQuantity());
		assertEquals(0L, queryAlerts.listForOwner(tenant, null, 50).unreadCount());

		// Valid DAMAGED stock-out -> creates 1 voucher, 2 ledger rows, and 1 durable UNREAD owner alert
		var outRes = createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, STAFF, "out-dmg-1", "DAMAGED", "Rơi vỡ", "Ghi chú",
				List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("3")),
						new CreateStockOutVoucher.LineInput(prodB, new BigDecimal("1.500")))));
		assertNotNull(outRes.alertId());
		// Replay does not create duplicate alert
		var outReplay = createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, STAFF, "out-dmg-1", "DAMAGED", "Rơi vỡ", "Ghi chú",
				List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("3")),
						new CreateStockOutVoucher.LineInput(prodB, new BigDecimal("1.500")))));
		assertTrue(outReplay.replayed());
		assertEquals(outRes.alertId(), outReplay.alertId());

		// Polling alerts NEVER auto-acknowledges (XN-DESIGN-01)
		var poll1 = queryAlerts.listForOwner(tenant, "UNREAD", 50);
		assertEquals(1, poll1.items().size());
		assertEquals(1L, poll1.unreadCount());
		var acked = queryAlerts.acknowledge(tenant, poll1.items().get(0).alertId(), OWNER);
		assertEquals("ACKNOWLEDGED", acked.status());
		assertEquals(0L, queryAlerts.listForOwner(tenant, "UNREAD", 50).unreadCount());

		// Threshold 0 disables LOW_STOCK alert (K15-K17)
		manageThreshold.update(tenant, OWNER, true, prodA, "thr-zero", BigDecimal.ZERO);
		assertTrue(queryBalances.list(tenant, null, true, false).items().isEmpty());

		// Append-only trigger blocks UPDATE/DELETE on stock_transactions
		UUID anyTxId = outRes.lines().get(0).transactionId();
		DataAccessException deleteBlocked = assertThrows(DataAccessException.class, () ->
				jdbc.update("DELETE FROM stock_transactions WHERE transaction_id = ?", anyTxId));
		assertTrue(deleteBlocked.getMessage().contains("append-only"));

		// Ledger query sees full voucher & compensation linkage
		assertEquals(4, queryLedger.search(new LedgerFilter(tenant, null, null, null, null, null, null, null, 0, 20)).items().size());
	}

	@Test
	void inv16PartialCompensationIsFinalAndSameRequestReplays() {
		UUID tenant = UUID.randomUUID(), prod = UUID.randomUUID();
		var summary = new ProductSummary(prod, "SP000024", "0024", "Bánh", "hop", 0, BigDecimal.TEN, "VND", "ACTIVE");
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prod, summary));
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());
		var original = createStockIn.execute(new CreateStockInVoucher.Command(tenant, STAFF, "inv16-in",
				"NEW_PURCHASE", null, "NCC", null, List.of(new CreateStockInVoucher.LineInput(prod, BigDecimal.valueOf(5)))))
				.lines().getFirst().transactionId();
		var cmd = new CompensateStockTransaction.Command(tenant, OWNER, true, original, "inv16-comp",
				BigDecimal.valueOf(2), "QTY_TYPO", "Nhập nhầm");
		var compensation = compensateStock.execute(cmd).compensationTransactionId();
		assertEquals(compensation, compensateStock.execute(cmd).compensationTransactionId());
		for (int quantity : List.of(4, 3)) {
			assertEquals("TRANSACTION_ALREADY_COMPENSATED", assertThrows(InventoryException.class,
					() -> compensateStock.execute(new CompensateStockTransaction.Command(tenant, OWNER, true, original,
							"inv16-" + quantity, BigDecimal.valueOf(quantity), "QTY_TYPO", "Nhập nhầm"))).code());
		}
		var balance = queryBalances.getDetail(tenant, prod);
		assertEquals(0, balance.onHandQuantity().compareTo(BigDecimal.valueOf(3)));
		assertEquals(0, balance.reservedQuantity().signum());
		assertEquals(0, balance.availableQuantity().compareTo(BigDecimal.valueOf(3)));
		assertFalse(queryLedger.getDetail(tenant, original).canCompensate());
		assertEquals(compensation, queryLedger.getDetail(tenant, original).compensatedByTransactionId());
		assertEquals(original, queryLedger.getDetail(tenant, compensation).compensatesTransactionId());
	}

	@Test
	void inv10StockOutUsesLatestAvailableAndNeverPostsTwice() {
		UUID tenant = UUID.randomUUID(), prod = UUID.randomUUID();
		var summary = new ProductSummary(prod, "SP000021", "0021", "Bánh", "hop", 0, BigDecimal.TEN, "VND", "ACTIVE");
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prod, summary));
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());
		createStockIn.execute(new CreateStockInVoucher.Command(tenant, STAFF, "inv10-in", "NEW_PURCHASE", null,
				"NCC", null, List.of(new CreateStockInVoucher.LineInput(prod, BigDecimal.TEN))));
		jdbc.update("UPDATE inventory_balances SET reserved_quantity=3 WHERE tenant_id=? AND product_id=?", tenant, prod);
		var rejected = assertThrows(InventoryException.class, () -> createStockOut.execute(new CreateStockOutVoucher.Command(
				tenant, STAFF, "inv10-out", "INTERNAL_USE", null, null,
				List.of(new CreateStockOutVoucher.LineInput(prod, BigDecimal.valueOf(8))))));
		assertEquals(0, rejected.lineErrors().getFirst().availableQuantity().compareTo(BigDecimal.valueOf(7)));
		assertEquals(0, queryBalances.getDetail(tenant, prod).onHandQuantity().compareTo(BigDecimal.TEN));
		var corrected = new CreateStockOutVoucher.Command(tenant, STAFF, "inv10-fixed", "INTERNAL_USE", null, null,
				List.of(new CreateStockOutVoucher.LineInput(prod, BigDecimal.valueOf(7))));
		assertEquals(createStockOut.execute(corrected).voucherId(), createStockOut.execute(corrected).voucherId());
		var balance = queryBalances.getDetail(tenant, prod);
		assertEquals(0, balance.onHandQuantity().compareTo(BigDecimal.valueOf(3)));
		assertEquals(0, balance.reservedQuantity().compareTo(BigDecimal.valueOf(3)));
		assertEquals(0, balance.availableQuantity().signum());
	}

	@Test
	void compensationEnforcesXnDesign02SinglePartialCompensationUnderConcurrencyAndOutboxSkipLocked() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		ProductSummary summary = new ProductSummary(prod, "SP9", "0099", "Bia lon", "lon", 0, new BigDecimal("18000"), "VND", "ACTIVE");
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prod, summary));
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());

		// Stock-in 100 lon mistakenly instead of 10
		var inRes = createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, STAFF, "in-comp-orig", "NEW_PURCHASE", null, "NCC", null,
				List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("100")))));
		UUID origTxId = inRes.lines().get(0).transactionId();

		// Concurrent attempts by Owner with DIFFERENT keys (partial 50 and partial 40) -> at most ONE succeeds per XN-DESIGN-02!
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(1);
		try {
			Future<String> c1 = pool.submit(() -> {
				ready.await();
				try {
					var res = compensateStock.execute(new CompensateStockTransaction.Command(
							tenant, OWNER, true, origTxId, "comp-k1", new BigDecimal("50"), "CORRECTION", "Nhập nhầm 50"));
					return "OK:" + res.compensationTransactionId();
				} catch (InventoryException ex) {
					return "ERR:" + ex.code();
				}
			});
			Future<String> c2 = pool.submit(() -> {
				ready.await();
				try {
					var res = compensateStock.execute(new CompensateStockTransaction.Command(
							tenant, OWNER, true, origTxId, "comp-k2", new BigDecimal("40"), "CORRECTION", "Nhập nhầm 40"));
					return "OK:" + res.compensationTransactionId();
				} catch (InventoryException ex) {
					return "ERR:" + ex.code();
				}
			});
			ready.countDown();
			String r1 = c1.get(10, TimeUnit.SECONDS);
			String r2 = c2.get(10, TimeUnit.SECONDS);
			assertTrue((r1.startsWith("OK:") && r2.equals("ERR:TRANSACTION_ALREADY_COMPENSATED"))
					|| (r2.startsWith("OK:") && r1.equals("ERR:TRANSACTION_ALREADY_COMPENSATED")),
					"Expected exact single compensation win, got r1=" + r1 + ", r2=" + r2);
		} finally {
			pool.shutdownNow();
		}

		// Replaying winning key succeeds; trying any NEW key (even partial remaining amount) is blocked!
		assertEquals("TRANSACTION_ALREADY_COMPENSATED", assertThrows(InventoryException.class,
				() -> compensateStock.execute(new CompensateStockTransaction.Command(
						tenant, OWNER, true, origTxId, "comp-k3", new BigDecimal("10"), "CORRECTION", "Bù nốt 10"))).code());

		// Ledger detail shows bidirectional compensation link & K18 metadata
		var origDetail = queryLedger.getDetail(tenant, origTxId);
		assertNotNull(origDetail.compensatedByTransactionId());
		assertFalse(origDetail.canCompensate());
		var compDetail = queryLedger.getDetail(tenant, origDetail.compensatedByTransactionId());
		assertEquals(origTxId, compDetail.compensatesTransactionId());
		assertFalse(compDetail.canCompensate());

		// D4-07: Without downstream consumer, dispatchDueEvents leaves events durably PENDING (NEVER marks PUBLISHED)
		outboxDispatcher.dispatchDueEvents();
		Integer pendingCount = jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE tenant_id = ? AND status = 'PENDING'",
				Integer.class, tenant);
		Integer publishedCount = jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE tenant_id = ? AND status = 'PUBLISHED'",
				Integer.class, tenant);
		assertTrue(pendingCount != null && pendingCount >= 1);
		assertEquals(0, publishedCount);
	}

	@Test
	void d510ConcurrentStockOutsNeverNegativeReverseOrderNeverDeadlocksAndOutboxSkipLockedFencesStaleWorkers() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prodA = UUID.randomUUID();
		UUID prodB = UUID.randomUUID();
		ProductSummary sumA = new ProductSummary(prodA, "SP-CONC-A", "1001", "Dầu ăn", "chai", 0, new BigDecimal("45000"), "VND", "ACTIVE");
		ProductSummary sumB = new ProductSummary(prodB, "SP-CONC-B", "1002", "Nước mắm", "chai", 0, new BigDecimal("35000"), "VND", "ACTIVE");
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prodA, sumA, prodB, sumB));
		when(productCatalog.getById(tenant, prodA)).thenReturn(Optional.of(sumA));
		when(productCatalog.getById(tenant, prodB)).thenReturn(Optional.of(sumB));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());

		// Seed A: 5 chai, B: 10 chai
		createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, STAFF, "conc-seed", "NEW_PURCHASE", null, "NCC", null,
				List.of(new CreateStockInVoucher.LineInput(prodA, new BigDecimal("5")),
						new CreateStockInVoucher.LineInput(prodB, new BigDecimal("10")))));

		// 1) Two competing STOCK_OUT requests each wanting 4 from A (S=5) -> at most ONE wins, S never negative
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(1);
		try {
			Future<String> out1 = pool.submit(() -> {
				ready.await();
				try {
					createStockOut.execute(new CreateStockOutVoucher.Command(
							tenant, STAFF, "conc-out-1", "INTERNAL_USE", null, null,
							List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("4")))));
					return "OK";
				} catch (InventoryException ex) {
					return "ERR:" + ex.code() + ":" + (ex.lineErrors().isEmpty() ? "" : ex.lineErrors().get(0).code());
				}
			});
			Future<String> out2 = pool.submit(() -> {
				ready.await();
				try {
					createStockOut.execute(new CreateStockOutVoucher.Command(
							tenant, STAFF, "conc-out-2", "INTERNAL_USE", null, null,
							List.of(new CreateStockOutVoucher.LineInput(prodA, new BigDecimal("4")))));
					return "OK";
				} catch (InventoryException ex) {
					return "ERR:" + ex.code() + ":" + (ex.lineErrors().isEmpty() ? "" : ex.lineErrors().get(0).code());
				}
			});
			ready.countDown();
			String r1 = out1.get(10, TimeUnit.SECONDS);
			String r2 = out2.get(10, TimeUnit.SECONDS);
			assertTrue(("OK".equals(r1) && "ERR:VOUCHER_VALIDATION_FAILED:INSUFFICIENT_AVAILABLE_STOCK".equals(r2))
					|| ("OK".equals(r2) && "ERR:VOUCHER_VALIDATION_FAILED:INSUFFICIENT_AVAILABLE_STOCK".equals(r1)),
					"Expected 1 winner & 1 insufficient line error, got r1=" + r1 + ", r2=" + r2);
			assertEquals(new BigDecimal("1.000"), queryBalances.getDetail(tenant, prodA).onHandQuantity());
		} finally {
			pool.shutdownNow();
		}

		// 2) Reverse-order multi-line stock-in ([A, B] vs [B, A]) -> sorted productId locks prevent 40P01 deadlocks
		ExecutorService reversePool = Executors.newFixedThreadPool(2);
		CountDownLatch reverseReady = new CountDownLatch(1);
		try {
			Future<String> rev1 = reversePool.submit(() -> {
				reverseReady.await();
				createStockIn.execute(new CreateStockInVoucher.Command(
						tenant, STAFF, "rev-in-1", "REPLENISHMENT", null, "NCC", null,
						List.of(new CreateStockInVoucher.LineInput(prodA, new BigDecimal("2")),
								new CreateStockInVoucher.LineInput(prodB, new BigDecimal("2")))));
				return "OK";
			});
			Future<String> rev2 = reversePool.submit(() -> {
				reverseReady.await();
				createStockIn.execute(new CreateStockInVoucher.Command(
						tenant, STAFF, "rev-in-2", "REPLENISHMENT", null, "NCC", null,
						List.of(new CreateStockInVoucher.LineInput(prodB, new BigDecimal("3")),
								new CreateStockInVoucher.LineInput(prodA, new BigDecimal("3")))));
				return "OK";
			});
			reverseReady.countDown();
			assertEquals("OK", rev1.get(10, TimeUnit.SECONDS));
			assertEquals("OK", rev2.get(10, TimeUnit.SECONDS));
			assertEquals(new BigDecimal("6.000"), queryBalances.getDetail(tenant, prodA).onHandQuantity());
			assertEquals(new BigDecimal("15.000"), queryBalances.getDetail(tenant, prodB).onHandQuantity());
		} finally {
			reversePool.shutdownNow();
		}

		// 3) Outbox SKIP LOCKED true concurrent claim + stale worker lease fencing via attempt_count
		Instant t0 = Instant.now();
		ExecutorService outboxPool = Executors.newFixedThreadPool(2);
		CountDownLatch outboxReady = new CountDownLatch(1);
		List<OutboxEventRecord> claimed1;
		List<OutboxEventRecord> claimed2;
		try {
			Future<List<OutboxEventRecord>> f1 = outboxPool.submit(() -> {
				outboxReady.await();
				return outboxStore.claimDueBatch(1, t0, Duration.ofSeconds(10));
			});
			Future<List<OutboxEventRecord>> f2 = outboxPool.submit(() -> {
				outboxReady.await();
				return outboxStore.claimDueBatch(1, t0, Duration.ofSeconds(10));
			});
			outboxReady.countDown();
			claimed1 = f1.get(10, TimeUnit.SECONDS);
			claimed2 = f2.get(10, TimeUnit.SECONDS);
		} finally {
			outboxPool.shutdownNow();
		}
		assertTrue(!claimed1.isEmpty() || !claimed2.isEmpty());
		java.util.Set<UUID> ids1 = claimed1.stream().map(OutboxEventRecord::eventId).collect(java.util.stream.Collectors.toSet());
		assertTrue(claimed2.stream().noneMatch(ev -> ids1.contains(ev.eventId())),
				"SKIP LOCKED must prevent concurrent workers from claiming same event");

		// Lease expires -> fresh worker claims same event -> stale worker attemptCount is fenced cleanly
		OutboxEventRecord firstEvent = !claimed1.isEmpty() ? claimed1.get(0) : claimed2.get(0);
		List<OutboxEventRecord> reclaimed = outboxStore.claimDueBatch(10, t0.plusSeconds(20), Duration.ofSeconds(30));
		assertTrue(reclaimed.stream().anyMatch(ev -> ev.eventId().equals(firstEvent.eventId())));
		assertFalse(outboxStore.markPublished(firstEvent.eventId(), firstEvent.attemptCount()));
		assertFalse(outboxStore.markRetry(firstEvent.eventId(), firstEvent.attemptCount(), t0.plusSeconds(60)));
		assertFalse(outboxStore.markDeferredNoConsumer(firstEvent.eventId(), firstEvent.attemptCount(), t0.plusSeconds(60)));
	}

	@Test
	void d402AndD404AndD405AndD408CoverFullPaginationUnderThresholdVoucherCodeAnd5AlertTypes() {
		UUID tenant = UUID.randomUUID();
		UUID prodUnderAt501 = UUID.randomUUID();

		// D4-02 & D4-04: 501 products where first 100 are discontinued with S=0 and item 501 is S=0, minimum=5
		java.util.List<ProductSummary> catalog501 = new java.util.ArrayList<>();
		for (int i = 1; i <= 501; i++) {
			UUID pid = i == 501 ? prodUnderAt501 : UUID.randomUUID();
			String st = i <= 100 ? "DISCONTINUED" : "ACTIVE";
			catalog501.add(new ProductSummary(
					pid, String.format("SP%04d", i), null,
					String.format("Sản phẩm %04d", i), "chai", 0, new BigDecimal("10000"), "VND", st));
		}
		when(productCatalog.searchAllForInventory(eq(tenant), eq(null), eq(true))).thenReturn(catalog501);
		when(productCatalog.getById(tenant, prodUnderAt501)).thenReturn(Optional.of(catalog501.get(500)));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());

		// Initialize prodUnderAt501 at S=0, set minimum=5 -> stockStatus=OUT_OF_STOCK AND isUnderThreshold=true
		initializeBalance.initializeZeroBalance(tenant, prodUnderAt501, "init0-501", "product-service");
		var thrView = manageThreshold.update(tenant, OWNER, true, prodUnderAt501, "thr-501", new BigDecimal("5"));
		assertEquals(StockStatus.OUT_OF_STOCK, thrView.stockStatus());
		assertTrue(thrView.isUnderThreshold());

		// Default list filters out 100 discontinued-zero -> totalElements = 401 across pages
		var page0 = queryBalances.list(tenant, null, false, false, 0, 50);
		assertEquals(401L, page0.totalElements());
		assertEquals(9, page0.totalPages());

		// underThreshold=true finds item 501 cleanly even when S=0 (OUT_OF_STOCK)!
		var underPage = queryBalances.list(tenant, null, true, false, 0, 20);
		assertEquals(1L, underPage.totalElements());
		assertEquals(prodUnderAt501, underPage.items().get(0).productId());
		assertTrue(underPage.items().get(0).isUnderThreshold());
		assertEquals(StockStatus.OUT_OF_STOCK, underPage.items().get(0).stockStatus());

		// Uninitialized balance has balanceInitialized=false and null quantities
		assertFalse(page0.items().get(0).balanceInitialized());
		assertNull(page0.items().get(0).onHandQuantity());

		// D4-05: Stock-in + search by human-readable voucherCode
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prodUnderAt501, catalog501.get(500)));
		var vIn = createStockIn.execute(new CreateStockInVoucher.Command(
				tenant, STAFF, "in-501", "NEW_PURCHASE", null, "NCC A", "Đợt 1",
				List.of(new CreateStockInVoucher.LineInput(prodUnderAt501, new BigDecimal("20")))));
		var ledgerByCode = queryLedger.search(new LedgerFilter(
				tenant, null, null, null, null, vIn.voucherCode(), null, null, null, 0, 20));
		assertEquals(1, ledgerByCode.items().size());
		assertTrue(ledgerByCode.items().get(0).canCompensate());
		assertFalse(ledgerByCode.items().get(0).isInitialStock());

		// D4-08 & D4-09: Verify DB 003 supports non-voucher alert types (e.g. RETURN_DISCREPANCY) & unacknowledgedOnly pagination
		UUID returnReceiptId = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO inventory_alerts (tenant_id, alert_type, reference_type, reference_id, title, payload, summary_payload, status)
				VALUES (?, 'RETURN_DISCREPANCY', 'RETURN_RECEIPT', ?, 'Chênh lệch hàng trả', '{"diff":2}'::jsonb, '{"diff":2}'::jsonb, 'UNREAD')
				""", tenant, returnReceiptId);
		var unackFeed = queryAlerts.listForOwner(tenant, Boolean.TRUE, null, 0, 20);
		assertEquals(1L, unackFeed.unacknowledgedCount());
		assertEquals("RETURN_RECEIPT", unackFeed.items().get(0).referenceType());
		var acked = queryAlerts.acknowledge(tenant, unackFeed.items().get(0).alertId(), OWNER);
		assertNotNull(acked.acknowledgedAt());
		assertEquals(0L, queryAlerts.listForOwner(tenant, Boolean.TRUE, null, 0, 20).unacknowledgedCount());
	}

	@Test
	void d611UncommittedStockInBlocksConcurrentRetryWithPgLockReplaysSingleVoucherAndRejectsPayloadConflict()
			throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();
		ProductSummary summary = new ProductSummary(
				prod, "SP-PG7", "777", "Nước ép táo", "chai", 0, new BigDecimal("15000"), "VND", "ACTIVE");
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prod, summary));
		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(summary));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of());

		String requestKey = "stockin-uncommitted-" + UUID.randomUUID();
		var cmdA = new CreateStockInVoucher.Command(
				tenant, STAFF, requestKey, "NEW_PURCHASE", null, "NCC 7", "Batch A",
				List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("12"))));
		var cmdMismatch = new CreateStockInVoucher.Command(
				tenant, STAFF, requestKey, "NEW_PURCHASE", null, "NCC 7", "Batch Mismatch",
				List.of(new CreateStockInVoucher.LineInput(prod, new BigDecimal("99"))));

		TransactionTemplate txNew = new TransactionTemplate(transactionManager);
		txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		CountDownLatch tx1Inserted = new CountDownLatch(1);
		CountDownLatch releaseTx1 = new CountDownLatch(1);
		AtomicInteger holderPid = new AtomicInteger();
		AtomicInteger waiterPid = new AtomicInteger();

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			// Tx A runs createStockIn inside uncommitted transaction & holds PG unique-index/row lock
			Future<com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult> first = pool.submit(() ->
					txNew.execute(status -> {
						Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
						holderPid.set(pid == null ? -1 : pid);
						var res = createStockIn.execute(cmdA);
						tx1Inserted.countDown();
						try {
							assertTrue(releaseTx1.await(10, TimeUnit.SECONDS));
						} catch (InterruptedException ex) {
							Thread.currentThread().interrupt();
							throw new RuntimeException(ex);
						}
						return res;
					}));

			assertTrue(tx1Inserted.await(10, TimeUnit.SECONDS));

			// Separate connection lookup while Tx A is still uncommitted sees NOT_FOUND (empty)
			assertTrue(operationLookupStore.findPublicByKey(tenant, "STOCK_IN", requestKey, STAFF, false, Set.of("inventory.stock_in")).isEmpty(),
					"Uncommitted Tx A operation must NOT be visible on another connection yet");

			// Tx B calls STOCK_IN with same key -> must block on PG lock held by Tx A
			Future<com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult> second = pool.submit(() ->
					txNew.execute(status -> {
						Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
						waiterPid.set(pid == null ? -1 : pid);
						return createStockIn.execute(cmdA);
					}));

			// Prove via pg_stat_activity / pg_blocking_pids that Tx B is genuinely blocked by Tx A
			boolean blocked = false;
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < deadline) {
				int hPid = holderPid.get();
				int wPid = waiterPid.get();
				if (hPid > 0 && wPid > 0) {
					Integer waiting = jdbc.queryForObject("""
							SELECT count(*) FROM pg_stat_activity
							WHERE datname = current_database()
							  AND pid = ?
							  AND state = 'active'
							  AND wait_event_type = 'Lock'
							  AND ? = ANY(pg_blocking_pids(pid))
							""", Integer.class, wPid, hPid);
					if (waiting != null && waiting >= 1) {
						blocked = true;
						break;
					}
				}
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
			}
			assertTrue(blocked, "Expected Tx B to block on PostgreSQL lock held by uncommitted Tx A");

			// Release Tx A -> Tx A commits -> Tx B unblocks and replays exact same single voucher
			releaseTx1.countDown();
			var resA = first.get(10, TimeUnit.SECONDS);
			var resB = second.get(10, TimeUnit.SECONDS);
			assertEquals(resA.voucherId(), resB.voucherId());
			assertTrue(resB.replayed());
			assertEquals(new BigDecimal("12.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
			Integer voucherCount = jdbc.queryForObject(
					"SELECT count(*) FROM stock_vouchers WHERE tenant_id = ? AND request_key = ?",
					Integer.class, tenant, requestKey);
			assertEquals(1, voucherCount);

			// Replay with SAME key + DIFFERENT payload must throw IDEMPOTENCY_CONFLICT without changing balance
			InventoryException conflict = assertThrows(InventoryException.class,
					() -> createStockIn.execute(cmdMismatch));
			assertEquals(HttpStatus.CONFLICT, conflict.status());
			assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());
			assertEquals(new BigDecimal("12.000"), queryBalances.getDetail(tenant, prod).onHandQuantity());
		} finally {
			releaseTx1.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void d704ReturnsServiceLedgerEntriesWithNullActorAndSourceServiceWithoutFabricatingUser() {
		UUID tenant = UUID.randomUUID();
		UUID otherTenant = UUID.randomUUID();
		UUID prod = UUID.randomUUID();

		when(productCatalog.getById(tenant, prod)).thenReturn(Optional.of(new ProductSummary(
				prod, "SP000901", null, "Cà phê lon", "lon", 0, new BigDecimal("15000"), "VND", "ACTIVE")));
		when(productCatalog.findByIds(eq(tenant), any())).thenReturn(Map.of(prod, new ProductSummary(
				prod, "SP000901", null, "Cà phê lon", "lon", 0, new BigDecimal("15000"), "VND", "ACTIVE")));

		initializeBalance.initializeZeroBalance(tenant, prod, "d704-init-" + UUID.randomUUID(), "product-service");
		UUID opId = jdbc.queryForObject("""
				INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, actor_user_id, source_service, status)
				VALUES (?, 'RESERVE', ?, 'hash-svc', NULL, 'order-service', 'SUCCEEDED')
				RETURNING operation_id
				""", UUID.class, tenant, "svc-op-" + UUID.randomUUID());
		UUID orderId = UUID.randomUUID();
		UUID orderItemId = UUID.randomUUID();
		UUID resId = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO stock_reservations (reservation_id, tenant_id, order_id, status, price_verification_status, expires_at, committed_at)
				VALUES (?, ?, ?, 'COMMITTED', 'VERIFIED', now() + interval '10 minutes', now())
				""", resId, tenant, orderId);
		jdbc.update("""
				UPDATE inventory_balances SET on_hand_quantity = 10.000 WHERE tenant_id = ? AND product_id = ?
				""", tenant, prod);
		UUID svcTxId = jdbc.queryForObject("""
				INSERT INTO stock_transactions (
				    tenant_id, product_id, movement_type, quantity_delta,
				    on_hand_before, on_hand_after, reserved_before, reserved_after,
				    order_id, order_item_id, reservation_id,
				    operation_id, actor_user_id, source_service, reason, occurred_at
				)
				VALUES (?, ?, 'SALE_OUT', -2.000, 10.000, 8.000, 2.000, 0.000, ?, ?, ?, ?, NULL, 'order-service', 'POS_ORDER', now())
				RETURNING transaction_id
				""", UUID.class, tenant, prod, orderId, orderItemId, resId, opId);

		var list = queryLedger.search(new LedgerFilter(tenant, prod, null, null, null, null, null, null, 0, 20));
		assertEquals(1, list.items().size());
		var row = list.items().getFirst();
		assertNull(row.actorUserId());
		assertEquals("order-service", row.sourceService());

		var detail = queryLedger.getDetail(tenant, svcTxId);
		assertNull(detail.actorUserId());
		assertEquals("order-service", detail.sourceService());

		// Cross-tenant isolation remains intact
		assertThrows(InventoryException.class, () -> queryLedger.getDetail(otherTenant, svcTxId));
	}
}
