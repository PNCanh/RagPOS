package com.ragpos.inventory_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts.LineRequest;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts.ReceiveRequest;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptView;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReceivedLine;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnLine;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnSnapshot;
import java.math.BigDecimal;
import com.ragpos.inventory_service.domain.model.DamageReasonCode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Return receipts (RETURN_IN) against a real migrated inventory_db. order-service is stubbed; SALE_OUT rows are produced
 * by the real reservation reserve/commit. Skipped unless INVENTORY_TEST_JDBC_URL is set.
 */
@SpringBootTest(properties = "server.port=0")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")
class ReturnReceiptPostgresIntegrationTest {

	@Autowired
	private ManageReturnReceipts manage;

	@Autowired
	private ManageReservations reservations;

	@Autowired
	private JdbcTemplate jdbc;

	@MockitoBean
	private ReturnSalesPort sales;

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

	private record Sale(UUID orderId, UUID orderItemId, UUID productId) {
	}

	private final UUID actor = UUID.randomUUID();

	private void sell(UUID tenant, UUID orderId, List<ReservationLine> lines) {
		var products = new java.util.HashMap<UUID, ProductSummary>();
		for (var line : lines) {
			products.put(line.productId(), new ProductSummary(line.productId(), "SKU", null, "SP", "cai",
					line.quantityScale(), BigDecimal.TEN, "VND", "ACTIVE", 1L));
		}
		org.mockito.Mockito.doReturn(products).when(productCatalog).findByIds(
				org.mockito.Mockito.eq(tenant), org.mockito.Mockito.any());
		var view = reservations.reserve(tenant, actor, "order-service", UUID.randomUUID().toString(),
				new ManageReservations.ReserveRequest(orderId, lines));
		reservations.commit(tenant, actor, "order-service", view.reservationId(),
				new ManageReservations.CommitRequest(orderId, UUID.randomUUID(), UUID.randomUUID(), java.time.Instant.now(),
						lines.stream().map(i -> new ReservationStore.IssueLineInput(i.orderItemId(), i.productId(), i.quantity())).toList()));
	}

	/** Gives the product an on-hand balance, then sells {@code qty} through the real reserve + commit. */
	private Sale sold(UUID tenant, UUID orderId, String onHand, String qty, int scale) {
		UUID product = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity)
				VALUES (?, ?, 'cai', ?, ?)
				""", tenant, product, scale, new BigDecimal(onHand));
		UUID item = UUID.randomUUID();
		sell(tenant, orderId, List.of(new ReservationLine(item, product, new BigDecimal(qty), "cai", scale, BigDecimal.TEN, 1L)));
		return new Sale(orderId, item, product);
	}

	/** Sells two products on ONE order (one hold, two lines). */
	private Sale[] soldTwo(UUID tenant, UUID orderId, String onHandA, String qtyA, String onHandB, String qtyB) {
		UUID pa = UUID.randomUUID();
		UUID pb = UUID.randomUUID();
		for (Object[] r : new Object[][] {{pa, onHandA}, {pb, onHandB}}) {
			jdbc.update("""
					INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity)
					VALUES (?, ?, 'cai', 0, ?)
					""", tenant, r[0], new BigDecimal((String) r[1]));
		}
		UUID ia = UUID.randomUUID();
		UUID ib = UUID.randomUUID();
		sell(tenant, orderId, List.of(new ReservationLine(ia, pa, new BigDecimal(qtyA), "cai", 0, BigDecimal.TEN, 1L),
				new ReservationLine(ib, pb, new BigDecimal(qtyB), "cai", 0, BigDecimal.TEN, 1L)));
		return new Sale[] {new Sale(orderId, ia, pa), new Sale(orderId, ib, pb)};
	}

	private ReturnLine line(UUID returnItemId, Sale sale, String approved, String received) {
		return new ReturnLine(returnItemId, sale.orderItemId(), sale.productId(), "SP", "cai",
				new BigDecimal(approved), new BigDecimal(received));
	}

	private void stubReturn(UUID tenant, UUID returnId, UUID orderId, String status, ReturnLine... lines) {
		when(sales.findReturn(tenant, returnId))
				.thenReturn(Optional.of(new ReturnSnapshot(returnId, orderId, "ORD-1", status, List.of(lines),"PENDING","FAILED",true)));
	}

	private static ReceiveRequest request(UUID returnId, LineRequest... lines) {
		return new ReceiveRequest(returnId, "note", List.of(lines));
	}

	private static LineRequest rl(UUID returnItemId, String sellable, String damaged) {
		return new LineRequest(returnItemId, new BigDecimal(sellable), new BigDecimal(damaged), "ok", null, new BigDecimal(damaged).signum()>0 ? DamageReasonCode.EXPIRED : null, null);
	}

	private Map<String, Object> balance(UUID tenant, UUID product) {
		return jdbc.queryForMap("SELECT on_hand_quantity, reserved_quantity, version FROM inventory_balances WHERE tenant_id=? AND product_id=?",
				tenant, product);
	}

	@Test
    void concurrentDifferentReturnsShareSaleAllowanceEvenWhenAllDamaged() throws Exception {
        UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), order = UUID.randomUUID();
        Sale sale = sold(tenant, order, "8", "3", 0);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int index=0; index<2; index++) {
                UUID id = UUID.randomUUID(), item = UUID.randomUUID();
                stubReturn(tenant,id,order,"PROCESSING",line(item,sale,"3","0"));
                futures.add(pool.submit(() -> {
                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                        var body = request(id, rl(item,"0","2"));
                        var receipt = manage.receive(tenant,actor,id.toString(),body);
                        assertEquals(receipt.receiptId(),manage.receive(tenant,actor,id.toString(),body).receiptId());
                        assertEquals(1,manage.list(tenant,id).size());
                        return true;
                    } catch (DomainException ex) {
                        assertEquals("RECEIVED_EXCEEDS_APPROVED",ex.getErrorCode());
                        return false;
                    }
                }));
            }
            assertEquals(1,(futures.get(0).get()?1:0)+(futures.get(1).get()?1:0));
        }
        assertEquals(1,count("select count(*) from inventory_alerts where tenant_id=? and alert_type='RETURN_DAMAGED'",tenant));
        assertEquals(0,count("select count(*) from stock_transactions where tenant_id=? and movement_type='RETURN_IN'",tenant));
        assertEquals(new BigDecimal("5"),n(balance(tenant,sale.productId()).get("on_hand_quantity")));
    }

    @Test
    void actualReceivedIsSplitAndCommittedBeforeCallback() {
        UUID tenant=UUID.randomUUID(), actor=UUID.randomUUID(), order=UUID.randomUUID();
        UUID id=UUID.randomUUID(), item=UUID.randomUUID();
        Sale sale=sold(tenant,order,"10","5",0);
        stubReturn(tenant,id,order,"PROCESSING",line(item,sale,"5","0"));
        var body=request(id,new LineRequest(item,null,BigDecimal.ONE,null,BigDecimal.valueOf(2),DamageReasonCode.EXPIRED,null));
        var receipt=manage.receive(tenant,actor,"batch1",body);
        assertEquals(receipt.receiptId(),manage.receive(tenant,actor,"batch1",body).receiptId());
        manage.receive(tenant,actor,"batch2",body);
        assertThrows(DomainException.class,()->manage.receive(tenant,actor,"batch3",body));
        assertEquals(2,count("select count(*) from outbox_events where tenant_id=? and event_type='RETURN_RECEIPT_CONFIRMED'",tenant));
        assertEquals(2,count("select count(*) from operation_requests where tenant_id=? and operation_type='CONFIRM_RETURN_RECEIPT' and status='SUCCEEDED'",tenant));
        assertEquals(new BigDecimal("7"),n(balance(tenant,sale.productId()).get("on_hand_quantity")));
        verify(sales,never()).reportStockReceived(any(),any(),any(),any(),any());
    }

    @Autowired
    private com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort link;

    @Test
    void discrepancyIsTenantScopedAndDoesNotChangeTheReceipt() {
        UUID tenant=UUID.randomUUID(), actor=UUID.randomUUID(), order=UUID.randomUUID();
        UUID id=UUID.randomUUID(), item=UUID.randomUUID();
        Sale sale=sold(tenant,order,"10","5",0);
        stubReturn(tenant,id,order,"PROCESSING",line(item,sale,"5","0"));
        var receipt=manage.receive(tenant,actor,"confirm",request(id,rl(item,"1","0")));
        var input=new com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.Report(
                receipt.items().getFirst().receiptItemId(),
                com.ragpos.inventory_service.domain.model.ReturnDiscrepancyType.WRONG_CLASSIFICATION,"Hỏng");
        var incident=manage.report(tenant,actor,"report",receipt.receiptId(),input);
        assertEquals(incident,manage.report(tenant,actor,"report",receipt.receiptId(),input));
        link.validateIncidentForProduct(tenant,incident.incidentId(),sale.productId());
        assertThrows(com.ragpos.inventory_service.domain.model.InventoryException.class,
                ()->link.validateIncidentForProduct(UUID.randomUUID(),incident.incidentId(),sale.productId()));
        assertEquals(1,count("select count(*) from inventory_alerts where tenant_id=? and alert_type='RETURN_DISCREPANCY'",tenant));
        assertEquals(1,count("select count(*) from outbox_events where tenant_id=? and event_type='RETURN_DISCREPANCY_REPORTED'",tenant));
        assertEquals(new BigDecimal("6"),n(balance(tenant,sale.productId()).get("on_hand_quantity")));
    }

    @Test
    void stalePartialAndMissingDamageReasonFailBeforeAnySecondReceipt() {
        UUID tenant=UUID.randomUUID(), order=UUID.randomUUID(), id=UUID.randomUUID(), item=UUID.randomUUID();
        var sale=sold(tenant,order,"8","3",0);
        stubReturn(tenant,id,order,"PROCESSING",line(item,sale,"3","0"));
        var input=request(id,new LineRequest(item,null,BigDecimal.ZERO,null,BigDecimal.ONE,null,null,BigDecimal.ZERO));
        var receipt=manage.receive(tenant,actor,"tab1",input);
        assertEquals(receipt.receiptId(),manage.receive(tenant,actor,"tab1",input).receiptId());
        assertThrows(DomainException.class,()->manage.receive(tenant,actor,"tab2",input));
        var legacy=request(id,new LineRequest(item,BigDecimal.ZERO,BigDecimal.ONE,"condition only"));
        assertThrows(DomainException.class,()->manage.receive(tenant,actor,"legacy",legacy));
        assertEquals(1,count("select count(*) from return_receipts where tenant_id=?",tenant));
    }

    @Test
    void missingSalesConsentCannotBeBypassedByLegacyPayload() {
        UUID tenant=UUID.randomUUID(), order=UUID.randomUUID(), id=UUID.randomUUID(), item=UUID.randomUUID();
        var sale=sold(tenant,order,"8","3",0);
        for (Boolean consent : new Boolean[]{null,false}) {
            when(sales.findReturn(tenant,id)).thenReturn(Optional.of(new ReturnSnapshot(id,order,"ORD","PROCESSING",
                    List.of(line(item,sale,"3","0")),"PARTIAL","FAILED",consent)));
            assertThrows(DomainException.class,()->manage.receive(tenant,actor,"deny",request(id,rl(item,"1","0"))));
        }
        assertEquals(0,count("select count(*) from return_receipts where tenant_id=?",tenant));
    }

    @Test
    void invalidLastLineLeavesNoReceiptOrStockAndHistoryPagesIncludeOldDamage() {
        UUID tenant=UUID.randomUUID(), order=UUID.randomUUID(), id=UUID.randomUUID();
        var products=soldTwo(tenant,order,"120","110","10","2");
        UUID first=new UUID(0,1), last=new UUID(0,2);
        stubReturn(tenant,id,order,"PROCESSING",line(first,products[0],"110","0"),line(last,products[1],"1","0"));
        assertThrows(DomainException.class,()->manage.receive(tenant,actor,"bad",request(id,rl(first,"2","0"),rl(last,"2","0"))));
        assertEquals(0,count("select count(*) from return_receipts where tenant_id=?",tenant));
        assertEquals(0,count("select count(*) from operation_requests where tenant_id=? and operation_type='CONFIRM_RETURN_RECEIPT'",tenant));
        assertEquals(0,count("select count(*) from stock_transactions where tenant_id=? and movement_type='RETURN_IN'",tenant));
        var oldest=manage.receive(tenant,actor,"old",request(id,rl(first,"0","1")));
        for(int n=0;n<100;n++) manage.receive(tenant,actor,"batch"+n,request(id,rl(first,"1","0")));
        assertEquals(oldest.receiptId(),manage.page(tenant,"",5,20).getFirst().receiptId());
        assertEquals(20,manage.page(tenant,"ord-1",0,20).size());
        assertEquals(1,manage.page(tenant,oldest.receiptId().toString(),0,20).size());
        assertEquals(0,manage.page(UUID.randomUUID(),id.toString(),0,20).size());
        var line=manage.source(tenant,id).items().getFirst();
        assertEquals(9,line.remainingAllowed().intValueExact());
        assertEquals(101,line.receivedQuantity().intValueExact());
        assertEquals(1,line.damagedQuantity().intValueExact());
        assertEquals(100,line.sellableQuantity().intValueExact());
    }

    private static BigDecimal n(Object v) {
		BigDecimal s = ((BigDecimal) v).stripTrailingZeros();
		return s.scale() < 0 ? s.setScale(0) : s;
	}

	private int count(String sql, Object... args) {
		Integer n = jdbc.queryForObject(sql, Integer.class, args);
		return n == null ? 0 : n;
	}

	@Test
	void lostResponseReplaysCommittedReceiptEvenAfterSalesCompleted() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID item = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "PROCESSING", line(item, a, "2", "0"));
		var body = request(returnId, rl(item, "2", "0"));
        var receipt = manage.receive(tenant, actor, "lost", body);
        // The caller lost the committed response. A later Sales status must not block replay.
        stubReturn(tenant, returnId, order, "COMPLETED", line(item, a, "2", "2"));
        assertEquals(receipt.receiptId(), manage.receive(tenant, actor, "lost", body).receiptId());
		assertThrows(DomainException.class, () -> manage.receive(tenant, actor, "other", body));
		assertEquals(new BigDecimal("8"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
		assertEquals(1, manage.list(tenant, returnId).size());
	}

	@Test
	void sellableIncreasesOnHandThroughReturnInAndDamagedDoesNot() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale[] sales2 = soldTwo(tenant, order, "10", "4", "5", "2");
		Sale a = sales2[0];
		Sale b = sales2[1];
		UUID ria = UUID.randomUUID();
		UUID rib = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "4", "0"), line(rib, b, "2", "0"));
		long versionA = ((Number) balance(tenant, a.productId()).get("version")).longValue();

		ReceiptView receipt = manage.receive(tenant, actor, "k1",
				request(returnId, rl(ria, "2", "1"), rl(rib, "0", "2")));

		assertEquals("CONFIRMED", receipt.status());
		assertNotNull(receipt.stockOperationId());
		assertEquals(2, receipt.items().size());
		// a: S 6 -> 8 (sellable 2), damaged 1 only recorded
		Map<String, Object> balA = balance(tenant, a.productId());
		assertEquals(new BigDecimal("8"), n(balA.get("on_hand_quantity")));
		assertEquals(BigDecimal.ZERO, n(balA.get("reserved_quantity")));
		assertEquals(versionA + 1, ((Number) balA.get("version")).longValue());
		// b: damaged only, S stays 3
		assertEquals(new BigDecimal("3"), n(balance(tenant, b.productId()).get("on_hand_quantity")));

		List<Map<String, Object>> ledger = jdbc.queryForList("""
				SELECT * FROM stock_transactions WHERE tenant_id=? AND movement_type='RETURN_IN'
				""", tenant);
		assertEquals(1, ledger.size());
		Map<String, Object> tx = ledger.get(0);
		assertEquals(a.productId(), tx.get("product_id"));
		assertEquals(new BigDecimal("2"), n(tx.get("quantity_delta")));
		assertEquals(new BigDecimal("6"), n(tx.get("on_hand_before")));
		assertEquals(new BigDecimal("8"), n(tx.get("on_hand_after")));
		assertEquals(receipt.stockOperationId(), tx.get("operation_id"));
		assertEquals(a.orderItemId(), tx.get("order_item_id"));
		assertNotNull(tx.get("receipt_item_id"));
		Map<String, Object> item = jdbc.queryForMap("""
				SELECT received_quantity, sellable_quantity, damaged_quantity, sale_transaction_id
				FROM return_receipt_items WHERE tenant_id=? AND return_item_id=?
				""", tenant, ria);
		assertEquals(new BigDecimal("3"), n(item.get("received_quantity")));
		assertEquals(new BigDecimal("1"), n(item.get("damaged_quantity")));
		UUID saleTx = jdbc.queryForObject("SELECT transaction_id FROM stock_transactions WHERE tenant_id=? AND order_item_id=? AND movement_type='SALE_OUT'",
				UUID.class, tenant, a.orderItemId());
		assertEquals(saleTx, item.get("sale_transaction_id"));
		assertEquals(1,count("select count(*) from inventory_alerts where tenant_id=? and alert_type='RETURN_DAMAGED'",tenant));
        assertEquals(1,count("select count(*) from outbox_events where tenant_id=? and event_type='STOCK_BALANCE_CHANGED' and aggregate_type='RETURN_RECEIPT'",tenant));
        assertEquals(2,jdbc.queryForObject("select jsonb_array_length(payload->'lines') from outbox_events where tenant_id=? and event_type='RETURN_RECEIPT_CONFIRMED'",Integer.class,tenant));
        assertEquals(1,count("""
                select count(*) from outbox_events e, jsonb_array_elements(e.payload->'lines') l
                where e.tenant_id=? and e.event_type='RETURN_RECEIPT_CONFIRMED'
                  and l->>'returnItemId'=? and (l->>'receivedQuantity')::numeric=3
                """,tenant,ria.toString()));
        verify(sales,never()).reportStockReceived(any(),any(),any(),any(),any());
        assertEquals(receipt.receiptId(), manage.get(tenant, receipt.receiptId()).receiptId());
		assertEquals(receipt.stockOperationId(), manage.get(tenant, receipt.receiptId()).stockOperationId());
		assertEquals(1, manage.list(tenant, returnId).size());
		assertEquals(0, manage.list(UUID.randomUUID(), returnId).size());
	}

	@Test
	void receivingMoreThanApprovedMinusAlreadyReceivedIs409AndWritesNothing() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "2", "1")); // 1 left

		DomainException ex = assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "1", "1"))));

		assertEquals(HttpStatus.CONFLICT, ex.getStatus());
		assertEquals("RECEIVED_EXCEEDS_APPROVED", ex.getErrorCode());
		assertTrue(ex.getFieldErrors().containsKey(ria.toString()));
		assertEquals(0, count("SELECT count(*) FROM return_receipts WHERE tenant_id=?", tenant));
		assertEquals(0, count("SELECT count(*) FROM stock_transactions WHERE tenant_id=? AND movement_type='RETURN_IN'", tenant));
		assertEquals(0, count("SELECT count(*) FROM operation_requests WHERE tenant_id=? AND operation_type='CONFIRM_RETURN_RECEIPT'", tenant));
		assertEquals(new BigDecimal("6"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
		verify(sales, never()).reportStockReceived(any(), any(), any(), any(), any());
	}

	@Test
	void staleOrderSnapshotCannotBeUsedToReceiveTwice() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "3", "0")); // order never updates its counter
		manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "3", "0")));

		DomainException ex = assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k2", request(returnId, rl(ria, "1", "0"))));
		assertEquals("RECEIVED_EXCEEDS_APPROVED", ex.getErrorCode());
		assertEquals(new BigDecimal("9"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
	}

	@Test
	void orderFailureRollsBackReceiptStockAndOperation() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "4", "0"));
		org.mockito.Mockito.doThrow(DomainException.serviceUnavailable("ORDER_SERVICE_UNAVAILABLE","down"))
                .doReturn(Optional.of(new ReturnSnapshot(returnId,order,"ORD","APPROVED",List.of(line(ria,a,"4","0")),"PENDING","FAILED",true)))
                .when(sales).findReturn(tenant,returnId);
		long version = ((Number) balance(tenant, a.productId()).get("version")).longValue();

		DomainException ex = assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "2", "0"))));

		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatus());
		assertEquals(0, count("SELECT count(*) FROM return_receipts WHERE tenant_id=?", tenant));
		assertEquals(0, count("SELECT count(*) FROM return_receipt_items WHERE tenant_id=?", tenant));
		assertEquals(0, count("SELECT count(*) FROM stock_transactions WHERE tenant_id=? AND movement_type='RETURN_IN'", tenant));
		assertEquals(0, count("SELECT count(*) FROM operation_requests WHERE tenant_id=? AND operation_type='CONFIRM_RETURN_RECEIPT'", tenant));
		assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE tenant_id=? AND aggregate_type='RETURN_RECEIPT'", tenant));
		Map<String, Object> bal = balance(tenant, a.productId());
		assertEquals(new BigDecimal("6"), n(bal.get("on_hand_quantity")));
		assertEquals(version, ((Number) bal.get("version")).longValue());

		// Order recovers: the same key now succeeds because the failed attempt left no operation row.

		ReceiptView ok = manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "2", "0")));
		assertEquals("CONFIRMED", ok.status());
		assertEquals(new BigDecimal("8"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
	}

	@Test
	void sameKeyReplaysStoredReceiptAndDifferentBodyIsRejected() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "4", "0"));

		ReceiptView first = manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "2", "0")));
		// order now reports the cumulative counter, so a re-evaluation would no longer fit; replay must not re-validate
		stubReturn(tenant, returnId, order, "PROCESSING", line(ria, a, "4", "2"));
		ReceiptView replay = manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "2", "0")));

		assertEquals(first.receiptId(), replay.receiptId());
		assertEquals(first.stockOperationId(), replay.stockOperationId());
		assertEquals(1, count("SELECT count(*) FROM return_receipts WHERE tenant_id=?", tenant));
		assertEquals(1, count("SELECT count(*) FROM stock_transactions WHERE tenant_id=? AND movement_type='RETURN_IN'", tenant));
		assertEquals(new BigDecimal("8"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
		verify(sales, never()).reportStockReceived(any(), any(), any(), any(), any());

		DomainException ex = assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "1", "0"))));
		assertEquals("IDEMPOTENCY_KEY_REUSED", ex.getErrorCode());
	}

	@Test
	void productUnderCountIsRefusedLikeStockIn() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "4", "0"));
		when(activeCountLocks.findActiveCountProductIds(eq(tenant), any())).thenReturn(Set.of(a.productId()));

		DomainException ex = assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "1", "0"))));
		assertEquals("COUNT_LOCKED", ex.getErrorCode());
		assertEquals(0, count("SELECT count(*) FROM return_receipts WHERE tenant_id=?", tenant));
		verify(sales, never()).reportStockReceived(any(), any(), any(), any(), any());
	}

	@Autowired
	private com.ragpos.common.idempotency.IdempotencyService idempotency;

	@Test
	void legacyReturnInDamagedReceiptWithoutReasonReplaysSuccessfully() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();
		UUID returnItemId = UUID.randomUUID();
		UUID receiptId = UUID.randomUUID();
		UUID operationId = UUID.randomUUID();
		String key = "legacy-damaged-" + UUID.randomUUID();

		// Match JdbcReturnReceiptStore.HashPayload record field order via Jackson serialization
		String requestHash = idempotency.hash(actor, new LegacyHashPayload(returnId, "note",
				List.of(new LegacyHashLine(returnItemId, "0", "1", "vỡ góc", null, null))));
		ReceiptView stored = new ReceiptView(
				receiptId, returnId, order, "CONFIRMED", actor,
				java.time.Instant.parse("2026-12-01T00:00:00Z"), "note", operationId,
				java.time.Instant.parse("2026-12-01T00:00:00Z"),
				List.of(new com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptItemView(
						UUID.randomUUID(), returnItemId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
						BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, "vỡ góc", null, null)),
				"ORD-LEGACY");

		jdbc.update("""
				INSERT INTO operation_requests
				  (operation_id, tenant_id, operation_type, request_key, request_hash, actor_user_id, source_service, status, result_data)
				VALUES (?, ?, 'RETURN_IN', ?, ?, ?, 'inventory-service', 'SUCCEEDED', ?::jsonb)
				""", operationId, tenant, key, requestHash, actor, idempotency.toJson(stored));

		// Replaying the legacy damaged request (damaged=1, damageReasonCode=null) must succeed without INVALID_DAMAGE_REASON.
		ReceiptView replayed = manage.receive(tenant, actor, key,
				request(returnId, new LineRequest(returnItemId, BigDecimal.ZERO, BigDecimal.ONE, "vỡ góc")));
		assertEquals(receiptId, replayed.receiptId());
		assertEquals(operationId, replayed.stockOperationId());
		assertEquals(1, replayed.items().size());
		assertEquals(null, replayed.items().getFirst().damageReasonCode());
		verify(sales, never()).findReturn(any(), any());
	}

	private record LegacyHashLine(UUID returnItemId, String sellable, String damaged, String conditionNote,
			DamageReasonCode reason, String detail) {
	}

	private record LegacyHashPayload(UUID returnId, String note, List<LegacyHashLine> lines) {
	}

	@Test
	void returnStateAndInputRulesAreEnforced() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		Sale a = sold(tenant, order, "10", "4", 0);
		UUID ria = UUID.randomUUID();
		UUID returnId = UUID.randomUUID();

		when(sales.findReturn(tenant, returnId)).thenReturn(Optional.empty());
		assertEquals("RETURN_NOT_FOUND", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k1", request(returnId, rl(ria, "1", "0")))).getErrorCode());

		stubReturn(tenant, returnId, order, "REQUESTED", line(ria, a, "4", "0"));
		assertEquals("RETURN_NOT_RECEIVABLE", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k2", request(returnId, rl(ria, "1", "0")))).getErrorCode());

		stubReturn(tenant, returnId, order, "APPROVED", line(ria, a, "4", "0"));
		assertEquals("RETURN_ITEM_NOT_FOUND", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k3", request(returnId, rl(UUID.randomUUID(), "1", "0")))).getErrorCode());
		assertEquals("INVALID_QUANTITY", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k4", request(returnId, rl(ria, "0", "0")))).getErrorCode());
		assertEquals("INVALID_QUANTITY", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k5", request(returnId, rl(ria, "0.5", "0")))).getErrorCode());
		assertEquals("MISSING_IDEMPOTENCY_KEY", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, null, request(returnId, rl(ria, "1", "0")))).getErrorCode());
		assertEquals("RETURN_ITEM_DUPLICATED", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k6", request(returnId, rl(ria, "1", "0"), rl(ria, "1", "0")))).getErrorCode());

		// a return line whose SALE_OUT is unknown to this inventory
		UUID orphan = UUID.randomUUID();
		when(sales.findReturn(tenant, returnId)).thenReturn(Optional.of(new ReturnSnapshot(returnId, order, "ORD-1", "APPROVED",
				List.of(new ReturnLine(orphan, UUID.randomUUID(), a.productId(), "SP", "cai", BigDecimal.ONE, BigDecimal.ZERO)),"PENDING","NONE",true)));
		assertEquals("SALE_TRANSACTION_NOT_FOUND", assertThrows(DomainException.class,
				() -> manage.receive(tenant, actor, "k7", request(returnId, rl(orphan, "1", "0")))).getErrorCode());
		assertEquals(0, count("SELECT count(*) FROM return_receipts WHERE tenant_id=?", tenant));
		assertEquals(new BigDecimal("6"), n(balance(tenant, a.productId()).get("on_hand_quantity")));
	}
}
