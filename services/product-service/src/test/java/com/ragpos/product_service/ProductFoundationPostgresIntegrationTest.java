package com.ragpos.product_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.adapter.out.persistence.PostgresConstraintClassifier;
import com.ragpos.product_service.adapter.out.persistence.SkuSequenceGenerator;
import com.ragpos.product_service.application.command.ManageCategory;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;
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

@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "PRODUCT_TEST_JDBC_URL", matches = ".+")
class ProductFoundationPostgresIntegrationTest {

	private static final String SCHEMA = "product_test_" + UUID.randomUUID().toString().replace("-", "");
	private static final UUID ACTOR_1 = UUID.fromString("00000000-0000-0000-0000-000000000101");
	private static final UUID ACTOR_2 = UUID.fromString("00000000-0000-0000-0000-000000000102");
	private static final UUID OWNER_1 = UUID.fromString("00000000-0000-0000-0000-000000000100");

	@Autowired
	private ManageCategory manageCategory;

	@Autowired
	private SkuSequenceGenerator skuSequenceGenerator;

	@Autowired
	private OperationLookupStore operationLookupStore;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) throws IOException {
		JdbcTemplate root = new JdbcTemplate(testDatabase(null));
		root.execute("CREATE SCHEMA " + SCHEMA);
		JdbcTemplate schemaJdbc = new JdbcTemplate(testDatabase(SCHEMA));
		Path infraSql = Path.of("..", "..", "infra", "postgres", "sql");
		schemaJdbc.execute(Files.readString(infraSql.resolve("02_product.sql")));
		schemaJdbc.execute(Files.readString(infraSql.resolve("common/operation_requests.sql")));
		schemaJdbc.execute("""
				ALTER TABLE products
				    ADD COLUMN version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
				    ADD COLUMN price_updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
				CREATE TABLE product_sku_sequences (
				    tenant_id UUID PRIMARY KEY,
				    last_number BIGINT NOT NULL DEFAULT 0 CHECK (last_number >= 0)
				);
				CREATE TABLE product_barcode_history (
				    history_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
				    tenant_id UUID NOT NULL,
				    product_id UUID NOT NULL,
				    barcode VARCHAR(80) NOT NULL CHECK (btrim(barcode) <> ''),
				    is_current BOOLEAN NOT NULL,
				    changed_by UUID NOT NULL,
				    changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
				    UNIQUE (tenant_id, barcode),
				    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
				);
				CREATE UNIQUE INDEX product_barcode_history_current_idx
				    ON product_barcode_history (tenant_id, product_id) WHERE is_current = true;
				CREATE TABLE product_change_logs (
				    log_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
				    tenant_id UUID NOT NULL,
				    product_id UUID NOT NULL,
				    action VARCHAR(30) NOT NULL CHECK (btrim(action) <> ''),
				    before_data JSONB,
				    after_data JSONB,
				    actor_user_id UUID NOT NULL,
				    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
				    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
				);
				CREATE TABLE product_initial_stock_intents (
				    product_id UUID PRIMARY KEY,
				    tenant_id UUID NOT NULL,
				    intent_type VARCHAR(30) NOT NULL CHECK (intent_type IN ('ZERO_BALANCE_INIT','POSITIVE_INITIAL_STOCK')),
				    create_request_key VARCHAR(128) NOT NULL CHECK (btrim(create_request_key) <> ''),
				    stock_in_request_key VARCHAR(128) NOT NULL CHECK (btrim(stock_in_request_key) <> ''),
				    attempt_version BIGINT NOT NULL DEFAULT 1 CHECK (attempt_version >= 1),
				    initial_quantity NUMERIC(18,3) NOT NULL CHECK (initial_quantity >= 0),
				    status VARCHAR(25) NOT NULL CHECK (status IN ('PENDING','RETRY_REQUIRED','SUCCEEDED','FAILED')),
				    inventory_voucher_id UUID,
				    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
				    lease_token UUID,
				    locked_until TIMESTAMPTZ,
				    next_retry_at TIMESTAMPTZ,
				    last_error_code VARCHAR(60),
				    last_error TEXT,
				    created_by UUID NOT NULL,
				    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
				    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
				    CHECK (
				        (intent_type = 'ZERO_BALANCE_INIT' AND initial_quantity = 0)
				        OR (intent_type = 'POSITIVE_INITIAL_STOCK' AND initial_quantity > 0)
				    ),
				    UNIQUE (tenant_id, product_id),
				    UNIQUE (tenant_id, stock_in_request_key),
				    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
				);
				""");
		registry.add("spring.datasource.url", () -> testDatabase(SCHEMA).getURL());
		registry.add("spring.datasource.username", () -> testDatabase(SCHEMA).getUser());
		registry.add("spring.datasource.password", () -> testDatabase(SCHEMA).getPassword());
	}

	@AfterAll
	static void removeSchema() {
		new JdbcTemplate(testDatabase(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
	}

	@Test
	void categoryIdempotencyReplaysDistinguishesV401ActionsIsolatesTenantsAndActorsAndRollsBackOnError() {
		UUID tenantA = UUID.randomUUID();
		UUID tenantB = UUID.randomUUID();

		// 1. Create + replay -> no duplicate row
		CategoryRecord cat1 = manageCategory.create(tenantA, ACTOR_1, "cat-create-1", "Đồ uống");
		CategoryRecord replay = manageCategory.create(tenantA, ACTOR_1, "cat-create-1", "  Đồ uống  ");
		assertEquals(cat1.categoryId(), replay.categoryId());
		assertEquals(1, categoryCount(tenantA));

		// 2. Same key in another tenant -> isolated
		CategoryRecord catB = manageCategory.create(tenantB, ACTOR_1, "cat-create-1", "Đồ uống");
		assertNotEquals(cat1.categoryId(), catB.categoryId());

		// 3. Same key by another actor in same tenant -> 403 without leaking
		ProductException otherActor = assertThrows(ProductException.class,
				() -> manageCategory.create(tenantA, ACTOR_2, "cat-create-1", "Đồ uống"));
		assertEquals(HttpStatus.FORBIDDEN, otherActor.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, otherActor.rejectionClass());

		// 4. Duplicate category name rolls back operation_requests cleanly
		ProductException dupName = assertThrows(ProductException.class,
				() -> manageCategory.create(tenantA, ACTOR_1, "cat-dup-key", "Đồ uống"));
		assertEquals(HttpStatus.CONFLICT, dupName.status());
		assertEquals("CATEGORY_NAME_DUPLICATE", dupName.code());
		assertEquals(RejectionClass.DEFINITIVE_BUSINESS_REJECTION, dupName.rejectionClass());
		assertEquals(0, jdbc.queryForObject(
				"SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND request_key = 'cat-dup-key'",
				Integer.class, tenantA));

		// 5. V4-01: Deactivate with key -> same key with activate (opposite empty-body action) -> IDEMPOTENCY_CONFLICT
		CategoryRecord cat2 = manageCategory.create(tenantA, ACTOR_1, "cat-create-2", "Bánh kẹo");
		CategoryRecord deactivated = manageCategory.deactivate(tenantA, ACTOR_1, "cat-toggle-key", cat1.categoryId());
		assertEquals(CategoryStatus.INACTIVE, deactivated.status());

		ProductException oppositeAction = assertThrows(ProductException.class,
				() -> manageCategory.activate(tenantA, ACTOR_1, "cat-toggle-key", cat1.categoryId()));
		assertEquals(HttpStatus.CONFLICT, oppositeAction.status());
		assertEquals("IDEMPOTENCY_CONFLICT", oppositeAction.code());
		assertEquals(RejectionClass.IDEMPOTENCY_CONFLICT, oppositeAction.rejectionClass());
		// Original operation and category status untouched
		assertEquals("INACTIVE", jdbc.queryForObject(
				"SELECT status FROM categories WHERE tenant_id = ? AND category_id = ?",
				String.class, tenantA, cat1.categoryId()));

		// 6. V4-01: Same key & action on different targetResourceId -> IDEMPOTENCY_CONFLICT
		ProductException differentTarget = assertThrows(ProductException.class,
				() -> manageCategory.deactivate(tenantA, ACTOR_1, "cat-toggle-key", cat2.categoryId()));
		assertEquals("IDEMPOTENCY_CONFLICT", differentTarget.code());
		assertEquals(RejectionClass.IDEMPOTENCY_CONFLICT, differentTarget.rejectionClass());
	}

	@Test
	void concurrentRetryWhileFirstTransactionUncommittedWaitsAndReplaysSingleResult() throws Exception {
		UUID tenant = UUID.randomUUID();
		CountDownLatch tx1Inserted = new CountDownLatch(1);
		CountDownLatch releaseTx1 = new CountDownLatch(1);
		TransactionTemplate txNew = newTransactionTemplate();

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<CategoryRecord> first = pool.submit(() -> txNew.execute(status -> {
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
			Future<CategoryRecord> second = pool.submit(
					() -> manageCategory.create(tenant, ACTOR_1, "concurrent-cat", "Hàng khô"));

			Thread.sleep(150);
			releaseTx1.countDown();

			CategoryRecord r1 = first.get(10, TimeUnit.SECONDS);
			CategoryRecord r2 = second.get(10, TimeUnit.SECONDS);
			assertEquals(r1.categoryId(), r2.categoryId());
			assertEquals(1, categoryCount(tenant));
		} finally {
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

		// Seed a product + POSITIVE_INITIAL_STOCK intent + RETRY_INITIAL_STOCK operation_request
		UUID productId = insertProductDirect(tenantA, "SP000010", "ACTIVE", ACTOR_1);
		jdbc.update("""
				INSERT INTO product_initial_stock_intents (
				    product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				    initial_quantity, status, created_by
				) VALUES (?, ?, 'POSITIVE_INITIAL_STOCK', 'c-1', 's-1', 10.000, 'SUCCEEDED', ?)
				""", productId, tenantA, ACTOR_1);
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
	void skuGeneratorIsolatesTenantsSkipsDiscontinuedAndPreservesBackfilledSequence() {
		UUID tenantA = UUID.randomUUID();
		UUID tenantB = UUID.randomUUID();

		insertProductDirect(tenantA, "SP000001", "DISCONTINUED", ACTOR_1);
		insertProductDirect(tenantA, "SP99999999999999999999", "ACTIVE", ACTOR_1);
		jdbc.update("INSERT INTO product_sku_sequences (tenant_id, last_number) VALUES (?, 0)", tenantA);

		TransactionTemplate tx = newTransactionTemplate();
		String nextA = tx.execute(s -> skuSequenceGenerator.nextAvailableSku(tenantA));
		String nextB = tx.execute(s -> skuSequenceGenerator.nextAvailableSku(tenantB));

		assertEquals("SP000002", nextA);
		assertEquals("SP000001", nextB);

		// Duplicate manual SKU maps strictly to SKU_ALREADY_EXISTS
		ProductException dupSku = assertThrows(ProductException.class, () -> tx.execute(s -> {
			try {
				insertProductDirect(tenantA, "SP000001", "ACTIVE", ACTOR_1);
			} catch (DataIntegrityViolationException ex) {
				throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
			}
			return null;
		}));
		assertEquals("SKU_ALREADY_EXISTS", dupSku.code());

		// Sequence does not decrease on rollback
		assertThrows(IllegalStateException.class, () -> tx.execute(s -> {
			skuSequenceGenerator.nextAvailableSku(tenantA);
			throw new IllegalStateException("force rollback");
		}));
		Long seqAfterRollback = jdbc.queryForObject(
				"SELECT last_number FROM product_sku_sequences WHERE tenant_id = ?", Long.class, tenantA);
		assertEquals(2L, seqAfterRollback);
	}

	@Test
	void skuConcurrencyManualWinsBeforeAutoAndAutoWinsBeforeManualAndStressTest() throws Exception {
		// Case 1: Two concurrent auto-SKU requests for same tenant -> distinct SP000001 & SP000002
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
			Set<String> autoSkus = Set.of(a1.get(10, TimeUnit.SECONDS), a2.get(10, TimeUnit.SECONDS));
			assertEquals(Set.of("SP000001", "SP000002"), autoSkus);

			// Case 2: Manual SP000006 wins first -> concurrent auto receives SP000007
			UUID tenantManualFirst = UUID.randomUUID();
			jdbc.update("INSERT INTO product_sku_sequences (tenant_id, last_number) VALUES (?, 5)", tenantManualFirst);
			CountDownLatch manualLocked = new CountDownLatch(1);
			CountDownLatch releaseManual = new CountDownLatch(1);

			Future<String> manualTx = pool.submit(() -> txNew.execute(s -> {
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
				String sku = skuSequenceGenerator.nextAvailableSku(tenantManualFirst);
				insertProductDirect(tenantManualFirst, sku, "ACTIVE", ACTOR_1);
				return sku;
			}));
			Thread.sleep(100);
			releaseManual.countDown();
			assertEquals("SP000006", manualTx.get(10, TimeUnit.SECONDS));
			assertEquals("SP000007", autoAfterManual.get(10, TimeUnit.SECONDS));

			// Case 3: Auto SP000006 wins first -> concurrent manual SP000006 receives 409 SKU_ALREADY_EXISTS
			UUID tenantAutoFirst = UUID.randomUUID();
			jdbc.update("INSERT INTO product_sku_sequences (tenant_id, last_number) VALUES (?, 5)", tenantAutoFirst);
			CountDownLatch autoLocked = new CountDownLatch(1);
			CountDownLatch releaseAuto = new CountDownLatch(1);

			Future<String> autoTx = pool.submit(() -> txNew.execute(s -> {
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
				skuSequenceGenerator.lockSequenceForManualSkuIfFormatted(tenantAutoFirst, "SP000006");
				try {
					insertProductDirect(tenantAutoFirst, "SP000006", "ACTIVE", ACTOR_1);
					return "INSERTED";
				} catch (DataIntegrityViolationException ex) {
					ProductException mapped = PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
					return mapped.code();
				}
			}));
			Thread.sleep(100);
			releaseAuto.countDown();
			assertEquals("SP000006", autoTx.get(10, TimeUnit.SECONDS));
			assertEquals("SKU_ALREADY_EXISTS", manualAfterAuto.get(10, TimeUnit.SECONDS));

			// Case 4: Stress test without forcing order (6 auto + 2 manual SP000003)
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
			assertTrue(conflictCount >= 1, "At least one duplicate manual SP000003 must conflict");
			assertEquals(8 - conflictCount, insertedSkus.size());
			assertEquals(insertedSkus.size(), jdbc.queryForObject(
					"SELECT count(*) FROM products WHERE tenant_id = ?", Integer.class, tenantStress));
		} finally {
			pool.shutdownNow();
		}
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

	private static PGSimpleDataSource testDatabase(String schema) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setURL(System.getenv("PRODUCT_TEST_JDBC_URL"));
		if (schema != null) {
			ds.setCurrentSchema(schema);
		}
		return ds;
	}
}
