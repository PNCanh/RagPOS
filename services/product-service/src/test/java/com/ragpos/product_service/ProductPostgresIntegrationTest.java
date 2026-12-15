package com.ragpos.product_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.ragpos.product_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.application.command.CreateProduct;
import com.ragpos.product_service.application.command.ManageCategory;
import com.ragpos.product_service.application.command.RetryInitialStock;
import com.ragpos.product_service.application.command.UpdateProduct;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.application.port.out.InitialStockStore;
import com.ragpos.product_service.application.port.out.InitialStockStore.ClaimStatus;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.ProvisionOutcome;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Full PostgreSQL integration tests for Plan 01 Tasks 4, 5, and 6 running against
 * a real migrated product_db (002_product_spec_extensions.sql).
 */
@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "PRODUCT_TEST_JDBC_URL", matches = ".+")
class ProductPostgresIntegrationTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000200");

	@Autowired
	private CreateProduct createProduct;

	@Autowired
	private UpdateProduct updateProduct;

	@Autowired
	private QueryProducts queryProducts;

	@Autowired
	private ManageCategory manageCategory;

	@Autowired
	private RetryInitialStock retryInitialStock;

	@Autowired
	private InitialStockStore initialStockStore;

	@Autowired
	private OperationRequestSupport operations;

	@Autowired
	private OperationLookupStore operationLookupStore;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private JdbcTemplate jdbc;

	@MockitoBean
	private InventoryProvisionClient inventoryClient;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		String jdbcUrl = System.getenv("PRODUCT_TEST_JDBC_URL");
		registry.add("spring.datasource.url", () -> jdbcUrl);
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("PRODUCT_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("PRODUCT_TEST_DB_PASSWORD", ""));
	}

	@Test
	void createProductReplaysLiveInitialStockStatusAndProtectsBarcodeHistoryAndInactiveCategory() {
		UUID tenant = UUID.randomUUID();
		CategoryRecord activeCat = manageCategory.create(tenant, OWNER, "c-act", "Đồ uống");
		CategoryRecord inactiveCat = manageCategory.create(tenant, OWNER, "c-inact", "Danh mục cũ");
		manageCategory.deactivate(tenant, OWNER, "c-deact", inactiveCat.categoryId());

		// Assigning INACTIVE category rejected before creating product
		ProductException inactiveEx = assertThrows(ProductException.class, () -> createProduct.execute(
				new CreateProduct.Command(tenant, OWNER, Set.of("product.manage"), "p-inact",
						"Trà xanh", null, "00A1", "chai", new BigDecimal("10000"), inactiveCat.categoryId(), null)));
		assertEquals("CATEGORY_INACTIVE", inactiveEx.code());

		// First create: Inventory times out -> product committed with RETRY_REQUIRED
		when(inventoryClient.initializeZeroBalance(eq(tenant), any(), any()))
				.thenReturn(new ProvisionOutcome.TransientFailure("TIMEOUT", "Timeout"));

		var createCmd = new CreateProduct.Command(tenant, OWNER, Set.of("product.manage"), "p-create-1",
				"Nước suối", null, "00A1", "chai", new BigDecimal("10000"), activeCat.categoryId(), null);
		ProductView created = createProduct.execute(createCmd);
		assertEquals("SP000001", created.sku());
		assertEquals("00A1", created.barcode());
		assertEquals(InitialStockIntentType.ZERO_BALANCE_INIT, created.initialStockIntentType());
		assertEquals(InitialStockStatus.RETRY_REQUIRED, created.initialStockStatus());

		// Retry succeeds -> live status becomes SUCCEEDED
		when(inventoryClient.initializeZeroBalance(eq(tenant), eq(created.productId()), any()))
				.thenReturn(new ProvisionOutcome.Succeeded(null));
		var retried = retryInitialStock.retryForProduct(tenant, OWNER, Set.of("product.manage"), created.productId(), "r-1");
		assertEquals(InitialStockStatus.SUCCEEDED, retried.status());

		// Replay POST /api/products returns same productId/SKU AND live SUCCEEDED status (V2-02)
		ProductView replayed = createProduct.execute(createCmd);
		assertEquals(created.productId(), replayed.productId());
		assertEquals("SP000001", replayed.sku());
		assertEquals(InitialStockStatus.SUCCEEDED, replayed.initialStockStatus());
	}

	@Test
	void updatePreservesOldBarcodesAllowsSelfReuseRejectsStaleVersionAndTracksPriceUpdatedAt() {
		UUID tenant = UUID.randomUUID();
		when(inventoryClient.initializeZeroBalance(eq(tenant), any(), any()))
				.thenReturn(new ProvisionOutcome.Succeeded(null));

		ProductView pX = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage"), "px-1",
				"Sản phẩm X", null, "00A1", "chai", new BigDecimal("20000"), null, null));
		ProductView pY = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage"), "py-1",
				"Sản phẩm Y", null, null, "chai", new BigDecimal("15000"), null, null));

		// X changes barcode 00A1 -> 00B2 (version 0 -> 1)
		ProductView v1 = updateProduct.update(new UpdateProduct.UpdateCommand(
				tenant, OWNER, pX.productId(), 0L, "upd-1", "Sản phẩm X", true, "00B2", false, null, new BigDecimal("20000")));
		assertEquals(1L, v1.version());
		assertEquals("00B2", v1.barcode());

		// Replay upd-1 returns historical snapshot BEFORE checking expectedVersion (version is already 1)
		ProductView v1Replay = updateProduct.update(new UpdateProduct.UpdateCommand(
				tenant, OWNER, pX.productId(), 0L, "upd-1", "Sản phẩm X", true, "00B2", false, null, new BigDecimal("20000")));
		assertEquals(1L, v1Replay.version());

		// X clears barcode to null (version 1 -> 2)
		ProductView v2 = updateProduct.update(new UpdateProduct.UpdateCommand(
				tenant, OWNER, pX.productId(), 1L, "upd-2", "Sản phẩm X", true, null, false, null, new BigDecimal("25000")));
		assertEquals(2L, v2.version());
		assertNull(v2.barcode());
		assertTrue(!v2.priceUpdatedAt().isBefore(pX.priceUpdatedAt()));

		// Active lookup by old barcode 00A1 or 00B2 returns empty
		assertTrue(queryProducts.internalLookup(tenant, null, "00A1", true, 10).isEmpty());
		assertTrue(queryProducts.internalLookup(tenant, null, "00B2", true, 10).isEmpty());

		// Assigning X's old barcode 00A1 to Y -> 409 BARCODE_RESERVED
		ProductException reservedEx = assertThrows(ProductException.class, () -> updateProduct.update(
				new UpdateProduct.UpdateCommand(
						tenant, OWNER, pY.productId(), 0L, "upd-y-1", "Sản phẩm Y", true, "00A1", false, null, new BigDecimal("15000"))));
		assertEquals("BARCODE_RESERVED", reservedEx.code());

		// X re-assigning its OWN old barcode 00A1 succeeds
		ProductView v3 = updateProduct.update(new UpdateProduct.UpdateCommand(
				tenant, OWNER, pX.productId(), 2L, "upd-3", "Sản phẩm X", true, "00A1", false, null, new BigDecimal("25000")));
		assertEquals(3L, v3.version());
		assertEquals("00A1", v3.barcode());

		// Stale expectedVersion -> 409 VERSION_CONFLICT
		ProductException staleEx = assertThrows(ProductException.class, () -> updateProduct.update(
				new UpdateProduct.UpdateCommand(
						tenant, OWNER, pX.productId(), 1L, "upd-stale", "Sản phẩm X", false, null, false, null, new BigDecimal("30000"))));
		assertEquals(HttpStatus.CONFLICT, staleEx.status());
		assertEquals("VERSION_CONFLICT", staleEx.code());

		// Discontinue & reactivate lifecycle
		ProductView disc = updateProduct.changeStatus(tenant, OWNER, pX.productId(), ProductStatus.DISCONTINUED, 3L, "disc-1");
		assertEquals(ProductStatus.DISCONTINUED, disc.status());
		assertEquals(4L, disc.version());
		assertTrue(queryProducts.internalLookup(tenant, null, "00A1", true, 10).isEmpty());
		assertEquals(1, queryProducts.internalLookup(tenant, null, "00A1", false, 10).size());

		ProductView react = updateProduct.changeStatus(tenant, OWNER, pX.productId(), ProductStatus.ACTIVE, 4L, "react-1");
		assertEquals(ProductStatus.ACTIVE, react.status());
		assertEquals(5L, react.version());
	}

	@Test
	void initialStockStoreLeaseFencingRotatesKeyOnFailedAndRejectsStaleUpdatesOnRealPostgres() {
		UUID tenant = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		when(inventoryClient.recordPositiveInitialStock(eq(tenant), any(), any(), any(), any()))
				.thenReturn(new ProvisionOutcome.DefinitiveFailure("INVALID_UNIT", "Definitive reject"));

		ProductView created = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "p-lease-1",
				"Gạo ST25", null, null, "kg", new BigDecimal("25000"), null, new BigDecimal("10.5")));
		assertEquals(InitialStockStatus.FAILED, created.initialStockStatus());

		Instant t0 = Instant.now();
		// Sweeper skips FAILED
		var sweeperClaim = initialStockStore.claimForAttempt(tenant, created.productId(), false, null, t0, Duration.ofSeconds(30));
		assertEquals(ClaimStatus.SKIPPED_FAILED_FOR_SWEEPER, sweeperClaim.status());

		// Manual retry from FAILED rotates attempt_version 1 -> 2 and stock_in_request_key v1 -> v2
		var manualClaim = initialStockStore.claimForAttempt(tenant, created.productId(), true, OWNER, t0, Duration.ofSeconds(30));
		assertEquals(ClaimStatus.CLAIMED, manualClaim.status());
		assertEquals(2L, manualClaim.intent().attemptVersion());
		assertEquals("init-pos:" + created.productId() + ":v2", manualClaim.intent().stockInRequestKey());

		// Concurrent second claim while lease active -> IN_PROGRESS
		var concurrentClaim = initialStockStore.claimForAttempt(tenant, created.productId(), true, OWNER, t0.plusSeconds(5), Duration.ofSeconds(30));
		assertEquals(ClaimStatus.IN_PROGRESS, concurrentClaim.status());

		// Stale worker from v1 with wrong leaseToken gets affectedRows == 0 (false)
		assertFalse(initialStockStore.recordFencedFailure(
				tenant, created.productId(), "init-pos:" + created.productId() + ":v1", 1L, UUID.randomUUID(),
				InitialStockStatus.RETRY_REQUIRED, t0.plusSeconds(60), "STALE", "stale"));

		// Valid lease records SUCCEEDED
		assertTrue(initialStockStore.recordFencedSuccess(
				tenant, created.productId(), manualClaim.intent().stockInRequestKey(), 2L,
				manualClaim.intent().leaseToken(), voucherId));

		// Late failure after SUCCEEDED gets false and never overwrites SUCCEEDED
		assertFalse(initialStockStore.recordFencedFailure(
				tenant, created.productId(), manualClaim.intent().stockInRequestKey(), 2L,
				manualClaim.intent().leaseToken(), InitialStockStatus.FAILED, null, "LATE", "late"));

		var finalState = initialStockStore.findByProductId(tenant, created.productId()).orElseThrow();
		assertEquals(InitialStockStatus.SUCCEEDED, finalState.status());
		assertEquals(voucherId, finalState.inventoryVoucherId());
		assertNotEquals(0, jdbc.queryForObject(
				"SELECT count(*) FROM product_change_logs WHERE tenant_id = ? AND product_id = ?",
				Integer.class, tenant, created.productId()));
	}

	@Test
	void d301ManualRetryRecoversFromAllCrashPointsAndSchedulerReconcilesStaleOps() {
		UUID tenant = UUID.randomUUID();
		UUID staff = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);

		when(inventoryClient.recordPositiveInitialStock(eq(tenant), any(), any(), any(), any()))
				.thenReturn(new ProvisionOutcome.TransientFailure("TIMEOUT", "Timeout"));

		ProductView p1 = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "c1-create",
				"Sữa hộp A", null, null, "hop", new BigDecimal("15000"), null, new BigDecimal("10")));

		// Crash 1: after claim public RETRY_INITIAL_STOCK PROCESSING, before claim intent
		String retryKey1 = "crash-1";
		String retryHash1 = CanonicalRequestHasher.hash(
				ProductOperationType.RETRY_INITIAL_STOCK, p1.productId(), "retry", Map.of());
		tx.executeWithoutResult(s -> operations.claimOrResumeRetryOperation(
				tenant, retryKey1, retryHash1, staff, "product-service", p1.productId()));

		// Resume with SAME key -> completes cleanly and transitions both intent & op to SUCCEEDED
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(p1.productId()), eq(OWNER), any(), eq("init-pos:" + p1.productId() + ":v1")))
				.thenReturn(new ProvisionOutcome.Succeeded(voucherId));
		var res1 = retryInitialStock.retryForProduct(tenant, staff, Set.of("inventory.stock_in"), p1.productId(), retryKey1);
		assertEquals(InitialStockStatus.SUCCEEDED, res1.status());
		assertEquals("SUCCEEDED", operationLookupStore.findByKey(
				tenant, "RETRY_INITIAL_STOCK", retryKey1, staff, false, Set.of("inventory.stock_in"))
				.orElseThrow().status());

		// Crash 2/3 & Scheduler takeover: op PROCESSING + expired intent lease -> scheduler finishes -> op is SUCCEEDED & retry with same key replays without HTTP
		ProductView p2 = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "c2-create",
				"Sữa hộp B", null, null, "hop", new BigDecimal("18000"), null, new BigDecimal("4")));
		String retryKey2 = "crash-2-sched";
		String retryHash2 = CanonicalRequestHasher.hash(
				ProductOperationType.RETRY_INITIAL_STOCK, p2.productId(), "retry", Map.of());
		tx.executeWithoutResult(s -> operations.claimOrResumeRetryOperation(
				tenant, retryKey2, retryHash2, staff, "product-service", p2.productId()));
		// Simulate expired lease
		initialStockStore.claimForAttempt(tenant, p2.productId(), true, staff, Instant.now().minusSeconds(120), Duration.ofSeconds(30));
		UUID voucher2 = UUID.randomUUID();
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(p2.productId()), eq(OWNER), any(), eq("init-pos:" + p2.productId() + ":v1")))
				.thenReturn(new ProvisionOutcome.Succeeded(voucher2));

		int swept = retryInitialStock.sweepPendingAndRetryableIntents(Instant.now().plusSeconds(60));
		assertTrue(swept >= 1);
		assertEquals("SUCCEEDED", operationLookupStore.findByKey(
				tenant, "RETRY_INITIAL_STOCK", retryKey2, staff, false, Set.of("inventory.stock_in"))
				.orElseThrow().status());

		// Resuming same key after crash4 returns SUCCEEDED without calling Inventory again
		var res2 = retryInitialStock.retryForProduct(tenant, staff, Set.of("inventory.stock_in"), p2.productId(), retryKey2);
		assertEquals(voucher2, res2.inventoryVoucherId());
	}

	@Test
	void d303KeepsAttemptActorIdAcrossManualRetryAndSchedulerAndD309cReplaysCreationSnapshot() {
		UUID tenant = UUID.randomUUID();
		UUID staffB = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();

		when(inventoryClient.recordPositiveInitialStock(eq(tenant), any(), any(), any(), any()))
				.thenReturn(new ProvisionOutcome.DefinitiveFailure("INVALID_DATA", "Rejected definitively"));

		// Owner creates product (v1 attemptActorId = OWNER)
		ProductView created = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "d303-create",
				"Đường trắng", null, "893123456", "kg", new BigDecimal("22000"), null, new BigDecimal("2.500")));
		assertEquals(InitialStockStatus.FAILED, created.initialStockStatus());

		// Staff B manually retries from FAILED -> rotates to v2 and attemptActorId = staffB, gets transient timeout
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(created.productId()), eq(staffB), any(), eq("init-pos:" + created.productId() + ":v2")))
				.thenReturn(new ProvisionOutcome.TransientFailure("TIMEOUT", "Temporary timeout"));

		var retryB = retryInitialStock.retryForProduct(tenant, staffB, Set.of("inventory.stock_in"), created.productId(), "retry-b-1");
		assertEquals(InitialStockStatus.RETRY_REQUIRED, retryB.status());
		assertEquals(staffB, initialStockStore.findByProductId(tenant, created.productId()).orElseThrow().attemptActorId());

		// Scheduler sweeps v2 -> MUST pass staffB (attemptActorId), NEVER OWNER
		jdbc.update("UPDATE product_initial_stock_intents SET next_retry_at = ? WHERE tenant_id = ? AND product_id = ?",
				Timestamp.from(Instant.now().minusSeconds(10)), tenant, created.productId());
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(created.productId()), eq(staffB), any(), eq("init-pos:" + created.productId() + ":v2")))
				.thenReturn(new ProvisionOutcome.Succeeded(voucherId));

		assertEquals(1, retryInitialStock.sweepPendingAndRetryableIntents(Instant.now()));
		assertEquals(InitialStockStatus.SUCCEEDED,
				initialStockStore.findByProductId(tenant, created.productId()).orElseThrow().status());

		// D3-09C: UpdateProduct mutates product, then replay CreateProduct returns original snapshot + live SUCCEEDED initial stock
		updateProduct.update(new UpdateProduct.UpdateCommand(
				tenant, OWNER, created.productId(), 0L, "upd-after-create",
				"Đường tinh luyện mới", true, "893999999", false, null, new BigDecimal("28000")));

		ProductView replayedCreate = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "d303-create",
				"Đường trắng", null, "893123456", "kg", new BigDecimal("22000"), null, new BigDecimal("2.500")));
		assertEquals("Đường trắng", replayedCreate.productName());
		assertEquals(0, new BigDecimal("22000").compareTo(replayedCreate.sellingPrice()));
		assertEquals("893123456", replayedCreate.barcode());
		assertEquals(0L, replayedCreate.version());
		assertEquals(InitialStockStatus.SUCCEEDED, replayedCreate.initialStockStatus());
		assertEquals(voucherId, replayedCreate.inventoryVoucherId());
	}

	@Test
	void d402CatalogKeysetPaginationReturnsFullDatasetOver100ProductsAndD403ReconcilesFailedAndConcurrentOps() {
		UUID tenant = UUID.randomUUID();
		UUID staff = UUID.randomUUID();

		when(inventoryClient.initializeZeroBalance(eq(tenant), any(), any()))
				.thenReturn(new ProvisionOutcome.Succeeded(null));

		// D4-02: Create 105 products -> verify internalCatalogPage(size=40) walks every item with zero drops/duplicates
		for (int i = 1; i <= 105; i++) {
			createProduct.execute(new CreateProduct.Command(
					tenant, OWNER, Set.of("product.manage"), "cat-" + i,
					"Sản phẩm " + i, null, null, "cai", new BigDecimal("1000"), null, BigDecimal.ZERO));
		}
		java.util.List<UUID> seenIds = new java.util.ArrayList<>();
		UUID cursor = null;
		int pageCount = 0;
		do {
			var page = queryProducts.internalCatalogPage(tenant, null, false, cursor, 40);
			page.items().forEach(item -> seenIds.add(item.productId()));
			cursor = page.hasMore() ? page.nextAfterProductId() : null;
			pageCount++;
		} while (cursor != null);

		assertEquals(3, pageCount);
		assertEquals(105, seenIds.size());
		assertEquals(105, Set.copyOf(seenIds).size());

		// D4-03 scenario 1 & 2: Scheduler definitive failure reconciles manual retry PROCESSING op; crashed FAILED op stays FAILED on same key
		when(inventoryClient.recordPositiveInitialStock(eq(tenant), any(), any(), any(), any()))
				.thenReturn(new ProvisionOutcome.TransientFailure("TIMEOUT", "Temporary timeout"));

		ProductView p1 = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "d403-p1",
				"Sữa D4-03 A", null, null, "hop", new BigDecimal("12000"), null, new BigDecimal("5")));

		var retry1 = retryInitialStock.retryForProduct(tenant, staff, Set.of("inventory.stock_in"), p1.productId(), "d403-k1");
		assertEquals(InitialStockStatus.RETRY_REQUIRED, retry1.status());

		// Scheduler runs v1 later and receives DEFINITIVE failure -> reconciles op(d403-k1) to FAILED
		jdbc.update("UPDATE product_initial_stock_intents SET next_retry_at = ? WHERE tenant_id = ? AND product_id = ?",
				Timestamp.from(Instant.now().minusSeconds(10)), tenant, p1.productId());
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(p1.productId()), eq(OWNER), any(), eq("init-pos:" + p1.productId() + ":v1")))
				.thenReturn(new ProvisionOutcome.DefinitiveFailure("INVALID_UNIT", "Sai đơn vị"));
		assertEquals(1, retryInitialStock.sweepPendingAndRetryableIntents(Instant.now()));

		var opAfterSchedFail = operationLookupStore.findByKey(
				tenant, "RETRY_INITIAL_STOCK", "d403-k1", staff, false, Set.of("inventory.stock_in")).orElseThrow();
		assertEquals("FAILED", opAfterSchedFail.status());

		// Scenario 2 & 4: Simulate crash right after intent FAILED on v1 while d403-k-crash stays PROCESSING bound to v1,
		// then another key d403-k2 starts v2 -> resuming d403-k-crash MUST fail without touching v2!
		ProductView p2 = createProduct.execute(new CreateProduct.Command(
				tenant, OWNER, Set.of("product.manage", "inventory.stock_in"), "d403-p2",
				"Sữa D4-03 B", null, null, "hop", new BigDecimal("14000"), null, new BigDecimal("6")));
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(p2.productId()), eq(OWNER), any(), eq("init-pos:" + p2.productId() + ":v1")))
				.thenReturn(new ProvisionOutcome.DefinitiveFailure("INVALID_UNIT", "Sai đơn vị"));
		// Record a crashed op bound to v1
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		String retryHash = CanonicalRequestHasher.hash(ProductOperationType.RETRY_INITIAL_STOCK, p2.productId(), "retry", Map.of());
		UUID crashOpId = tx.execute(s -> operations.claimOrResumeRetryOperation(
				tenant, "d403-k-crash", retryHash, staff, "product-service", p2.productId()).operationId());
		jdbc.update("UPDATE operation_requests SET result_data = CAST(? AS JSONB) WHERE operation_id = ?",
				"{\"resourceId\":\"" + p2.productId() + "\",\"productId\":\"" + p2.productId() + "\",\"attemptVersion\":1}",
				crashOpId);
		// Force intent back to FAILED on v1 as if crash happened after v1 failed before crashOp finalized
		jdbc.update("UPDATE product_initial_stock_intents SET status = 'FAILED', attempt_version = 1 WHERE tenant_id = ? AND product_id = ?",
				tenant, p2.productId());

		// Same crashed key resumes -> sees FAILED, marks op FAILED, stays on attemptVersion 1
		var resumedFailed = retryInitialStock.retryForProduct(tenant, staff, Set.of("inventory.stock_in"), p2.productId(), "d403-k-crash");
		assertEquals(InitialStockStatus.FAILED, resumedFailed.status());
		assertEquals(1L, initialStockStore.findByProductId(tenant, p2.productId()).orElseThrow().attemptVersion());
		// Subsequent call with same key sees FAILED op -> throws conflict
		assertThrows(ProductException.class, () -> retryInitialStock.retryForProduct(
				tenant, staff, Set.of("inventory.stock_in"), p2.productId(), "d403-k-crash"));

		// Fresh key rotates v1 -> v2 and succeeds
		UUID voucherP2 = UUID.randomUUID();
		when(inventoryClient.recordPositiveInitialStock(
				eq(tenant), eq(p2.productId()), eq(OWNER), any(), eq("init-pos:" + p2.productId() + ":v2")))
				.thenReturn(new ProvisionOutcome.Succeeded(voucherP2));
		var rotatedOk = retryInitialStock.retryForProduct(tenant, OWNER, Set.of("inventory.stock_in"), p2.productId(), "d403-k2");
		assertEquals(InitialStockStatus.SUCCEEDED, rotatedOk.status());
		assertEquals(2L, initialStockStore.findByProductId(tenant, p2.productId()).orElseThrow().attemptVersion());
	}
}
