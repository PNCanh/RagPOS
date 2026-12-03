package com.ragpos.inventory_service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SRS FR-INV02 / FR-INV03 acceptance: S=10, R=4 (A=6); +5 -> 15; same key again stays 15; out 7 when A=6 refused. */
class StockMovementApiIntegrationTest extends InventoryDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    private final UUID tenantId = UUID.randomUUID();
    private final UUID warehouseUserId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM stock_transactions");
        jdbc.update("DELETE FROM reservation_history");
        jdbc.update("DELETE FROM stock_reservation_items");
        jdbc.update("DELETE FROM stock_reservations");
        jdbc.update("DELETE FROM operation_requests");
        jdbc.update("DELETE FROM inventory_balances");
        jdbc.update("""
                INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity)
                VALUES (?, ?, 'cai', 0, 10, 4)
                """, tenantId, productId);
    }

    private String warehouseToken() {
        return TestTokens.accessToken(tenantId, warehouseUserId, "WAREHOUSE_STAFF",
                List.of("inventory.read", "inventory.stock_in", "inventory.stock_out"));
    }

    private MockHttpServletRequestBuilder movement(String path, String key, String body) {
        return post(path)
                .header("Authorization", "Bearer " + warehouseToken())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static String body(UUID product, String quantity, String reason) {
        return "{\"productId\":\"" + product + "\",\"quantity\":" + quantity
                + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}";
    }

    @Test
    void stockInAddsToOnHandAndRepeatingTheKeyDoesNotAddTwice() throws Exception {
        String key = UUID.randomUUID().toString();
        mockMvc.perform(movement("/api/inventory/stock-in", key, body(productId, "5", "Nhập hàng từ NCC A")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.movementType").value("STOCK_IN"))
                .andExpect(jsonPath("$.transaction.quantityDelta").value(5))
                .andExpect(jsonPath("$.transaction.onHandBefore").value(10))
                .andExpect(jsonPath("$.transaction.onHandAfter").value(15))
                .andExpect(jsonPath("$.balance.onHandQuantity").value(15))
                .andExpect(jsonPath("$.balance.reservedQuantity").value(4))
                .andExpect(jsonPath("$.balance.availableQuantity").value(11));

        // retry with the same key and payload: same answer, S stays 15, one ledger row
        mockMvc.perform(movement("/api/inventory/stock-in", key, body(productId, "5", "Nhập hàng từ NCC A")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.onHandQuantity").value(15));
        assertThat(jdbc.queryForObject("SELECT on_hand_quantity FROM inventory_balances WHERE product_id = ?", BigDecimal.class, productId))
                .isEqualByComparingTo("15");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE product_id = ?", Integer.class, productId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM operation_requests WHERE request_key = ?", String.class, key)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT version FROM inventory_balances WHERE product_id = ?", Long.class, productId)).isEqualTo(1L);

        // same key, different payload: refused
        mockMvc.perform(movement("/api/inventory/stock-in", key, body(productId, "7", "Nhập hàng từ NCC A")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REUSED"));

        // a new key is a new movement; stock-in without a reason gets the default one
        mockMvc.perform(movement("/api/inventory/stock-in", UUID.randomUUID().toString(), body(productId, "5", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.onHandQuantity").value(20))
                .andExpect(jsonPath("$.transaction.reason").value("Nhập kho thủ công"));
    }

    @Test
    void stockOutIsLimitedToAvailableAndNeedsAReason() throws Exception {
        // S=10, R=4 -> A=6: taking 7 is refused and nothing changes
        mockMvc.perform(movement("/api/inventory/stock-out", UUID.randomUUID().toString(), body(productId, "7", "Hàng hỏng")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_STOCK"));
        assertThat(jdbc.queryForObject("SELECT on_hand_quantity FROM inventory_balances WHERE product_id = ?", BigDecimal.class, productId))
                .isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM operation_requests", Integer.class)).isZero();

        mockMvc.perform(movement("/api/inventory/stock-out", UUID.randomUUID().toString(), body(productId, "2", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REASON_REQUIRED"));

        mockMvc.perform(movement("/api/inventory/stock-out", UUID.randomUUID().toString(), body(productId, "6", "Hàng hỏng")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.movementType").value("STOCK_OUT"))
                .andExpect(jsonPath("$.transaction.quantityDelta").value(-6))
                .andExpect(jsonPath("$.balance.onHandQuantity").value(4))
                .andExpect(jsonPath("$.balance.availableQuantity").value(0));
    }

    @Test
    void validationPermissionAndTenantGuards() throws Exception {
        // missing Idempotency-Key header
        mockMvc.perform(post("/api/inventory/stock-in")
                        .header("Authorization", "Bearer " + warehouseToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body(productId, "1", null)))
                .andExpect(status().isBadRequest());

        // quantity must be positive and must respect quantity_scale 0
        mockMvc.perform(movement("/api/inventory/stock-in", UUID.randomUUID().toString(), body(productId, "0", null)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(movement("/api/inventory/stock-in", UUID.randomUUID().toString(), body(productId, "1.5", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_QUANTITY"));

        // unknown product in this tenant
        mockMvc.perform(movement("/api/inventory/stock-in", UUID.randomUUID().toString(), body(UUID.randomUUID(), "1", null)))
                .andExpect(status().isNotFound());

        // another tenant cannot move this product
        String foreign = TestTokens.accessToken(UUID.randomUUID(), UUID.randomUUID(), "OWNER", List.of("inventory.stock_in"));
        mockMvc.perform(post("/api/inventory/stock-in")
                        .header("Authorization", "Bearer " + foreign)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(productId, "1", null)))
                .andExpect(status().isNotFound());

        // read-only user lacks inventory.stock_in
        String readOnly = TestTokens.accessToken(tenantId, UUID.randomUUID(), "SALES_STAFF", List.of("inventory.read"));
        mockMvc.perform(post("/api/inventory/stock-in")
                        .header("Authorization", "Bearer " + readOnly)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(productId, "1", null)))
                .andExpect(status().isForbidden());
    }
}
