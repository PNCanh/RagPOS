package com.ragpos.product_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.adapter.out.persistence.PostgresConstraintClassifier;
import com.ragpos.product_service.adapter.out.persistence.SkuSequenceGenerator;
import com.ragpos.product_service.application.command.ManageCategory;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs directly against an isolated PostgreSQL database migrated with REAL
 * infra/postgres/migrations/product_db/002_product_spec_extensions.sql (D2-01, D2-03, D2-04, D2-05, D2-08A/B).
 */
@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "PRODUCT_TEST_JDBC_URL", matches = ".+")
class ProductFoundationPostgresIntegrationTest {

	private static final UUID ACTOR_1 = UUID.fromString("00000000-0000-0000-0000-000000000101");
	private static final UUID ACTOR_2 = UUID.fromString("00000000-0000-0000-0000-000000000102");
	private static final UUID OWNER_1 = UUID.fromString("00000000-0000-0000-0000-000000000100");

	@Autowired
	private ManageCategory manageCategory;

	@Autowired
	private SkuSequenceGenerator skuSequenceGenerator;

	@Autowired
	private OperationRequestSupport operationRequestSupport;

	@Autowired
	private OperationLookupStore operationLookupStore;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		String jdbcUrl = System.getenv("PRODUCT_TEST_JDBC_URL");
		registry.add("spring.datasource.url", () -> jdbcUrl);
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("PRODUCT_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("PRODUCT_TEST_DB_PASSWORD", ""));
	}

	@Test
	void categoryIdempotencyV401AndBeforeAfterAuditWorkAtomically() {
		UUID tenantA = UUID.randomUUID();
		UUID tenantB = UUID.randomUUID();

		CategoryRecord cat1 = manageCategory.create(tenantA, ACTOR_1, "cat-create-1", "Đồ uống");
		CategoryRecord replay = manageCategory.create(tenantA, ACTOR_1, "cat-create-1", "  Đồ uống  ");
		assertEquals(cat1.categoryId(), replay.categoryId());
		assertEquals(1, categoryCount(tenantA));

		// D2-04: Verify CREATE audit recorded in operation_requests.result_data without leaking via lookup
		String createAction = jdbc.queryForObject("""
				SELECT result_data -> 'audit' ->> 'action' FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'CREATE_CATEGORY' AND request_key = 'cat-create-1'
				""", String.class, tenantA);
		assertEquals("CREATE", createAction);

		// Rename records before/after audit
		CategoryRecord renamed = manageCategory.rename(tenantA, ACTOR_1, "cat-rename-1", cat1.categoryId(), "Nước giải khát");
		assertEquals("Nước giải khát", renamed.categoryName());
		assertEquals("Đồ uống", jdbc.queryForObject("""
				SELECT result_data -> 'audit' -> 'before' ->> 'categoryName' FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'UPDATE_CATEGORY' AND request_key = 'cat-rename-1'
				""", String.class, tenantA));
		assertEquals("Nước giải khát", jdbc.queryForObject("""
				SELECT result_data -> 'audit' -> 'after' ->> 'categoryName' FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'UPDATE_CATEGORY' AND request_key = 'cat-rename-1'
				""", String.class, tenantA));

		// Same key in another tenant -> isolated
		CategoryRecord catB = manageCategory.create(tenantB, ACTOR_1, "cat-create-1", "Đồ uống");
		assertNotEquals(cat1.categoryId(), catB.categoryId());

		// Same key by another actor -> 403 without leaking
		ProductException otherActor = assertThrows(ProductException.class,
				() -> manageCategory.create(tenantA, ACTOR_2, "cat-create-1", "Đồ uống"));
		assertEquals(HttpStatus.FORBIDDEN, otherActor.status());

		// Duplicate category name rolls back operation_requests cleanly
		ProductException dupName = assertThrows(ProductException.class,
				() -> manageCategory.create(tenantA, ACTOR_1, "cat-dup-key", "Nước giải khát"));
		assertEquals("CATEGORY_NAME_DUPLICATE", dupName.code());
		assertEquals(0, jdbc.queryForObject(
				"SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND request_key = 'cat-dup-key'",
				Integer.class, tenantA));

		// V4-01: Deactivate then activate with same key -> IDEMPOTENCY_CONFLICT
		CategoryRecord cat2 = manageCategory.create(tenantA, ACTOR_1, "cat-create-2", "Bánh kẹo");
		CategoryRecord deactivated = manageCategory.deactivate(tenantA, ACTOR_1, "cat-toggle-key", cat1.categoryId());
		assertEquals(CategoryStatus.INACTIVE, deactivated.status());
		assertEquals("DEACTIVATE", jdbc.queryForObject("""
				SELECT result_data -> 'audit' ->> 'action' FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'UPDATE_CATEGORY' AND request_key = 'cat-toggle-key'
				""", String.class, tenantA));

		ProductException oppositeAction = assertThrows(ProductException.class,
				() -> manageCategory.activate(tenantA, ACTOR_1, "cat-toggle-key", cat1.categoryId()));
		assertEquals("IDEMPOTENCY_CONFLICT", oppositeAction.code());
		assertEquals(RejectionClass.IDEMPOTENCY_CONFLICT, oppositeAction.rejectionClass());

		// V4-01: Same key & action on different targetResourceId -> IDEMPOTENCY_CONFLICT
		ProductException differentTarget = assertThrows(ProductException.class,
				() -> manageCategory.deactivate(tenantA, ACTOR_1, "cat-toggle-key", cat2.categoryId()));
		assertEquals("IDEMPOTENCY_CONFLICT", differentTarget.code());
	}

	@Test
	void enforcesNullActorFailClosedMandatoryTxAndTerminalOperationStateGuards() {
		UUID tenant = UUID.randomUUID();
		TransactionTemplate tx = newTransactionTemplate();

		// D2-08A: Calling outside active transaction fails immediately
		assertThrows(RuntimeException.class, () -> skuSequenceGenerator.nextAvailableSku(tenant));
		assertThrows(RuntimeException.class, () -> operationRequestSupport.claimOrReplay(
				tenant, ProductOperationType.CREATE_CATEGORY, "no-tx-key", "a".repeat(64), ACTOR_1, "product-service"));

		// D2-03: Null actor passed in is rejected with 401
		ProductException nullActorIn = assertThrows(ProductException.class, () -> tx.execute(s ->
				operationRequestSupport.claimOrReplay(
						tenant, ProductOperationType.CREATE_CATEGORY, "null-in", "a".repeat(64), null, "product-service")));
		assertEquals(HttpStatus.UNAUTHORIZED, nullActorIn.status());

		// D2-03: Existing operation row with actor_user_id = NULL cannot be replayed by a user
		jdbc.update("""
				INSERT INTO operation_requests (
				    tenant_id, operation_type, request_key, request_hash, actor_user_id,
				    source_service, status, result_data
				) VALUES (?, 'CREATE_CATEGORY', 'null-existing', ?, NULL, 'external', 'SUCCEEDED', '{"ok":true}'::jsonb)
				""", tenant, "b".repeat(64));
		ProductException nullActorExisting = assertThrows(ProductException.class, () -> tx.execute(s ->
				operationRequestSupport.claimOrReplay(
						tenant, ProductOperationType.CREATE_CATEGORY, "null-existing", "b".repeat(64), ACTOR_1, "product-service")));
		assertEquals(HttpStatus.FORBIDDEN, nullActorExisting.status());

		// D2-08B: Terminal SUCCEEDED state cannot be overwritten by late markFailed
		UUID opId = tx.execute(s -> {
			var claim = operationRequestSupport.claimOrReplay(
					tenant, ProductOperationType.CREATE_CATEGORY, "term-key", "c".repeat(64), ACTOR_1, "product-service");
			operationRequestSupport.markSucceeded(tenant, claim.operationId(), "{\"done\":true}");
			return claim.operationId();
		});
		assertThrows(IllegalStateException.class, () -> tx.execute(s -> {
			operationRequestSupport.markFailed(tenant, opId, "late error");
			return null;
		}));
		assertEquals("SUCCEEDED", jdbc.queryForObject(
				"SELECT status FROM operation_requests WHERE tenant_id = ? AND operation_id = ?",
				String.class, tenant, opId));
	}

	@Test
	void concurrentRetryWhileFirstTransactionUncommittedBlocksOnDbLockAndReplaysSingleResult() throws Exception {
		UUID tenant = UUID.randomUUID();
		CountDownLatch tx1Inserted = new CountDownLatch(1);
		CountDownLatch releaseTx1 = new CountDownLatch(1);
		AtomicInteger holderPid = new AtomicInteger();
		AtomicInteger waiterPid = new AtomicInteger();
		TransactionTemplate txNew = newTransactionTemplate();

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<CategoryRecord> first = pool.submit(() -> txNew.execute(status -> {
				holderPid.set(currentBackendPid());
				CategoryRecord created = manageCategory.create(tenant, ACTOR_1, "concurrent-cat", "Hàng khô");
				tx1Inserted.countDown();
				try {
					assertTrue(releaseTx1.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new RuntimeException(ex);
				}
				return created;
			}));

			assertTrue(tx1Inserted.await(10, TimeUnit.SECONDS));
			Future<CategoryRecord> second = pool.submit(() -> txNew.execute(status -> {
				waiterPid.set(currentBackendPid());
				return manageCategory.create(tenant, ACTOR_1, "concurrent-cat", "Hàng khô");
			}));

			// D3-09B: Prove exact worker 2 backend PID is blocked by exact worker 1 backend PID on PostgreSQL lock
			assertTrue(awaitPostgresLockWaiter(holderPid, waiterPid, 5000),
					"Expected worker 2 to block on PostgreSQL unique-index lock held by worker 1");
			releaseTx1.countDown();

			CategoryRecord r1 = first.get(10, TimeUnit.SECONDS);
			CategoryRecord r2 = second.get(10, TimeUnit.SECONDS);
			assertEquals(r1.categoryId(), r2.categoryId());
			assertEquals(1, categoryCount(tenant));
		} finally {
			releaseTx1.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void operationLookupReadsRealOperationRequestsAndInitialStockIntentPermissions() {
		UUID tenantA = UUID.randomUUID();
		UUID tenantB = UUID.randomUUID();
		CategoryRecord cat = manageCategory.create(tenantA, ACTOR_1, "lookup-cat-1", "Gia vị");

		OperationStatusView ownerView = operationLookupStore.findByKey(
				tenantA, "CREATE_CATEGORY", "lookup-cat-1", OWNER_1, true, Set.of("product.manage")).orElseThrow();
		assertEquals("SUCCEEDED", ownerView.status());
		assertEquals(cat.categoryId(), ownerView.resourceId());

		assertTrue(operationLookupStore.findByKey(
				tenantA, "CREATE_CATEGORY", "lookup-cat-1", ACTOR_2, false, Set.of("product.manage")).isEmpty());
		assertTrue(operationLookupStore.findByKey(
				tenantB, "CREATE_CATEGORY", "lookup-cat-1", OWNER_1, true, Set.of("product.manage")).isEmpty());

		UUID productId = insertProductDirect(tenantA, "SP000010", "ACTIVE", ACTOR_1);
		jdbc.update("""
				INSERT INTO product_initial_stock_intents (
				    product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				    initial_quantity, status, attempt_actor_id, created_by
				) VALUES (?, ?, 'POSITIVE_INITIAL_STOCK', 'c-1', 's-1', 10.000, 'SUCCEEDED', ?, ?)
				""", productId, tenantA, ACTOR_1, ACTOR_1);
		jdbc.update("""
				INSERT INTO operation_requests (
				    tenant_id, operation_type, request_key, request_hash, actor_user_id,
				    source_service, status, result_data
				) VALUES (?, 'RETRY_INITIAL_STOCK', 'retry-pos-1', repeat('a', 64), ?, 'product-service',
				    'SUCCEEDED', CAST(? AS JSONB))
				""", tenantA, ACTOR_2, "{\"resourceId\":\"" + productId + "\",\"resourceCode\":\"SP000010\"}");

		OperationStatusView warehouseView = operationLookupStore.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "retry-pos-1", ACTOR_2, false, Set.of("inventory.stock_in")).orElseThrow();
		assertEquals("SUCCEEDED", warehouseView.initialStockStatus());

		ProductException managerDenied = assertThrows(ProductException.class, () -> operationLookupStore.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "retry-pos-1", OWNER_1, true, Set.of("product.manage")));
		assertEquals(HttpStatus.FORBIDDEN, managerDenied.status());
	}

	@Test
	void skuConcurrencyManualWinsBeforeAutoAndAutoWinsBeforeManualAndStressTest() throws Exception {
		UUID tenantAuto = UUID.randomUUID();
		CountDownLatch autoStart = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(8);
		TransactionTemplate txNew = newTransactionTemplate();
		try {
			Future<String> a1 = pool.submit(() -> {
				autoStart.await();
				return txNew.execute(s -> {
					String sku = skuSequenceGenerator.nextAvailableSku(tenantAuto);
					insertProductDirect(tenantAuto, sku, "ACTIVE", ACTOR_1);
					return sku;
				});
			});
			Future<String> a2 = pool.submit(() -> {
				autoStart.await();
				return txNew.execute(s -> {
					String sku = skuSequenceGenerator.nextAvailableSku(tenantAuto);
					insertProductDirect(tenantAuto, sku, "ACTIVE", ACTOR_1);
					return sku;
				});
			});
			autoStart.countDown();
			assertEquals(Set.of("SP000001", "SP000002"), Set.of(a1.get(10, TimeUnit.SECONDS), a2.get(10, TimeUnit.SECONDS)));

			// Manual SP000006 wins first -> concurrent auto blocks on FOR UPDATE then receives SP000007
			UUID tenantManualFirst = UUID.randomUUID();
			jdbc.update("INSERT INTO product_sku_sequences (tenant_id, last_number) VALUES (?, 5)", tenantManualFirst);
			CountDownLatch manualLocked = new CountDownLatch(1);
			CountDownLatch releaseManual = new CountDownLatch(1);
			AtomicInteger manualHolderPid = new AtomicInteger();
			AtomicInteger autoWaiterPid = new AtomicInteger();

			Future<String> manualTx = pool.submit(() -> txNew.execute(s -> {
				manualHolderPid.set(currentBackendPid());
				skuSequenceGenerator.lockSequenceForManualSkuIfFormatted(tenantManualFirst, "SP000006");
				manualLocked.countDown();
				try {
					assertTrue(releaseManual.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				insertProductDirect(tenantManualFirst, "SP000006", "ACTIVE", ACTOR_1);
				return "SP000006";
			}));
			assertTrue(manualLocked.await(10, TimeUnit.SECONDS));
			Future<String> autoAfterManual = pool.submit(() -> txNew.execute(s -> {
				autoWaiterPid.set(currentBackendPid());
				String sku = skuSequenceGenerator.nextAvailableSku(tenantManualFirst);
				insertProductDirect(tenantManualFirst, sku, "ACTIVE", ACTOR_1);
				return sku;
			}));
			assertTrue(awaitPostgresLockWaiter(manualHolderPid, autoWaiterPid, 5000),
					"Expected auto-SKU worker to block on sequence row lock");
			releaseManual.countDown();
			assertEquals("SP000006", manualTx.get(10, TimeUnit.SECONDS));
			assertEquals("SP000007", autoAfterManual.get(10, TimeUnit.SECONDS));

			// Auto SP000006 wins first -> concurrent manual blocks on FOR UPDATE then receives SKU_ALREADY_EXISTS
			UUID tenantAutoFirst = UUID.randomUUID();
			jdbc.update("INSERT INTO product_sku_sequences (tenant_id, last_number) VALUES (?, 5)", tenantAutoFirst);
			CountDownLatch autoLocked = new CountDownLatch(1);
			CountDownLatch releaseAuto = new CountDownLatch(1);
			AtomicInteger autoHolderPid = new AtomicInteger();
			AtomicInteger manualWaiterPid = new AtomicInteger();

			Future<String> autoTx = pool.submit(() -> txNew.execute(s -> {
				autoHolderPid.set(currentBackendPid());
				String sku = skuSequenceGenerator.nextAvailableSku(tenantAutoFirst);
				insertProductDirect(tenantAutoFirst, sku, "ACTIVE", ACTOR_1);
				autoLocked.countDown();
				try {
					assertTrue(releaseAuto.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				return sku;
			}));
			assertTrue(autoLocked.await(10, TimeUnit.SECONDS));
			Future<String> manualAfterAuto = pool.submit(() -> txNew.execute(s -> {
				manualWaiterPid.set(currentBackendPid());
				skuSequenceGenerator.lockSequenceForManualSkuIfFormatted(tenantAutoFirst, "SP000006");
				try {
					insertProductDirect(tenantAutoFirst, "SP000006", "ACTIVE", ACTOR_1);
					return "INSERTED";
				} catch (DataIntegrityViolationException ex) {
					return PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex).code();
				}
			}));
			assertTrue(awaitPostgresLockWaiter(autoHolderPid, manualWaiterPid, 5000),
					"Expected manual-SKU worker to block on sequence row lock");
			releaseAuto.countDown();
			assertEquals("SP000006", autoTx.get(10, TimeUnit.SECONDS));
			assertEquals("SKU_ALREADY_EXISTS", manualAfterAuto.get(10, TimeUnit.SECONDS));

			// Stress test (6 auto + 2 manual SP000003)
			UUID tenantStress = UUID.randomUUID();
			CountDownLatch go = new CountDownLatch(1);
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < 6; i++) {
				futures.add(pool.submit(() -> {
					go.await();
					return txNew.execute(s -> {
						String sku = skuSequenceGenerator.nextAvailableSku(tenantStress);
						insertProductDirect(tenantStress, sku, "ACTIVE", ACTOR_1);
						return "AUTO:" + sku;
					});
				}));
			}
			for (int i = 0; i < 2; i++) {
				futures.add(pool.submit(() -> {
					go.await();
					return txNew.execute(s -> {
						skuSequenceGenerator.lockSequenceForManualSkuIfFormatted(tenantStress, "SP000003");
						try {
							insertProductDirect(tenantStress, "SP000003", "ACTIVE", ACTOR_1);
							return "MANUAL:SP000003";
						} catch (DataIntegrityViolationException ex) {
							return "CONFLICT:" + PostgresConstraintClassifier.classifyUniqueViolation(ex)
									.orElseThrow(() -> ex).code();
						}
					});
				}));
			}
			go.countDown();

			Set<String> insertedSkus = new HashSet<>();
			int conflictCount = 0;
			for (Future<String> f : futures) {
				String outcome = f.get(15, TimeUnit.SECONDS);
				if (outcome.startsWith("CONFLICT:")) {
					assertEquals("CONFLICT:SKU_ALREADY_EXISTS", outcome);
					conflictCount++;
				} else {
					String sku = outcome.substring(outcome.indexOf(':') + 1);
					assertTrue(insertedSkus.add(sku), "Duplicate SKU inserted: " + sku);
				}
			}
			assertTrue(conflictCount >= 1);
			assertEquals(8 - conflictCount, insertedSkus.size());
		} finally {
			pool.shutdownNow();
		}
	}

	private int currentBackendPid() {
		Integer pid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
		return pid == null ? -1 : pid;
	}

	private boolean awaitPostgresLockWaiter(AtomicInteger holderPid, AtomicInteger waiterPid, long timeoutMs) {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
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
					return true;
				}
			}
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
		}
		return false;
	}

	private TransactionTemplate newTransactionTemplate() {
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		return tx;
	}

	private int categoryCount(UUID tenantId) {
		return jdbc.queryForObject("SELECT count(*) FROM categories WHERE tenant_id = ?", Integer.class, tenantId);
	}

	private UUID insertProductDirect(UUID tenantId, String sku, String status, UUID modifiedBy) {
		return jdbc.queryForObject("""
				INSERT INTO products (
				    tenant_id, sku, product_name, unit_code, quantity_scale, selling_price, currency, status, modified_by
				) VALUES (?, ?, ?, 'chai', 0, 10000.00, 'VND', ?, ?)
				RETURNING product_id
				""", UUID.class, tenantId, sku, "SP " + sku, status, modifiedBy);
	}
}
