package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.command.ManageReservations.ReserveRequest;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Found;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.NotFound;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Unreachable;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ExpiryCandidate;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationView;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
class ReservationPostgresIntegrationTest {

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
	private OrderPaymentStateClient orderPaymentState;

	@MockitoBean
	private ProductCatalogClient productCatalog;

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
		return new ReserveRequest(order, List.of(new ReservationLine(UUID.randomUUID(), product, new BigDecimal(qty))));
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

		ReservationView first = manage.reserve(tenant, null, SOURCE, "rk-1", req);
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
		assertEquals(15L, holdMinutes);

		// Same key replays; a different key for the same order returns the ACTIVE hold.
		assertEquals(first.reservationId(), manage.reserve(tenant, null, SOURCE, "rk-1", req).reservationId());
		assertEquals(first.reservationId(), manage.reserve(tenant, null, SOURCE, "rk-2", req).reservationId());
		assertEquals(new BigDecimal("3"), dec(balanceRow(tenant, product).get("reserved_quantity")));

		// Same key with a different payload is rejected.
		DomainException reused = assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "rk-1", request(order, product, "4")));
		assertEquals("IDEMPOTENCY_KEY_REUSED", reused.getErrorCode());

		// Other tenants cannot see the hold.
		assertEquals(HttpStatus.NOT_FOUND,
				assertThrows(DomainException.class, () -> manage.get(UUID.randomUUID(), first.reservationId())).getStatus());
	}

	@Test
	void insufficientStockAndCountLockAre409AndLeaveNoTrace() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "2", 0);
		UUID missing = UUID.randomUUID();

		DomainException insufficient = assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "ins-1", request(UUID.randomUUID(), product, "3")));
		assertEquals(HttpStatus.CONFLICT, insufficient.getStatus());
		assertEquals("INSUFFICIENT_STOCK", insufficient.getErrorCode());
		assertTrue(insufficient.getFieldErrors().containsKey(product.toString()));

		DomainException uninitialized = assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "ins-2", request(UUID.randomUUID(), missing, "1")));
		assertEquals("INSUFFICIENT_STOCK", uninitialized.getErrorCode());

		DomainException scale = assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "ins-3", request(UUID.randomUUID(), product, "1.5")));
		assertEquals("INVALID_QUANTITY", scale.getErrorCode());

		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of(product));
		DomainException locked = assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "cnt-1", request(UUID.randomUUID(), product, "1")));
		assertEquals(HttpStatus.CONFLICT, locked.getStatus());
		assertEquals("COUNT_LOCKED", locked.getErrorCode());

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
		ReserveRequest req = new ReserveRequest(order, List.of(new ReservationLine(item, product, new BigDecimal("5"))));

		int threads = 6;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<UUID>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			String key = i % 2 == 0 ? "same-key" : "key-" + i;
			Callable<UUID> task = () -> {
				start.await();
				return manage.reserve(tenant, null, SOURCE, key, req).reservationId();
			};
			futures.add(pool.submit(task));
		}
		start.countDown();
		Set<UUID> ids = new java.util.HashSet<>();
		for (Future<UUID> f : futures) {
			ids.add(f.get(30, TimeUnit.SECONDS));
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
		ReservationView hold = manage.reserve(tenant, null, SOURCE, "rel-1", request(order, product, "4"));

		ReservationView released = manage.release(tenant, null, SOURCE, hold.reservationId(), "Khách hủy");
		assertEquals("RELEASED", released.status());
		assertEquals("Khách hủy", released.releaseReason());
		assertNotNull(released.releasedAt());
		assertEquals(new BigDecimal("0"), dec(balanceRow(tenant, product).get("reserved_quantity")));
		assertEquals(2L, ((Number) balanceRow(tenant, product).get("version")).longValue());

		// Second release: 200 with the same state, no extra movement.
		assertEquals("RELEASED", manage.release(tenant, null, SOURCE, hold.reservationId(), null).status());
		assertEquals(2L, ((Number) balanceRow(tenant, product).get("version")).longValue());
		assertEquals(1, countRows("SELECT count(*) FROM reservation_history WHERE reservation_id = ? AND action = 'RELEASE'",
				hold.reservationId()));

		// A new hold can be taken for the same order after release.
		ReservationView again = manage.reserve(tenant, null, SOURCE, "rel-2", request(order, product, "4"));
		assertFalse(again.reservationId().equals(hold.reservationId()));
	}

	@Test
	void commitWritesSaleOutLedgerOnceAndReplays() {
		UUID tenant = UUID.randomUUID();
		UUID p1 = balance(tenant, "10", 0);
		UUID p2 = balance(tenant, "5.5", 1);
		UUID order = UUID.randomUUID();
		UUID item1 = UUID.randomUUID();
		UUID item2 = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, "c-1", new ReserveRequest(order, List.of(
				new ReservationLine(item1, p1, new BigDecimal("3")),
				new ReservationLine(item2, p2, new BigDecimal("1.5")))));

		assertEquals("ORDER_MISMATCH", assertThrows(DomainException.class,
				() -> manage.commit(tenant, null, SOURCE, hold.reservationId(), UUID.randomUUID())).getErrorCode());

		UUID actor = UUID.randomUUID();
		CommitResult result = manage.commit(tenant, actor, SOURCE, hold.reservationId(), order);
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
		CommitResult replay = manage.commit(tenant, actor, SOURCE, hold.reservationId(), order);
		assertEquals(result, replay);
		assertEquals(2, countRows("SELECT count(*) FROM stock_transactions WHERE tenant_id = ? AND reservation_id = ?",
				tenant, hold.reservationId()));

		// Committed holds cannot be released; the order cannot be reserved again.
		assertEquals("RESERVATION_COMMITTED", assertThrows(DomainException.class,
				() -> manage.release(tenant, null, SOURCE, hold.reservationId(), null)).getErrorCode());
		assertEquals("ORDER_ALREADY_COMMITTED", assertThrows(DomainException.class,
				() -> manage.reserve(tenant, null, SOURCE, "c-2", request(order, p1, "1"))).getErrorCode());
	}

	@Test
	void commitOfReleasedHoldIs409() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, "cr-1", request(order, product, "1"));
		manage.release(tenant, null, SOURCE, hold.reservationId(), null);
		assertEquals("RESERVATION_NOT_ACTIVE", assertThrows(DomainException.class,
				() -> manage.commit(tenant, null, SOURCE, hold.reservationId(), order)).getErrorCode());
		assertEquals(0, countRows("SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND operation_type = 'COMMIT_RESERVATION'", tenant));
	}

	@Test
	void guaranteeProtectsHoldFromExpiry() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, "g-1", request(order, product, "2"));

		assertEquals("ORDER_MISMATCH", assertThrows(DomainException.class,
				() -> manage.guarantee(tenant, null, "payment-service", hold.reservationId(), UUID.randomUUID(), UUID.randomUUID())).getErrorCode());

		ReservationView guaranteed = manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID());
		assertTrue(guaranteed.guaranteed());
		// Retried guarantee (even with another payment operation id) succeeds.
		assertTrue(manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID()).guaranteed());
		assertEquals(1, countRows("""
				SELECT count(*) FROM operation_requests
				WHERE tenant_id = ? AND operation_type = 'GUARANTEE_RESERVATION' AND request_key = ? AND status = 'SUCCEEDED'
				""", tenant, hold.reservationId().toString()));

		makeOverdue(tenant, hold.reservationId());
		assertFalse(store.findExpiryCandidates(10_000).stream().anyMatch(c -> c.reservationId().equals(hold.reservationId())));
		when(orderPaymentState.paymentState(tenant, order)).thenReturn(new Found("AWAITING_PAYMENT", "NONE"));
		assertFalse(manage.processExpiryCandidate(new ExpiryCandidate(tenant, hold.reservationId(), order)));
		assertEquals("ACTIVE", manage.get(tenant, hold.reservationId()).status());
	}

	@Test
	void abandonedQrExpiresOnlyAfterOrderConfirmsNoPaymentAndNoNewGuarantee() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		UUID id = manage.reserve(tenant, null, SOURCE, "qr", request(order, product, "2")).reservationId();
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		makeOverdue(tenant, id);
		when(orderPaymentState.paymentState(tenant, order)).thenReturn(new Found("AWAITING_PAYMENT", "PENDING"));
		assertFalse(manage.processExpiryCandidate(candidate(id)));
		ExpiryCandidate old = candidate(id);
		when(orderPaymentState.paymentState(tenant, order)).thenReturn(new Found("AWAITING_PAYMENT", "NONE"));
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		assertFalse(manage.processExpiryCandidate(old));
		assertTrue(manage.processExpiryCandidate(candidate(id)));
		assertEquals("EXPIRED", manage.get(tenant, id).status());
	}

	@Test
	void cashAfterQrProtectsHoldEvenWhenAnOlderExpiryCheckSawNoPayment() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		UUID id = manage.reserve(tenant, null, SOURCE, "qr-cash", request(order, product, "2")).reservationId();
		manage.guarantee(tenant, null, SOURCE, id, order, UUID.randomUUID());
		makeOverdue(tenant, id);
		ExpiryCandidate old = candidate(id);
		manage.guarantee(tenant, null, "payment-service", id, order, UUID.randomUUID());
		when(orderPaymentState.paymentState(tenant, order)).thenReturn(new Found("AWAITING_PAYMENT", "NONE"));
		assertFalse(manage.processExpiryCandidate(old));
		assertFalse(store.findExpiryCandidates(10_000).stream().anyMatch(c -> c.reservationId().equals(id)));
		assertEquals("ACTIVE", manage.get(tenant, id).status());
	}

	private ExpiryCandidate candidate(UUID id) {
		return store.findExpiryCandidates(10_000).stream().filter(c -> c.reservationId().equals(id)).findFirst().orElseThrow();
	}

	@Test
	void guaranteeOfReleasedHoldIs409() {
		UUID tenant = UUID.randomUUID();
		UUID product = balance(tenant, "10", 0);
		UUID order = UUID.randomUUID();
		ReservationView hold = manage.reserve(tenant, null, SOURCE, "gr-1", request(order, product, "2"));
		manage.release(tenant, null, SOURCE, hold.reservationId(), null);
		assertEquals("RESERVATION_NOT_ACTIVE", assertThrows(DomainException.class,
				() -> manage.guarantee(tenant, null, "payment-service", hold.reservationId(), order, UUID.randomUUID())).getErrorCode());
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
		ReservationView none = manage.reserve(tenant, null, SOURCE, "e-1", request(orderNone, product, "1"));
		ReservationView pending = manage.reserve(tenant, null, SOURCE, "e-2", request(orderPending, product, "1"));
		ReservationView down = manage.reserve(tenant, null, SOURCE, "e-3", request(orderDown, product, "1"));
		ReservationView unknown = manage.reserve(tenant, null, SOURCE, "e-4", request(orderUnknown, product, "1"));
		ReservationView fresh = manage.reserve(tenant, null, SOURCE, "e-5", request(orderFresh, product, "1"));
		for (ReservationView v : List.of(none, pending, down, unknown)) {
			makeOverdue(tenant, v.reservationId());
		}
		when(orderPaymentState.paymentState(tenant, orderNone)).thenReturn(new Found("CANCELLED", "NONE"));
		when(orderPaymentState.paymentState(tenant, orderPending)).thenReturn(new Found("AWAITING_PAYMENT", "PENDING"));
		when(orderPaymentState.paymentState(tenant, orderDown)).thenReturn(new Unreachable("timeout"));
		when(orderPaymentState.paymentState(tenant, orderUnknown)).thenReturn(new NotFound());
		when(orderPaymentState.paymentState(tenant, orderFresh)).thenReturn(new Found("AWAITING_PAYMENT", "NONE"));

		List<UUID> candidates = store.findExpiryCandidates(10_000).stream().map(ExpiryCandidate::reservationId).toList();
		assertTrue(candidates.containsAll(List.of(none.reservationId(), pending.reservationId(), down.reservationId(), unknown.reservationId())));
		assertFalse(candidates.contains(fresh.reservationId()));

		assertTrue(manage.processExpiryCandidate(new ExpiryCandidate(tenant, none.reservationId(), orderNone)));
		assertFalse(manage.processExpiryCandidate(new ExpiryCandidate(tenant, pending.reservationId(), orderPending)));
		assertFalse(manage.processExpiryCandidate(new ExpiryCandidate(tenant, down.reservationId(), orderDown)));
		assertFalse(manage.processExpiryCandidate(new ExpiryCandidate(tenant, unknown.reservationId(), orderUnknown)));
		// Not yet overdue: the store re-checks expires_at under the row lock.
		assertFalse(manage.processExpiryCandidate(new ExpiryCandidate(tenant, fresh.reservationId(), orderFresh)));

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
		assertEquals("EXPIRED", manage.release(tenant, null, SOURCE, none.reservationId(), null).status());
	}
}
