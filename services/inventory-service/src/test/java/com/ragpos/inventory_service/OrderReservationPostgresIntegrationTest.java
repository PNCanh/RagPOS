package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.command.ManageReservations.ReserveRequest;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationView;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.application.command.ManageReservations.CommitRequest;
import com.ragpos.inventory_service.application.command.ManageReservations.ReleaseRequest;
import com.ragpos.inventory_service.application.command.ReconcileReservations;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueLineInput;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient;
import static com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome.*;
import static org.mockito.Mockito.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

/**
 * Stock reservation contract against a real migrated inventory_db (infra/postgres bootstrap + inventory migrations).
 * Skipped unless INVENTORY_TEST_JDBC_URL is set, like {@link InventoryCorePostgresIntegrationTest}.
 */
@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class OrderReservationPostgresIntegrationTest {

	private static final String SOURCE = "order-service";

	@Autowired
	private ManageReservations manage;

	@Autowired
	private ReservationStore store;

	@Autowired
	private JdbcTemplate jdbc;

	@MockitoBean
	private ActiveCountLockChecker activeCountLocks;

	@MockitoBean
	private OrderPaymentReconciliationClient remote;
	@Autowired private ReconcileReservations reconcile;

	private static String key(String s) {
		return UUID.nameUUIDFromBytes(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
	}

	private static ReleaseRequest cancel(UUID order) {
		return new ReleaseRequest("Khách hủy", order, "cancel-" + order, true, "CUSTOMER_CHANGED_MIND");
	}

	private static CommitRequest sale(ReservationView view, UUID order) {
		return new CommitRequest(order, UUID.randomUUID(), UUID.randomUUID(), java.time.Instant.now(),
				view.lines().stream().map(x -> new IssueLineInput(x.orderItemId(), x.productId(), x.quantity())).toList());
	}

	private void catalog(UUID tenant, UUID product, int scale) {
		doReturn(Map.of(product, new ProductSummary(product, "SKU", null, "SP", "cai", scale,
				BigDecimal.TEN, "VND", "ACTIVE", 1L))).when(productCatalog).findByIds(eq(tenant), eq(List.of(product)));
	}

	@MockitoBean
	private ProductCatalogClient productCatalog;

	@org.junit.jupiter.api.BeforeEach
	void defaultUnavailable() {
		when(remote.verifyAndCloseUnpaid(any(), any(), any(), any())).thenReturn(INDETERMINATE);
	}

	@DynamicPropertySource
	static void configureDatabase(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> System.getenv("INVENTORY_TEST_JDBC_URL"));
		registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_USER", "postgres"));
		registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("INVENTORY_TEST_DB_PASSWORD", ""));
		registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
	}

	private UUID balance(UUID tenant, String onHand, int scale) {
		UUID product = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity)
				VALUES (?, ?, 'cai', ?, ?)
				""", tenant, product, scale, new BigDecimal(onHand));
		catalog(tenant, product, scale);
		return product;
	}

	private Map<String, Object> balanceRow(UUID tenant, UUID product) {
		return jdbc.queryForMap("""
				SELECT on_hand_quantity, reserved_quantity, available_quantity, version
				FROM inventory_balances WHERE tenant_id = ? AND product_id = ?
				""", tenant, product);
	}

	private static BigDecimal dec(Object value) {
		BigDecimal stripped = ((BigDecimal) value).stripTrailingZeros();
		// 10.000 strips to 1E+1 (negative scale); normalise so equals() compares like a plain integer.
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	private static ReserveRequest request(UUID order, UUID product, String qty) {
		return new ReserveRequest(order, List.of(new ReservationLine(UUID.randomUUID(), product, new BigDecimal(qty), "cai", 0, BigDecimal.TEN, 1L)));
	}

	private int countRows(String sql, Object... args) {
		Integer n = jdbc.queryForObject(sql, Integer.class, args);
		return n == null ? 0 : n;
	}

	private void makeOverdue(UUID tenant, UUID reservationId) {
		jdbc.update("""
				UPDATE stock_reservations
				SET created_at = now() - interval '1 hour', expires_at = now() - interval '1 minute'
				WHERE tenant_id = ? AND reservation_id = ?
				""", tenant, reservationId);
	}

	@Test
	void reserveHoldsStockAndIsIdempotentPerKeyAndPerOrder() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReserveRequest req = request(order, product, "3");

		ReservationView first = manage.reserve(tenant, null, SOURCE, key("rk-1"), req);
		assertEquals("ACTIVE", first.status());
		assertNotNull(first.expiresAt());
		assertFalse(first.guaranteed());
		assertEquals(1, first.lines().size());

		Map<String, Object> bal = balanceRow(tenant, product);
		assertEquals(new BigDecimal("10"), dec(bal.get("on_hand_quantity")));
		assertEquals(new BigDecimal("3"), dec(bal.get("reserved_quantity")));
		assertEquals(new BigDecimal("7"), dec(bal.get("available_quantity")));
		assertEquals(1L, ((Number) bal.get("version")).longValue());
		assertEquals(1, countRows("SELECT count(*) FROM reservation_history WHERE tenant_id = ? AND reservation_id = ? AND action = 'RESERVE'",
				tenant, first.reservationId()));
		long holdMinutes = jdbc.queryForObject(
				"SELECT round(extract(epoch FROM (expires_at - created_at)) / 60) FROM stock_reservations WHERE reservation_id = ?",
				Long.class, first.reservationId());
		assertEquals(10L, holdMinutes);

		// Same key replays; a different key cannot create a second ACTIVE hold.
		assertEquals(first.reservationId(), manage.reserve(tenant, null, SOURCE, key("rk-1"), req).reservationId());
		assertEquals("ACTIVE_RESERVATION_EXISTS", assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, SOURCE, key("rk-2"), req)).code());
		assertEquals(new BigDecimal("3"), dec(balanceRow(tenant, product).get("reserved_quantity")));

		// Same key with a different payload is rejected.
		InventoryException reused = assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("rk-1"), request(order, product, "4")));
		assertEquals("IDEMPOTENCY_CONFLICT", reused.code());

		// Other tenants cannot see the hold.
		assertEquals(HttpStatus.NOT_FOUND,
				assertThrows(InventoryException.class, () -> manage.get(UUID.randomUUID(), first.reservationId())).status());
	}

	@Test
	void insufficientStockAndCountLockAre409AndLeaveNoTrace() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "2", 0);
		UUID missing = UUID.randomUUID();
		catalog(tenant, missing, 0);

		InventoryException insufficient = assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("ins-1"), request(UUID.randomUUID(), product, "3")));
		assertEquals(HttpStatus.CONFLICT, insufficient.status());
		assertEquals("INSUFFICIENT_AVAILABLE", insufficient.lineErrors().getFirst().code());
		assertEquals(product, insufficient.lineErrors().getFirst().productId());

		InventoryException uninitialized = assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("ins-2"), request(UUID.randomUUID(), missing, "1")));
		assertEquals("BALANCE_NOT_FOUND", uninitialized.lineErrors().getFirst().code());

		InventoryException scale = assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("ins-3"), request(UUID.randomUUID(), product, "1.5")));
		assertEquals("INVALID_QUANTITY_SCALE", scale.code());

		when(activeCountLocks.isLockedForCount(tenant, product)).thenReturn(true);
		InventoryException locked = assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("cnt-1"), request(UUID.randomUUID(), product, "1")));
		assertEquals(HttpStatus.CONFLICT, locked.status());
		assertEquals("PRODUCT_COUNT_IN_PROGRESS", locked.lineErrors().getFirst().code());

		assertEquals(0, countRows("SELECT count(*) FROM stock_reservations WHERE tenant_id = ?", tenant));
		assertEquals(0, countRows("SELECT count(*) FROM operation_requests WHERE tenant_id = ?", tenant));
		assertEquals(new BigDecimal("0"), dec(balanceRow(tenant, product).get("reserved_quantity")));
	}

	@Test
	void concurrentReservesOfOneOrderCreateOneHold() throws Exception {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "100", 0);
		UUID order = UUID.randomUUID();
		UUID item = UUID.randomUUID();
		ReserveRequest req = new ReserveRequest(order, List.of(new ReservationLine(item, product, new BigDecimal("5"), "cai", 0, BigDecimal.TEN, 1L)));

		int threads = 6;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<UUID>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			String key = i % 2 == 0 ? "same-key" : "key-" + i;
			Callable<UUID> task = () -> {
				start.await();
				try {
					return manage.reserve(tenant, null, SOURCE, key(key), req).reservationId();
				} catch (InventoryException ex) {
					assertTrue(Set.of("ACTIVE_RESERVATION_EXISTS", "OPERATION_IN_PROGRESS").contains(ex.code()));
					return null;
				}
			};
			futures.add(pool.submit(task));
		}
		start.countDown();
		Set<UUID> ids = new java.util.HashSet<>();
		for (Future<UUID> f : futures) {
			UUID result = f.get(30, TimeUnit.SECONDS);
			if (result != null) ids.add(result);
		}
		pool.shutdown();

		assertEquals(1, ids.size());
		assertEquals(1, countRows("SELECT count(*) FROM stock_reservations WHERE tenant_id = ? AND order_id = ?", tenant, order));
		assertEquals(new BigDecimal("5"), dec(balanceRow(tenant, product).get("reserved_quantity")));
	}

	@Test
	void releaseIsIdempotentAndRestoresAvailability() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, key("rel-1"), request(order, product, "4"));

		ReservationView released = manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order));
		assertEquals("RELEASED", released.status());
		assertEquals("Khách hủy", released.releaseReason());
		assertNotNull(released.releasedAt());
		assertEquals(new BigDecimal("0"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(2L, ((Number) balanceRow(tenant, product).get("version")).longValue());

		// Second release: 200 with the same state, no extra movement.
		assertEquals("RELEASED", manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order)).status());
		assertEquals(2L, ((Number) balanceRow(tenant, product).get("version")).longValue());
		assertEquals(1, countRows("SELECT count(*) FROM reservation_history WHERE reservation_id = ? AND action = 'RELEASE'",
				hold.reservationId()));

		// A new hold can be taken for the same order after release.
		ReservationView again = manage.reserve(tenant, null, SOURCE, key("rel-2"), request(order, product, "4"));
		assertFalse(again.reservationId().equals(hold.reservationId()));
	}

	@Test
	void commitWritesSaleOutLedgerOnceAndReplays() {
		UUID tenant = UUID.randomUUID();
		UUID p1 = balance(tenant, "10", 0);
		UUID p2 = balance(tenant, "5.5", 3);
		doReturn(Map.of(p1, new ProductSummary(p1, "A", null, "A", "cai", 0, BigDecimal.TEN, "VND", "ACTIVE", 1L),
				p2, new ProductSummary(p2, "B", null, "B", "cai", 3, BigDecimal.TEN, "VND", "ACTIVE", 1L)))
				.when(productCatalog).findByIds(eq(tenant), any());
		UUID order = UUID.randomUUID();
		UUID item1 = UUID.randomUUID();
		UUID item2 = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, key("c-1"), new ReserveRequest(order, List.of(
				new ReservationLine(item1, p1, new BigDecimal("3"), "cai", 0, BigDecimal.TEN, 1L),
				new ReservationLine(item2, p2, new BigDecimal("1.5"), "cai", 3, BigDecimal.TEN, 1L))));

		assertEquals("ORDER_MISMATCH", assertThrows(InventoryException.class,
				() -> manage.commit(tenant, null, SOURCE, hold.reservationId(), sale(hold, UUID.randomUUID()))).code());

		UUID actor = UUID.randomUUID();
		CommitRequest proof = sale(hold, order);
		CommitResult result = manage.commit(tenant, actor, SOURCE, hold.reservationId(), proof);
		assertNotNull(result.stockOperationId());
		assertEquals(2, result.lines().size());

		Map<String, Object> b1 = balanceRow(tenant, p1);
		assertEquals(new BigDecimal("7"), dec(b1.get("on_hand_quantity")));
		assertEquals(new BigDecimal("0"), dec(b1.get("reserved_quantity")));
		assertEquals(2L, ((Number) b1.get("version")).longValue());
		Map<String, Object> b2 = balanceRow(tenant, p2);
		assertEquals(new BigDecimal("4"), dec(b2.get("on_hand_quantity")));

		Map<String, Object> tx = jdbc.queryForMap("""
				SELECT movement_type, quantity_delta, on_hand_before, on_hand_after, reserved_before, reserved_after,
				       order_id, order_item_id, reservation_id, operation_id, actor_user_id
				FROM stock_transactions WHERE tenant_id = ? AND order_item_id = ?
				""", tenant, item1);
		assertEquals("SALE_OUT", tx.get("movement_type"));
		assertEquals(new BigDecimal("-3"), dec(tx.get("quantity_delta")));
		assertEquals(new BigDecimal("3"), dec(tx.get("reserved_before")));
		assertEquals(new BigDecimal("0"), dec(tx.get("reserved_after")));
		assertEquals(order, tx.get("order_id"));
		assertEquals(hold.reservationId(), tx.get("reservation_id"));
		assertEquals(result.stockOperationId(), tx.get("operation_id"));
		assertEquals(actor, tx.get("actor_user_id"));
		assertEquals("COMMITTED", manage.get(tenant, hold.reservationId()).status());

		// Replay returns the identical result and writes nothing.
		CommitResult replay = manage.commit(tenant, actor, SOURCE, hold.reservationId(), proof);
		assertEquals(result, replay);
		var recovery = store.findByOrderId(tenant, order).orElseThrow();
		assertEquals(result.stockOperationId(), recovery.stockOperationId());
		assertEquals(2, recovery.lineTransactions().size());
		assertEquals(result.lines().stream().map(x -> x.transactionId()).sorted().toList(),
				recovery.lineTransactions().stream().map(x -> x.saleTransactionId()).sorted().toList());
		assertEquals(2, countRows("SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND reservation_id = ?",
				tenant, hold.reservationId()));

		// Committed holds cannot be released; the order cannot be reserved again.
		assertEquals("RESERVATION_ALREADY_COMMITTED", assertThrows(InventoryException.class,
				() -> manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order))).code());
		assertEquals("ORDER_ALREADY_COMMITTED", assertThrows(InventoryException.class,
				() -> manage.reserve(tenant, null, SOURCE, key("c-2"), request(order, p1, "1"))).code());
	}

	@Test
	void byOrderScopesTenantAndBreaksCreationTimeTiesByReservationId() {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		var first = manage.reserve(tenant, null, SOURCE, key("lookup1"), request(order, product, "1"));
		manage.release(tenant, null, SOURCE, first.reservationId(), cancel(order));
		var second = manage.reserve(tenant, null, SOURCE, key("lookup2"), request(order, product, "1"));
		assertTrue(store.findByOrderId(UUID.randomUUID(), order).isEmpty());
		jdbc.update("UPDATE stock_reservations SET created_at=now()-interval '1 minute' WHERE tenant_id=? AND order_id=?", tenant, order);
		var expected = java.util.stream.Stream.of(first.reservationId(), second.reservationId())
				.max(java.util.Comparator.comparing(UUID::toString)).orElseThrow();
		assertEquals(expected, store.findByOrderId(tenant, order).orElseThrow().reservationId());
	}

	@Test
	void commitOfReleasedHoldIs409() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, key("cr-1"), request(order, product, "1"));
		manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order));
		assertEquals("RESERVATION_NOT_ACTIVE", assertThrows(InventoryException.class,
				() -> manage.commit(tenant, null, SOURCE, hold.reservationId(), sale(hold, order))).code());
		assertEquals(0, countRows("SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND operation_type = 'ISSUE_ORDER'", tenant));
	}

	@Test
	void closeWinsBeforePaymentAndLostResponseReplaysExactlyOneRemoteDecision() {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		var hold = manage.reserve(tenant, null, SOURCE, key("close-first"), request(order, product, "2"));
		UUID id = hold.reservationId();
		makeOverdue(tenant, id);
		var decisions = new java.util.HashMap<String, OrderPaymentReconciliationClient.VerificationOutcome>();
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(order), eq(id), any())).thenAnswer(invocation -> {
			String attempt = invocation.getArgument(3);
			var decision = decisions.computeIfAbsent(attempt, ignored -> CLOSED_UNPAID);
			return calls.incrementAndGet() == 1 ? INDETERMINATE : decision;
		});
		assertEquals("UNKNOWN", reconcile.manualRecheck(tenant, UUID.randomUUID(), id, "lost").outcome());
		assertEquals(new BigDecimal("2"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertThrows(InventoryException.class, () -> manage.guarantee(tenant, null, "payment-service", id, order, UUID.randomUUID()));
		assertEquals("CLOSED_UNPAID", reconcile.manualRecheck(tenant, UUID.randomUUID(), id, "recover").outcome());
		assertEquals(2, calls.get());
		assertEquals(java.util.Set.of("close-unpaid:" + id), decisions.keySet());
		assertThrows(InventoryException.class, () -> manage.commit(tenant, null, SOURCE, id, sale(hold, order)));
		assertEquals("EXPIRED", manage.get(tenant, id).status());
		assertEquals(BigDecimal.TEN, dec(balanceRow(tenant, product).get("on_hand_quantity")));
		assertEquals(BigDecimal.ZERO, dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(1, countRows("SELECT count(*) FROM outbox_events WHERE tenant_id=? AND aggregate_id=?", tenant, id));
	}

	@Test
	void paymentWinsDuringExpiryCheckAndStaleCloseCannotUndoSale() throws Exception {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		var hold = manage.reserve(tenant, null, SOURCE, key("payment-first"), request(order, product, "2"));
		UUID id = hold.reservationId();
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		makeOverdue(tenant, id);
		var entered = new CountDownLatch(1);
		var unblock = new CountDownLatch(1);
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(order), eq(id), any())).thenAnswer(invocation -> {
			entered.countDown();
			assertTrue(unblock.await(15, TimeUnit.SECONDS));
			return CLOSED_UNPAID;
		});
		try (var pool = Executors.newSingleThreadExecutor()) {
			var check = pool.submit(() -> reconcile.processDueReservations(java.time.Instant.now()));
			try {
				assertTrue(entered.await(15, TimeUnit.SECONDS));
				var proof = sale(hold, order);
				var first = manage.commit(tenant, null, SOURCE, id, proof);
				assertEquals(first, manage.commit(tenant, null, SOURCE, id, proof));
			} finally {
				unblock.countDown();
			}
			check.get(15, TimeUnit.SECONDS);
		}
		assertEquals("COMMITTED", manage.get(tenant, id).status());
		assertEquals(new BigDecimal("8"), dec(balanceRow(tenant, product).get("on_hand_quantity")));
		assertEquals(BigDecimal.ZERO, dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(1, countRows("SELECT count(*) FROM stock_transactions WHERE tenant_id=? AND reservation_id=?", tenant, id));
		assertEquals(0, countRows("SELECT count(*) FROM outbox_events WHERE tenant_id=? AND aggregate_id=?", tenant, id));
	}

	@Test
	void guaranteeProtectsHoldFromExpiry() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, key("g-1"), request(order, product, "2"));

		assertEquals("ORDER_MISMATCH", assertThrows(InventoryException.class,
				() -> manage.guarantee(tenant, null, "payment-service", hold.reservationId(), UUID.randomUUID(), UUID.randomUUID())).code());

		ReservationView guaranteed = manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID());
		assertTrue(guaranteed.guaranteed());
		// Retried guarantee (even with another payment operation id) succeeds.
		assertTrue(manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID()).guaranteed());
		assertEquals(1, countRows("""
				SELECT count(*) FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'GUARANTEE_RESERVATION' AND request_key = ? AND status = 'SUCCEEDED'
				""", tenant, hold.reservationId().toString()));

		makeOverdue(tenant, hold.reservationId());
		assertEquals("PAYMENT_UNRESOLVED", assertThrows(InventoryException.class,
				() -> manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order))).code());
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(order), any(), any())).thenReturn(UNKNOWN);
		reconcile.processDueReservations(java.time.Instant.now());
		assertEquals("ACTIVE", manage.get(tenant, hold.reservationId()).status());
		assertEquals("PAYMENT_UNRESOLVED", assertThrows(InventoryException.class,
				() -> manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order))).code());
		assertEquals(BigDecimal.TEN, dec(balanceRow(tenant, product).get("on_hand_quantity")));
		assertEquals(new BigDecimal("2"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(0, countRows("SELECT count(*) FROM outbox_events WHERE tenant_id=? AND aggregate_id=?",
				tenant, hold.reservationId()));
	}

	@Test
	void verifiedOrderClosureReleasesQrHoldOnlyOnce() {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		var id = manage.reserve(tenant, null, SOURCE, key("qr-close"), request(order, product, "2")).reservationId();
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		assertEquals(new BigDecimal("2"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		var closure = cancel(order);
		assertEquals("RELEASED", manage.release(tenant, null, SOURCE, id, closure).status());
		assertEquals("RELEASED", manage.release(tenant, null, SOURCE, id, closure).status());
		assertEquals(BigDecimal.TEN, dec(balanceRow(tenant, product).get("on_hand_quantity")));
		assertEquals(BigDecimal.ZERO, dec(balanceRow(tenant, product).get("reserved_quantity")));
	}

	@Test
	void abandonedQrExpiresOnlyAfterOrderConfirmsNoPaymentAndNoNewGuarantee() {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		var held = manage.reserve(tenant, null, SOURCE, key("qr"), request(order, product, "2"));
		UUID id = held.reservationId();
		assertEquals(held.expiresAt(), manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID()).expiresAt());
		makeOverdue(tenant, id);
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(order), eq(id), any())).thenReturn(UNKNOWN, CLOSED_UNPAID);
		reconcile.manualRecheck(tenant, UUID.randomUUID(), id, "check1");
		assertEquals("ACTIVE", manage.get(tenant, id).status());
		assertEquals("PAYMENT_UNRESOLVED", assertThrows(InventoryException.class,
				() -> manage.release(tenant, null, SOURCE, id, cancel(order))).code());
		assertThrows(InventoryException.class, () -> manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID()));
		reconcile.manualRecheck(tenant, UUID.randomUUID(), id, "check2");
		assertEquals("EXPIRED", manage.get(tenant, id).status());
	}

	@Test
	void cashAfterQrProtectsHoldEvenWhenAnOlderExpiryCheckSawNoPayment() {
		UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), product = balance(tenant, "10", 0);
		UUID id = manage.reserve(tenant, null, SOURCE, key("qr-cash"), request(order, product, "2")).reservationId();
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		manage.guarantee(tenant, null, "payment-service", id, order, UUID.randomUUID());
		assertThrows(InventoryException.class, () -> manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID()));
		makeOverdue(tenant, id);
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(order), eq(id), any())).thenReturn(PAID);
		reconcile.processDueReservations(java.time.Instant.now());
		assertEquals("ACTIVE", manage.get(tenant, id).status());
		assertEquals("RESERVATION_PAID", assertThrows(InventoryException.class,
				() -> manage.release(tenant, null, SOURCE, id, cancel(order))).code());
	}

	@Test
	void guaranteeOfReleasedHoldIs409() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, key("gr-1"), request(order, product, "2"));
		manage.release(tenant, null, SOURCE, hold.reservationId(), cancel(order));
		assertEquals("RESERVATION_NOT_ACTIVE", assertThrows(InventoryException.class,
				() -> manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID())).code());
	}

	@Test
	void expiryFollowsOrderPaymentState() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "20", 0);
		UUID orderNone = UUID.randomUUID();
		UUID orderPending = UUID.randomUUID();
		UUID orderDown = UUID.randomUUID();
		UUID orderUnknown = UUID.randomUUID();
		UUID orderFresh = UUID.randomUUID();
		ReservationView none = manage.reserve(tenant, null, SOURCE, key("e-1"), request(orderNone, product, "1"));
		ReservationView pending = manage.reserve(tenant, null, SOURCE, key("e-2"), request(orderPending, product, "1"));
		ReservationView down = manage.reserve(tenant, null, SOURCE, key("e-3"), request(orderDown, product, "1"));
		ReservationView unknown = manage.reserve(tenant, null, SOURCE, key("e-4"), request(orderUnknown, product, "1"));
		ReservationView fresh = manage.reserve(tenant, null, SOURCE, key("e-5"), request(orderFresh, product, "1"));
		for (ReservationView v : List.of(none, pending, down, unknown)) {
			makeOverdue(tenant, v.reservationId());
		}
		when(remote.verifyAndCloseUnpaid(eq(tenant), any(), any(), any())).thenReturn(UNKNOWN);
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(orderNone), any(), any())).thenReturn(CLOSED_UNPAID);
		when(remote.verifyAndCloseUnpaid(eq(tenant), eq(orderDown), any(), any())).thenReturn(INDETERMINATE);
		reconcile.processDueReservations(java.time.Instant.now());
		verify(remote, never()).verifyAndCloseUnpaid(eq(tenant), eq(orderFresh), any(), any());
		assertEquals("EXPIRED", manage.get(tenant, none.reservationId()).status());
		assertEquals("ACTIVE", manage.get(tenant, pending.reservationId()).status());
		assertEquals("ACTIVE", manage.get(tenant, down.reservationId()).status());
		ReservationView flagged = manage.get(tenant, unknown.reservationId());
		assertEquals("ACTIVE", flagged.status());
		assertTrue(flagged.requiresReconciliation());
		assertEquals("ACTIVE", manage.get(tenant, fresh.reservationId()).status());
		assertEquals(new BigDecimal("4"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(1, countRows("SELECT count(*) FROM reservation_history WHERE reservation_id = ? AND action = 'EXPIRE'",
				none.reservationId()));

		// Expired is a terminal "already free" state for release.
		assertEquals("EXPIRED", manage.release(tenant, null, SOURCE, none.reservationId(), cancel(orderNone)).status());
	}
}
