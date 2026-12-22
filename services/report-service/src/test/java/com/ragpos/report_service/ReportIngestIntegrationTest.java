package com.ragpos.report_service;

import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import com.ragpos.report_service.application.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SRS FR-REP01/02/06 acceptance: a 200k order delivered three times is counted once; a 50k refund dated 2/9 for
 * an order of 31/8 lands in 2/9; a refund that arrives before its order waits and is applied afterwards; the
 * reconciliation pass fills in what the events missed.
 */
@EnabledIfEnvironmentVariable(named = "REPORT_TEST_JDBC_URL", matches = ".+")
class ReportIngestIntegrationTest extends ReportDatabaseTest {

    private static final Instant ORDER_AT = Instant.parse("2026-08-31T16:30:00Z");   // 31/8 23:30 in Asia/Ho_Chi_Minh
    private static final Instant REFUND_AT = Instant.parse("2026-09-01T17:30:00Z");  // 2/9 00:30 in Asia/Ho_Chi_Minh

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ReconciliationService reconciliation;
    @Autowired
    private StubPortsConfig.InMemoryFeeds feeds;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final UUID orderItemId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        for (String table : List.of("report_refund_items", "report_refunds", "report_order_items", "report_orders", "daily_product_revenue",
                "daily_revenue", "report_sync_state", "reconciliation_runs", "inbox_events")) {
            jdbc.update("DELETE FROM " + table);
        }
        feeds.orders.clear();
        feeds.refunds.clear();
    }

    private MockHttpServletRequestBuilder event(UUID eventId, String source, String type, Object payload) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("tenantId", tenantId);
        envelope.put("sourceService", source);
        envelope.put("eventType", type);
        envelope.put("schemaVersion", 1);
        envelope.put("aggregateType", type.equals("OrderCompleted") ? "Order" : "Refund");
        envelope.put("aggregateId", UUID.randomUUID());
        envelope.put("occurredAt", Instant.now());
        envelope.put("payload", payload);
        return post("/internal/events")
                .header("X-Internal-Token", "test-internal-secret")
                .header("X-Source-Service", source)
                .header("X-Tenant-Id", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(envelope));
    }

    private CompletedOrder order(UUID id, UUID itemId, Instant completedAt, String total) {
        return new CompletedOrder(tenantId, id, "HD-20260831-0001", completedAt, "VND", new BigDecimal(total), UUID.randomUUID(), UUID.randomUUID(),
                List.of(new CompletedOrder.Item(itemId, productId, "SKU-1", "Cà phê sữa", "ly", new BigDecimal("4"), new BigDecimal(total))), null);
    }

    private SucceededRefund refund(UUID id, Instant refundedAt, String amount, String returned) {
        return new SucceededRefund(tenantId, id, orderId, refundedAt, new BigDecimal(amount), "VND",
                List.of(new SucceededRefund.Item(orderItemId, new BigDecimal(returned), new BigDecimal(amount))), null);
    }

    private BigDecimal daily(String column, String date) {
        return jdbc.queryForObject("SELECT " + column + " FROM daily_revenue WHERE tenant_id = ? AND report_date = ?::date", BigDecimal.class, tenantId, date);
    }

    @Test
    void ingestsTheCashCheckoutOutboxPayload() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID stockOperationId = UUID.randomUUID();
        var payload = objectMapper.readTree("""
                {
                  "tenant_id": "%s", "order_id": "%s", "order_number": "HD-20260831-0001",
                  "completed_at": "2026-08-31T18:30:00.123456+00:00", "currency": "VND",
                  "total_amount": 200000.00, "payment_id": "%s", "stock_operation_id": "%s",
                  "items": [{"order_item_id": "%s", "product_id": "%s", "sku": "SKU-1",
                    "product_name": "Cà phê sữa", "unit": "ly", "quantity": 4.000,
                    "unit_price": 50000.00, "line_total_amount": 200000.00}]
                }
                """.formatted(tenantId, orderId, paymentId, stockOperationId, orderItemId, productId));

        mockMvc.perform(event(UUID.randomUUID(), "order-service", "OrderCompleted", payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"));

        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM report_orders WHERE tenant_id = ? AND order_id = ? AND payment_id = ?
                    AND stock_operation_id = ? AND order_number = 'HD-20260831-0001'
                    AND completed_at = '2026-08-31 18:30:00.123456+00'::timestamptz
                """, Integer.class, tenantId, orderId, paymentId, stockOperationId)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM report_order_items WHERE tenant_id = ? AND order_item_id = ? AND product_id = ?
                    AND sku_snapshot = 'SKU-1' AND product_name_snapshot = 'Cà phê sữa' AND unit_snapshot = 'ly'
                    AND quantity = 4 AND line_total_amount = 200000
                """, Integer.class, tenantId, orderItemId, productId)).isOne();
        assertThat(daily("sales_amount", "2026-09-01")).isEqualByComparingTo("200000.00");
        assertThat(jdbc.queryForObject("""
                SELECT sales_amount FROM daily_product_revenue WHERE tenant_id = ? AND product_id = ?
                    AND report_date = DATE '2026-09-01' AND sold_quantity = 4
                """, BigDecimal.class, tenantId, productId)).isEqualByComparingTo("200000.00");
    }

    @Test
    void anOrderDeliveredThreeTimesIsCountedOnceAndADifferentPayloadIsAConflict() throws Exception {
        UUID eventId = UUID.randomUUID();
        CompletedOrder order = order(orderId, orderItemId, ORDER_AT, "200000.00");
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(event(eventId, "order-service", "OrderCompleted", order))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("APPLIED"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_orders WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbox_events WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(1);
        assertThat(daily("sales_amount", "2026-08-31")).isEqualByComparingTo("200000.00");
        assertThat(daily("completed_order_count", "2026-08-31")).isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT sold_quantity FROM daily_product_revenue WHERE tenant_id = ? AND product_id = ?", BigDecimal.class, tenantId, productId))
                .isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("SELECT data_version FROM report_sync_state WHERE tenant_id = ?", Long.class, tenantId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT time_zone FROM report_sync_state WHERE tenant_id = ?", String.class, tenantId)).isEqualTo("Asia/Ho_Chi_Minh");

        // same event id, different figures: recorded as a conflict, the applied facts stay as they are
        mockMvc.perform(event(eventId, "order-service", "OrderCompleted", order(orderId, orderItemId, ORDER_AT, "250000.00")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"));
        assertThat(jdbc.queryForObject("SELECT conflict_data IS NOT NULL FROM inbox_events WHERE tenant_id = ?", Boolean.class, tenantId)).isTrue();
        assertThat(daily("sales_amount", "2026-08-31")).isEqualByComparingTo("200000.00");

        // the same order under another event id (e.g. a re-emitted event) is still counted once
        mockMvc.perform(event(UUID.randomUUID(), "order-service", "OrderCompleted", order))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"));
        assertThat(daily("completed_order_count", "2026-08-31")).isEqualByComparingTo("1");

        mockMvc.perform(post("/internal/events").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aRefundLandsInItsOwnDayAndWaitsForAnOrderThatArrivesLater() throws Exception {
        UUID refundId = UUID.randomUUID();
        mockMvc.perform(event(UUID.randomUUID(), "payment-service", "RefundSucceeded", refund(refundId, REFUND_AT, "50000.00", "1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING_REFERENCE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_refunds", Integer.class)).isZero();

        mockMvc.perform(event(UUID.randomUUID(), "order-service", "OrderCompleted", order(orderId, orderItemId, ORDER_AT, "200000.00")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"));

        assertThat(jdbc.queryForObject("SELECT status FROM inbox_events WHERE event_type = 'RefundSucceeded'", String.class)).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT allocated_amount FROM report_refunds WHERE refund_id = ?", BigDecimal.class, refundId)).isEqualByComparingTo("50000.00");
        assertThat(daily("sales_amount", "2026-08-31")).isEqualByComparingTo("200000.00");
        assertThat(daily("refund_amount", "2026-08-31")).isEqualByComparingTo("0");
        assertThat(daily("sales_amount", "2026-09-02")).isEqualByComparingTo("0");
        assertThat(daily("refund_amount", "2026-09-02")).isEqualByComparingTo("50000.00");
        assertThat(daily("net_amount", "2026-09-02")).isEqualByComparingTo("-50000.00");
        assertThat(jdbc.queryForObject("SELECT returned_quantity FROM daily_product_revenue WHERE tenant_id = ? AND report_date = '2026-09-02'::date",
                BigDecimal.class, tenantId)).isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT data_version FROM report_sync_state WHERE tenant_id = ?", Long.class, tenantId)).isEqualTo(2L);

        // cumulative refunds may never exceed the order total: 50k + 160k > 200k
        mockMvc.perform(event(UUID.randomUUID(), "payment-service", "RefundSucceeded", refund(UUID.randomUUID(), REFUND_AT, "160000.00", "3")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFLICT"));
        assertThat(daily("refund_amount", "2026-09-02")).isEqualByComparingTo("50000.00");
    }

    @Test
    void reconciliationFillsInWhatTheEventsMissedAndAdvancesTheCursors() throws Exception {
        // the tenant becomes known through one event; a second order and a refund only exist in the source feeds
        mockMvc.perform(event(UUID.randomUUID(), "order-service", "OrderCompleted", order(orderId, orderItemId, ORDER_AT, "200000.00")))
                .andExpect(status().isOk());
        UUID missedOrderId = UUID.randomUUID();
        Instant missedAt = Instant.parse("2026-09-01T03:00:00Z");
        feeds.orders.add(order(orderId, orderItemId, ORDER_AT, "200000.00"));
        feeds.orders.add(order(missedOrderId, UUID.randomUUID(), missedAt, "80000.00"));
        UUID refundId = UUID.randomUUID();
        feeds.refunds.add(refund(refundId, REFUND_AT, "50000.00", "1"));
        feeds.refunds.add(new SucceededRefund(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), REFUND_AT, new BigDecimal("1"), "VND", List.of(), null));

        ReconciliationService.RunSummary run = reconciliation.reconcile(tenantId);

        assertThat(run.status()).isEqualTo("COMPLETED");
        assertThat(run.addedOrders()).isEqualTo(1);
        assertThat(run.addedRefunds()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_orders WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_refunds WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT source_channel FROM inbox_events WHERE event_id = ?", String.class, missedOrderId)).isEqualTo("RECONCILIATION");
        assertThat(daily("sales_amount", "2026-09-01")).isEqualByComparingTo("80000.00");
        assertThat(jdbc.queryForObject("SELECT sync_status FROM report_sync_state WHERE tenant_id = ?", String.class, tenantId)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT safe_source_cursors->>'orders' FROM report_sync_state WHERE tenant_id = ?", String.class, tenantId))
                .isEqualTo(missedAt.toString());
        assertThat(jdbc.queryForObject("SELECT status FROM reconciliation_runs WHERE run_id = ?", String.class, run.runId())).isEqualTo("COMPLETED");

        // a second pass finds nothing new
        ReconciliationService.RunSummary again = reconciliation.reconcile(tenantId);
        assertThat(again.addedOrders()).isZero();
        assertThat(again.addedRefunds()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_orders WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(2);
    }
}
