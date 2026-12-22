package com.ragpos.report_service;

import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FR-REP03/04/05: revenue by day / ISO week / month with gap rows, product ranking with the unallocated refund
 * remainder, snapshots and CSV exports (UTF-8 BOM, metadata header, idempotent by request key).
 */
@EnabledIfEnvironmentVariable(named = "REPORT_TEST_JDBC_URL", matches = ".+")
class ReportQueryApiIntegrationTest extends ReportDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();
    private final UUID coffee = UUID.randomUUID();
    private final UUID tea = UUID.randomUUID();
    private final UUID firstOrder = UUID.randomUUID();
    private final UUID firstOrderCoffeeLine = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        for (String table : List.of("report_exports", "report_snapshots", "report_refund_items", "report_refunds", "report_order_items", "report_orders",
                "daily_product_revenue", "daily_revenue", "report_sync_state", "reconciliation_runs", "inbox_events")) {
            jdbc.update("DELETE FROM " + table);
        }
        // ISO week 49/2026 runs Mon 30/11 .. Sun 6/12; week 50 starts Mon 7/12 (Asia/Ho_Chi_Minh)
        ingest("OrderCompleted", order(firstOrder, Instant.parse("2026-11-30T03:00:00Z"), "CASH", line(firstOrderCoffeeLine, coffee, "2", "60000.00")));
        ingest("OrderCompleted", order(UUID.randomUUID(), Instant.parse("2026-12-01T03:00:00Z"), "TRANSFER",
                line(UUID.randomUUID(), coffee, "1", "30000.00"), line(UUID.randomUUID(), tea, "3", "45000.00")));
        ingest("OrderCompleted", order(UUID.randomUUID(), Instant.parse("2026-12-06T16:59:00Z"), "QR", line(UUID.randomUUID(), tea, "1", "15000.00"))); // 6/12 23:59 VN
        ingest("OrderCompleted", order(UUID.randomUUID(), Instant.parse("2026-12-07T03:00:00Z"), null, line(UUID.randomUUID(), coffee, "1", "30000.00")));
        // 20 000 refunded on 2/12 for the first order; only 15 000 of it is tied to a sold line
        ingest("RefundSucceeded", new SucceededRefund(tenantId, UUID.randomUUID(), firstOrder, Instant.parse("2026-12-02T03:00:00Z"),
                new BigDecimal("20000.00"), "VND", List.of(new SucceededRefund.Item(firstOrderCoffeeLine, new BigDecimal("0.5"), new BigDecimal("15000.00"))), "TRANSFER"));
    }

    private CompletedOrder.Item line(UUID orderItemId, UUID productId, String quantity, String total) {
        return new CompletedOrder.Item(orderItemId, productId, productId.equals(coffee) ? "SKU-CF" : "SKU-TEA",
                productId.equals(coffee) ? "Cà phê sữa" : "Trà đào", "ly", new BigDecimal(quantity), new BigDecimal(total));
    }

    private CompletedOrder order(UUID orderId, Instant completedAt, String method, CompletedOrder.Item... items) {
        BigDecimal total = BigDecimal.ZERO;
        for (CompletedOrder.Item item : items) {
            total = total.add(item.lineTotalAmount());
        }
        return new CompletedOrder(tenantId, orderId, "HD-" + orderId.toString().substring(0, 4), completedAt, "VND", total, UUID.randomUUID(),
                UUID.randomUUID(), List.of(items), method);
    }

    private void ingest(String type, Object payload) throws Exception {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", UUID.randomUUID());
        envelope.put("tenantId", tenantId);
        envelope.put("sourceService", type.equals("OrderCompleted") ? "order-service" : "payment-service");
        envelope.put("eventType", type);
        envelope.put("schemaVersion", 1);
        envelope.put("aggregateType", "x");
        envelope.put("aggregateId", UUID.randomUUID());
        envelope.put("occurredAt", Instant.now());
        envelope.put("payload", payload);
        mockMvc.perform(post("/internal/events").header("X-Internal-Token", "test-internal-secret").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(envelope)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"));
    }

    private String token(String... permissions) {
        return "Bearer " + TestTokens.accessToken(tenantId, ownerId, "OWNER", List.of(permissions));
    }

    private JsonNode getJson(String path, String... permissions) throws Exception {
        MvcResult result = mockMvc.perform(get(path).header("Authorization", token(permissions))).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void revenueGroupsByDayWeekAndMonthWithZeroRowsForQuietPeriods() throws Exception {
        JsonNode days = getJson("/api/reports/revenue?from=2026-11-30&to=2026-12-07&groupBy=day", "report.view");
        assertThat(days.get("rows")).hasSize(8);
        assertThat(days.get("timeZone").asString()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(days.get("sync").get("dataVersion").asLong()).isEqualTo(5);
        assertThat(days.get("sync").get("syncStatus").asString()).isEqualTo("SYNCING");
        assertThat(days.get("rows").get(0).get("period").asString()).isEqualTo("2026-11-30");
        assertThat(days.get("rows").get(0).get("salesAmount").decimalValue()).isEqualByComparingTo("60000");
        assertThat(days.get("rows").get(2).get("period").asString()).isEqualTo("2026-12-02");
        assertThat(days.get("rows").get(2).get("refundAmount").decimalValue()).isEqualByComparingTo("20000");
        assertThat(days.get("rows").get(2).get("netAmount").decimalValue()).isEqualByComparingTo("-20000");
        assertThat(days.get("rows").get(3).get("completedOrderCount").asLong()).isZero();
        assertThat(days.get("rows").get(6).get("period").asString()).isEqualTo("2026-12-06");
        assertThat(days.get("rows").get(6).get("salesAmount").decimalValue()).isEqualByComparingTo("15000");
        assertThat(days.get("totals").get("salesAmount").decimalValue()).isEqualByComparingTo("180000");
        assertThat(days.get("totals").get("netAmount").decimalValue()).isEqualByComparingTo("160000");
        assertThat(days.get("totals").get("completedOrderCount").asLong()).isEqualTo(4);
        // QR counts as transfer, a missing method as cash
        assertThat(days.get("byMethod").get("cashSalesAmount").decimalValue()).isEqualByComparingTo("90000");
        assertThat(days.get("byMethod").get("transferSalesAmount").decimalValue()).isEqualByComparingTo("90000");
        assertThat(days.get("byMethod").get("cashRefundAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(days.get("byMethod").get("transferRefundAmount").decimalValue()).isEqualByComparingTo("20000");
        JsonNode lastDay = getJson("/api/reports/revenue?from=2026-12-06&to=2026-12-06&groupBy=day", "report.view");
        assertThat(lastDay.get("byMethod").get("transferSalesAmount").decimalValue()).isEqualByComparingTo("15000");
        assertThat(lastDay.get("byMethod").get("cashSalesAmount").decimalValue()).isEqualByComparingTo("0");

        JsonNode weeks = getJson("/api/reports/revenue?from=2026-11-30&to=2026-12-07&groupBy=week", "report.view");
        assertThat(weeks.get("rows")).hasSize(2);
        assertThat(weeks.get("rows").get(0).get("period").asString()).isEqualTo("2026-W49");
        assertThat(weeks.get("rows").get(0).get("label").asString()).isEqualTo("Tuần 49/2026");
        assertThat(weeks.get("rows").get(0).get("periodStart").asString()).isEqualTo("2026-11-30");
        assertThat(weeks.get("rows").get(0).get("periodEnd").asString()).isEqualTo("2026-12-06");
        assertThat(weeks.get("rows").get(0).get("salesAmount").decimalValue()).isEqualByComparingTo("150000");
        assertThat(weeks.get("rows").get(0).get("completedOrderCount").asLong()).isEqualTo(3);
        assertThat(weeks.get("rows").get(1).get("period").asString()).isEqualTo("2026-W50");
        assertThat(weeks.get("rows").get(1).get("salesAmount").decimalValue()).isEqualByComparingTo("30000");

        JsonNode months = getJson("/api/reports/revenue?from=2026-11-01&to=2026-12-31&groupBy=month", "report.view");
        assertThat(months.get("rows")).hasSize(2);
        assertThat(months.get("rows").get(0).get("label").asString()).isEqualTo("Tháng 11/2026");
        assertThat(months.get("rows").get(0).get("salesAmount").decimalValue()).isEqualByComparingTo("60000");
        assertThat(months.get("rows").get(1).get("salesAmount").decimalValue()).isEqualByComparingTo("120000");

        mockMvc.perform(get("/api/reports/revenue?from=2026-12-07&to=2026-12-01").header("Authorization", token("report.view")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_RANGE"));
        mockMvc.perform(get("/api/reports/revenue?from=2025-01-01&to=2026-12-31").header("Authorization", token("report.view")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_RANGE"));
        mockMvc.perform(get("/api/reports/revenue?from=2026-12-01&to=2026-12-07&groupBy=hour").header("Authorization", token("report.view")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_GROUP_BY"));
        mockMvc.perform(get("/api/reports/revenue?from=2026-12-01&to=2026-12-07").header("Authorization", token("sales.order.create")))
                .andExpect(status().isForbidden());
    }

    @Test
    void productsRankByRevenueOrQuantityAndShowTheUnallocatedRefundRemainder() throws Exception {
        JsonNode byRevenue = getJson("/api/reports/products?from=2026-11-30&to=2026-12-07", "report.view");
        assertThat(byRevenue.get("rows")).hasSize(2);
        JsonNode first = byRevenue.get("rows").get(0);
        assertThat(first.get("productId").asString()).isEqualTo(coffee.toString());
        assertThat(first.get("sku").asString()).isEqualTo("SKU-CF");
        assertThat(first.get("productName").asString()).isEqualTo("Cà phê sữa");
        assertThat(first.get("soldQuantity").decimalValue()).isEqualByComparingTo("4");
        assertThat(first.get("returnedQuantity").decimalValue()).isEqualByComparingTo("0.5");
        assertThat(first.get("salesAmount").decimalValue()).isEqualByComparingTo("120000");
        assertThat(first.get("refundAmount").decimalValue()).isEqualByComparingTo("15000");
        assertThat(first.get("netAmount").decimalValue()).isEqualByComparingTo("105000");
        assertThat(byRevenue.get("unallocatedRefundAmount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(byRevenue.get("totals").get("completedOrderCount").asLong()).isEqualTo(4);

        JsonNode byQuantity = getJson("/api/reports/products?from=2026-11-30&to=2026-12-07&sort=quantity", "report.view");
        assertThat(byQuantity.get("rows").get(0).get("productId").asString()).isEqualTo(tea.toString()); // 4 vs 3.5

        JsonNode one = getJson("/api/reports/products?from=2026-11-30&to=2026-12-07&productId=" + tea, "report.view");
        assertThat(one.get("rows")).hasSize(1);
        assertThat(one.get("rows").get(0).get("netQuantity").decimalValue()).isEqualByComparingTo("4");
    }

    @Test
    void aSnapshotFreezesTheReportAndAnExportIsACsvOfIt() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/reports/snapshots").header("Authorization", token("report.view")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reportType\":\"TIME\",\"from\":\"2026-11-30\",\"to\":\"2026-12-07\",\"groupBy\":\"week\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reportType").value("TIME"))
                .andExpect(jsonPath("$.dataVersion").value(5))
                .andExpect(jsonPath("$.syncStatus").value("PARTIAL"))
                .andExpect(jsonPath("$.result.rows.length()").value(2))
                .andReturn();
        String snapshotId = objectMapper.readTree(created.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("snapshotId").asString();

        // a later sale does not change the frozen snapshot
        ingest("OrderCompleted", order(UUID.randomUUID(), Instant.parse("2026-12-07T05:00:00Z"), "CASH", line(UUID.randomUUID(), tea, "1", "15000.00")));
        mockMvc.perform(get("/api/reports/snapshots/" + snapshotId).header("Authorization", token("report.view")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.totals.salesAmount").value(180000.00));

        mockMvc.perform(post("/api/reports/exports").header("Authorization", token("report.view")).header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"snapshotId\":\"" + snapshotId + "\"}"))
                .andExpect(status().isForbidden());
        MvcResult export = mockMvc.perform(post("/api/reports/exports").header("Authorization", token("report.view", "report.export")).header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"snapshotId\":\"" + snapshotId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.fileName").value("bao-cao-doanh-thu-2026-11-30_2026-12-07.csv"))
                .andReturn();
        String exportId = objectMapper.readTree(export.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("exportId").asString();
        mockMvc.perform(post("/api/reports/exports").header("Authorization", token("report.view", "report.export")).header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"snapshotId\":\"" + snapshotId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.exportId").value(exportId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM report_exports WHERE tenant_id = ?", Integer.class, tenantId)).isEqualTo(1);

        MvcResult file = mockMvc.perform(get("/api/reports/exports/" + exportId + "/file").header("Authorization", token("report.view", "report.export")))
                .andExpect(status().isOk())
                .andReturn();
        byte[] bytes = file.getResponse().getContentAsByteArray();
        assertThat(bytes[0] & 0xFF).isEqualTo(0xEF);
        assertThat(bytes[1] & 0xFF).isEqualTo(0xBB);
        assertThat(bytes[2] & 0xFF).isEqualTo(0xBF);
        String csv = new String(bytes, StandardCharsets.UTF_8);
        assertThat(file.getResponse().getContentType()).startsWith("text/csv");
        assertThat(file.getResponse().getHeader("Content-Disposition")).contains("bao-cao-doanh-thu-2026-11-30_2026-12-07.csv");
        assertThat(csv).contains("Hộ kinh doanh," + tenantId);
        assertThat(csv).contains("Múi giờ,Asia/Ho_Chi_Minh,Tiền tệ,VND");
        assertThat(csv).contains("Phiên bản dữ liệu,5,Trạng thái đồng bộ,PARTIAL");
        assertThat(csv).contains("Kỳ,Từ ngày,Đến ngày,Số đơn hoàn tất,Doanh thu bán,Tiền hoàn,Doanh thu thuần");
        assertThat(csv).contains("Tuần 49/2026,30/11/2026,06/12/2026,3,150000,20000,130000");
        assertThat(csv).contains("TỔNG CỘNG,,,4,180000,20000,160000");

        // product snapshot + export carries the unallocated remainder
        MvcResult productSnapshot = mockMvc.perform(post("/api/reports/snapshots").header("Authorization", token("report.view")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reportType\":\"PRODUCT\",\"from\":\"2026-11-30\",\"to\":\"2026-12-07\",\"sort\":\"quantity\"}"))
                .andExpect(status().isCreated()).andReturn();
        String productSnapshotId = objectMapper.readTree(productSnapshot.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("snapshotId").asString();
        MvcResult productExport = mockMvc.perform(post("/api/reports/exports").header("Authorization", token("report.view", "report.export")).header("Idempotency-Key", "k2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"snapshotId\":\"" + productSnapshotId + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        String productExportId = objectMapper.readTree(productExport.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("exportId").asString();
        String productCsv = new String(mockMvc.perform(get("/api/reports/exports/" + productExportId + "/file")
                .header("Authorization", token("report.view", "report.export"))).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(productCsv).contains("SKU-TEA,Trà đào,ly,5,0,5,75000,0,75000");
        assertThat(productCsv).contains("SKU-CF,Cà phê sữa,ly,4,0.5,3.5,120000,15000,105000");
        assertThat(productCsv).contains("Tiền hoàn chưa phân bổ theo sản phẩm,5000");
    }
}
