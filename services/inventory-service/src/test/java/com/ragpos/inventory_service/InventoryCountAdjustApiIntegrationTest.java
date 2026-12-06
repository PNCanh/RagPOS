package com.ragpos.inventory_service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SRS FR-INV04 / FR-INV05 acceptance: count 100 → 95 (delta −5), a sale of 10 in between, approval gives S = 85 (not 95);
 * S=4, R=3 with delta −2 is refused; approving twice applies once; the requester cannot approve their own request.
 */
class InventoryCountAdjustApiIntegrationTest extends InventoryDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    private final UUID tenantId = UUID.randomUUID();
    private final UUID warehouseUserId = UUID.randomUUID();
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID colaId = UUID.randomUUID();
    private final UUID riceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        clean();
        jdbc.update("""
                INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity)
                VALUES (?, ?, 'lon', 0, 100, 0), (?, ?, 'kg', 3, 4, 3)
                """, tenantId, colaId, tenantId, riceId);
    }

    /** Counts and requests reference balances; clear them so the other test classes can still truncate inventory_balances. */
    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        jdbc.update("DELETE FROM stock_transactions");
        jdbc.update("DELETE FROM stock_adjustment_requests");
        jdbc.update("DELETE FROM stock_counts");
        jdbc.update("DELETE FROM reservation_history");
        jdbc.update("DELETE FROM stock_reservation_items");
        jdbc.update("DELETE FROM stock_reservations");
        jdbc.update("DELETE FROM operation_requests");
        jdbc.update("DELETE FROM inventory_balances");
    }

    private String warehouse() {
        return TestTokens.accessToken(tenantId, warehouseUserId, "WAREHOUSE_STAFF",
                List.of("inventory.read", "inventory.stock_out", "inventory.count", "inventory.history.read"));
    }

    private String owner() {
        return TestTokens.accessToken(tenantId, ownerUserId, "OWNER",
                List.of("inventory.read", "inventory.count", "inventory.adjust.approve", "inventory.history.read"));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String token, String body) {
        return request.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String count(String token, UUID productId, String counted) throws Exception {
        MvcResult result = mockMvc.perform(json(post("/api/inventory/counts"), token,
                        "{\"productId\":\"" + productId + "\",\"countedQuantity\":" + counted + ",\"note\":\"Kiểm kê cuối ngày\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return node(result).get("countId").asString();
    }

    private String request(String token, String body) throws Exception {
        MvcResult result = mockMvc.perform(json(post("/api/inventory/adjustments"), token, body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        return node(result).get("adjustmentId").asString();
    }

    private JsonNode node(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private BigDecimal onHand(UUID productId) {
        return jdbc.queryForObject("SELECT on_hand_quantity FROM inventory_balances WHERE product_id = ?", BigDecimal.class, productId);
    }

    @Test
    void countThenSaleThenApprovalAddsTheDeltaToCurrentStock() throws Exception {
        // count 100 → 95: delta −5 against version 0, S unchanged
        MvcResult counted = mockMvc.perform(json(post("/api/inventory/counts"), warehouse(),
                        "{\"productId\":\"" + colaId + "\",\"countedQuantity\":95,\"note\":\"Kiểm kê cuối ngày\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.systemQuantity").value(100))
                .andExpect(jsonPath("$.actualQuantity").value(95))
                .andExpect(jsonPath("$.deltaQuantity").value(-5))
                .andExpect(jsonPath("$.cutoffVersion").value(0))
                .andExpect(jsonPath("$.adjustmentId").isEmpty())
                .andReturn();
        String countId = node(counted).get("countId").asString();
        assertThat(onHand(colaId)).isEqualByComparingTo("100");

        String adjustmentId = request(warehouse(), "{\"countId\":\"" + countId + "\",\"reason\":\"Hao hụt khi xếp kệ\"}");
        mockMvc.perform(get("/api/inventory/adjustments/" + adjustmentId).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deltaQuantity").value(-5))
                .andExpect(jsonPath("$.requestedBy").value(warehouseUserId.toString()));

        // a sale of 10 happens before approval: S = 90
        mockMvc.perform(json(post("/api/inventory/stock-out"), warehouse(), "{\"productId\":\"" + colaId + "\",\"quantity\":10,\"reason\":\"Bán lẻ\"}")
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.onHandQuantity").value(90));

        // approval adds −5 to the current 90 → 85, never overwrites with the counted 95
        mockMvc.perform(json(post("/api/inventory/adjustments/" + adjustmentId + "/approve"), owner(), "{\"note\":\"Đồng ý\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adjustment.status").value("APPROVED"))
                .andExpect(jsonPath("$.adjustment.decidedBy").value(ownerUserId.toString()))
                .andExpect(jsonPath("$.transaction.movementType").value("ADJUSTMENT"))
                .andExpect(jsonPath("$.transaction.quantityDelta").value(-5))
                .andExpect(jsonPath("$.transaction.onHandBefore").value(90))
                .andExpect(jsonPath("$.transaction.onHandAfter").value(85))
                .andExpect(jsonPath("$.transaction.adjustmentId").value(adjustmentId))
                .andExpect(jsonPath("$.balance.onHandQuantity").value(85));
        assertThat(onHand(colaId)).isEqualByComparingTo("85");
        assertThat(jdbc.queryForObject("SELECT status FROM operation_requests WHERE request_key = ?", String.class, "adjustment:" + adjustmentId))
                .isEqualTo("SUCCEEDED");

        // approving again is a no-op: same answer, S stays 85, one ADJUSTMENT row
        mockMvc.perform(json(post("/api/inventory/adjustments/" + adjustmentId + "/approve"), owner(), "{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adjustment.status").value("APPROVED"))
                .andExpect(jsonPath("$.balance.onHandQuantity").value(85));
        assertThat(onHand(colaId)).isEqualByComparingTo("85");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE movement_type = 'ADJUSTMENT'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT version FROM inventory_balances WHERE product_id = ?", Long.class, colaId)).isEqualTo(2L);

        // rejecting an applied request is refused; lists show the link between count and request
        mockMvc.perform(json(post("/api/inventory/adjustments/" + adjustmentId + "/reject"), owner(), "{\"note\":\"muộn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ADJUSTMENT_NOT_PENDING"));
        mockMvc.perform(get("/api/inventory/adjustments?status=APPROVED").header("Authorization", "Bearer " + warehouse()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].adjustmentId").value(adjustmentId));
        mockMvc.perform(get("/api/inventory/counts?productId=" + colaId).header("Authorization", "Bearer " + warehouse()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].countId").value(countId))
                .andExpect(jsonPath("$.items[0].adjustmentId").value(adjustmentId));
        mockMvc.perform(get("/api/inventory/transactions?type=ADJUSTMENT").header("Authorization", "Bearer " + warehouse()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].adjustmentId").value(adjustmentId));
    }

    @Test
    void adjustmentCannotTakeStockBelowReservedOrZero() throws Exception {
        // S=4, R=3: −2 would leave 2 < R → refused at approval, nothing changes, request stays PENDING
        String tooLow = request(warehouse(), "{\"productId\":\"" + riceId + "\",\"delta\":-2,\"reason\":\"Gạo ẩm\"}");
        mockMvc.perform(json(post("/api/inventory/adjustments/" + tooLow + "/approve"), owner(), "{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ADJUSTMENT_BELOW_RESERVED"));
        assertThat(onHand(riceId)).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("SELECT status FROM stock_adjustment_requests WHERE adjustment_id = ?::uuid", String.class, tooLow))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM operation_requests", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions", Integer.class)).isZero();

        // the implicit count recorded S=4 and the intended 2
        mockMvc.perform(get("/api/inventory/counts?productId=" + riceId).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].systemQuantity").value(4))
                .andExpect(jsonPath("$.items[0].actualQuantity").value(2))
                .andExpect(jsonPath("$.items[0].adjustmentId").value(tooLow));

        // rejecting needs a reason; afterwards a smaller correction can be requested and approved: 4 − 1 = 3 ≥ R
        mockMvc.perform(json(post("/api/inventory/adjustments/" + tooLow + "/reject"), owner(), "{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REASON_REQUIRED"));
        mockMvc.perform(json(post("/api/inventory/adjustments/" + tooLow + "/reject"), owner(), "{\"note\":\"Chờ đơn đang giữ hoàn tất\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.decisionReason").value("Chờ đơn đang giữ hoàn tất"));
        String smaller = request(warehouse(), "{\"productId\":\"" + riceId + "\",\"delta\":-1,\"reason\":\"Gạo ẩm\"}");
        mockMvc.perform(json(post("/api/inventory/adjustments/" + smaller + "/approve"), owner(), "{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.onHandQuantity").value(3))
                .andExpect(jsonPath("$.balance.reservedQuantity").value(3))
                .andExpect(jsonPath("$.balance.availableQuantity").value(0));

        // a count below zero cannot even be requested; too many decimals for the unit are refused
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"productId\":\"" + riceId + "\",\"delta\":-10,\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_QUANTITY"));
        mockMvc.perform(json(post("/api/inventory/counts"), warehouse(), "{\"productId\":\"" + riceId + "\",\"countedQuantity\":2.1234}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_QUANTITY"));
    }

    @Test
    void requesterCannotApproveAndOnlyOnePendingRequestPerProduct() throws Exception {
        String countId = count(owner(), colaId, "98");
        String own = request(owner(), "{\"countId\":\"" + countId + "\",\"reason\":\"Vỡ 2 lon\"}");
        mockMvc.perform(json(post("/api/inventory/adjustments/" + own + "/approve"), owner(), "{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_APPROVAL_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("khác người đã gửi yêu cầu")));
        assertThat(onHand(colaId)).isEqualByComparingTo("100");

        // the warehouse lacks inventory.adjust.approve
        mockMvc.perform(json(post("/api/inventory/adjustments/" + own + "/approve"), warehouse(), "{}"))
                .andExpect(status().isForbidden());

        // a second request for the same product waits unless it explicitly supersedes the open one
        String secondCount = count(warehouse(), colaId, "97");
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"countId\":\"" + secondCount + "\",\"reason\":\"Đếm lại\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ADJUSTMENT_PENDING_EXISTS"));
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"countId\":\"" + countId + "\",\"reason\":\"Trùng\"}"))
                .andExpect(status().isConflict());
        MvcResult superseding = mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(),
                        "{\"countId\":\"" + secondCount + "\",\"reason\":\"Đếm lại\",\"supersedesId\":\"" + own + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deltaQuantity").value(-3))
                .andExpect(jsonPath("$.supersedesId").value(own))
                .andReturn();
        String replacement = node(superseding).get("adjustmentId").asString();
        mockMvc.perform(get("/api/inventory/adjustments/" + own).header("Authorization", "Bearer " + owner()))
                .andExpect(jsonPath("$.status").value("REJECTED"));

        // a count with no difference cannot be turned into a request; a delta that disagrees with the count is refused
        String same = count(warehouse(), colaId, "100");
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"countId\":\"" + same + "\",\"reason\":\"x\",\"supersedesId\":\"" + replacement + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("DELTA_ZERO"));
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"countId\":\"" + secondCount + "\",\"delta\":-1,\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("DELTA_MISMATCH"));

        // the owner (not the requester) approves the replacement: 100 − 3 = 97
        mockMvc.perform(json(post("/api/inventory/adjustments/" + replacement + "/approve"), owner(), "{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.onHandQuantity").value(97));
        mockMvc.perform(get("/api/inventory/adjustments?status=PENDING").header("Authorization", "Bearer " + owner()))
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void validationPermissionAndTenantGuards() throws Exception {
        mockMvc.perform(json(post("/api/inventory/counts"), warehouse(), "{\"productId\":\"" + colaId + "\",\"countedQuantity\":-1}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(json(post("/api/inventory/counts"), warehouse(), "{\"productId\":\"" + UUID.randomUUID() + "\",\"countedQuantity\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"productId\":\"" + colaId + "\",\"delta\":-1}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(json(post("/api/inventory/adjustments"), warehouse(), "{\"countId\":\"" + UUID.randomUUID() + "\",\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());

        String readOnly = TestTokens.accessToken(tenantId, UUID.randomUUID(), "SALES_STAFF", List.of("inventory.read"));
        mockMvc.perform(json(post("/api/inventory/counts"), readOnly, "{\"productId\":\"" + colaId + "\",\"countedQuantity\":1}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/inventory/counts").header("Authorization", "Bearer " + readOnly))
                .andExpect(status().isOk());

        String foreign = TestTokens.accessToken(UUID.randomUUID(), UUID.randomUUID(), "OWNER", List.of("inventory.count", "inventory.read"));
        mockMvc.perform(json(post("/api/inventory/counts"), foreign, "{\"productId\":\"" + colaId + "\",\"countedQuantity\":1}"))
                .andExpect(status().isNotFound());
        String countId = count(warehouse(), colaId, "99");
        mockMvc.perform(get("/api/inventory/counts").header("Authorization", "Bearer " + foreign))
                .andExpect(jsonPath("$.totalItems").value(0));
        mockMvc.perform(json(post("/api/inventory/adjustments"), foreign, "{\"countId\":\"" + countId + "\",\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
    }
}
