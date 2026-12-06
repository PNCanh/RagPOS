package com.ragpos.inventory_service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** FR-INV01, FR-INV06, FR-INV07 acceptance criteria from the SRS, against the real schema. */
class InventoryBalanceApiIntegrationTest extends InventoryDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    private final UUID tenantId = UUID.randomUUID();
    private final UUID otherTenantId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM stock_transactions");
        jdbc.update("DELETE FROM reservation_history");
        jdbc.update("DELETE FROM stock_reservation_items");
        jdbc.update("DELETE FROM stock_reservations");
        jdbc.update("DELETE FROM operation_requests");
        jdbc.update("DELETE FROM inventory_balances");
        // S = 20, R = 6 -> A = 14 (SRS FR-INV01 example)
        jdbc.update("""
                INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity)
                VALUES (?, ?, 'cai', 0, 20, 6)
                """, tenantId, productId);
    }

    private String ownerToken() {
        return TestTokens.accessToken(tenantId, ownerId, "OWNER",
                List.of("inventory.read", "inventory.history.read", "inventory.threshold.manage"));
    }

    private String warehouseToken() {
        return TestTokens.accessToken(tenantId, UUID.randomUUID(), "WAREHOUSE_STAFF",
                List.of("inventory.read", "inventory.history.read"));
    }

    @Test
    void availableIsOnHandMinusReservedAndLowStockFollowsThreshold() throws Exception {
        mockMvc.perform(get("/api/inventory/balances/{id}", productId).header("Authorization", "Bearer " + ownerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onHandQuantity").value(closeTo(20, 0.0001)))
                .andExpect(jsonPath("$.reservedQuantity").value(closeTo(6, 0.0001)))
                .andExpect(jsonPath("$.availableQuantity").value(closeTo(14, 0.0001)))
                .andExpect(jsonPath("$.lowStock").value(false));

        // threshold 15 -> A=14 is low stock
        mockMvc.perform(put("/api/inventory/balances/{id}/minimum", productId)
                        .header("Authorization", "Bearer " + ownerToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minimumQuantity\":15}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lowStock").value(true))
                .andExpect(jsonPath("$.onHandQuantity").value(closeTo(20, 0.0001)));

        mockMvc.perform(get("/api/inventory/balances").param("lowStock", "true").header("Authorization", "Bearer " + ownerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.totalItems").value(1));

        // threshold 5 -> no longer low stock; threshold 0 never warns even at A=0
        mockMvc.perform(put("/api/inventory/balances/{id}/minimum", productId)
                        .header("Authorization", "Bearer " + ownerToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minimumQuantity\":5}"))
                .andExpect(jsonPath("$.lowStock").value(false));
        mockMvc.perform(get("/api/inventory/balances").param("lowStock", "true").header("Authorization", "Bearer " + ownerToken()))
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/inventory/balances/summary").header("Authorization", "Bearer " + ownerToken()))
                .andExpect(jsonPath("$.productCount").value(1))
                .andExpect(jsonPath("$.reservedTotal").value(closeTo(6, 0.0001)))
                .andExpect(jsonPath("$.lowStockCount").value(0));
    }

    @Test
    void thresholdRequiresPermissionAndValidValue() throws Exception {
        mockMvc.perform(put("/api/inventory/balances/{id}/minimum", productId)
                        .header("Authorization", "Bearer " + warehouseToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minimumQuantity\":15}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));

        mockMvc.perform(put("/api/inventory/balances/{id}/minimum", productId)
                        .header("Authorization", "Bearer " + ownerToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minimumQuantity\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_THRESHOLD"));

        // quantity_scale 0 rejects a fractional threshold
        mockMvc.perform(put("/api/inventory/balances/{id}/minimum", productId)
                        .header("Authorization", "Bearer " + ownerToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minimumQuantity\":1.5}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void otherTenantCannotSeeTheProductAndAnonymousIsRejected() throws Exception {
        String foreign = TestTokens.accessToken(otherTenantId, UUID.randomUUID(), "OWNER", List.of("inventory.read"));
        mockMvc.perform(get("/api/inventory/balances/{id}", productId).header("Authorization", "Bearer " + foreign))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/inventory/balances").header("Authorization", "Bearer " + foreign))
                .andExpect(jsonPath("$.totalItems").value(0));
        mockMvc.perform(get("/api/inventory/balances"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void internalInitializeIsIdempotentAndGuardedByInternalToken() throws Exception {
        UUID newProduct = UUID.randomUUID();
        String body = "{\"productId\":\"" + newProduct + "\",\"unitCode\":\"kg\",\"quantityScale\":3}";

        mockMvc.perform(post("/internal/balances").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/internal/balances")
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.onHandQuantity").value(closeTo(0, 0.0001)))
                .andExpect(jsonPath("$.availableQuantity").value(closeTo(0, 0.0001)))
                .andExpect(jsonPath("$.unitCode").value("kg"));

        // same product again: no second row, no error
        mockMvc.perform(post("/internal/balances")
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM inventory_balances WHERE product_id = ?", Integer.class, newProduct);
        org.assertj.core.api.Assertions.assertThat(rows).isEqualTo(1);

        // different unit for an existing product is refused
        mockMvc.perform(post("/internal/balances")
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + newProduct + "\",\"unitCode\":\"g\",\"quantityScale\":0}"))
                .andExpect(status().isConflict());
    }

    @Test
    void historyEndpointsFilterByTenantProductTypeAndTime() throws Exception {
        UUID operationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO operation_requests (operation_id, tenant_id, operation_type, request_key, request_hash, status)
                VALUES (?, ?, 'STOCK_IN', 'k1', 'h1', 'SUCCEEDED')
                """, operationId, tenantId);
        Instant t1 = Instant.parse("2026-11-30T03:00:00Z");
        Instant t2 = Instant.parse("2026-12-01T03:00:00Z");
        jdbc.update("""
                INSERT INTO stock_transactions (tenant_id, product_id, movement_type, quantity_delta, on_hand_before, on_hand_after,
                    reserved_before, reserved_after, operation_id, actor_user_id, reason, occurred_at)
                VALUES (?, ?, 'STOCK_IN', 20, 0, 20, 0, 0, ?, ?, 'Nhap hang dau ky', ?)
                """, tenantId, productId, operationId, ownerId, java.sql.Timestamp.from(t1));
        jdbc.update("""
                INSERT INTO stock_transactions (tenant_id, product_id, movement_type, quantity_delta, on_hand_before, on_hand_after,
                    reserved_before, reserved_after, operation_id, actor_user_id, reason, occurred_at)
                VALUES (?, ?, 'STOCK_OUT', -2, 20, 18, 0, 0, ?, ?, 'Hang hong', ?)
                """, tenantId, productId, operationId, ownerId, java.sql.Timestamp.from(t2));

        mockMvc.perform(get("/api/inventory/transactions").header("Authorization", "Bearer " + warehouseToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].movementType").value("STOCK_OUT"));

        mockMvc.perform(get("/api/inventory/transactions").param("type", "STOCK_IN").header("Authorization", "Bearer " + warehouseToken()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].quantityDelta").value(closeTo(20, 0.0001)))
                .andExpect(jsonPath("$.items[0].onHandAfter").value(closeTo(20, 0.0001)));

        mockMvc.perform(get("/api/inventory/transactions")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-02T00:00:00Z")
                        .header("Authorization", "Bearer " + warehouseToken()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].reason").value("Hang hong"));

        mockMvc.perform(get("/api/inventory/transactions")
                        .param("from", "2026-12-02T00:00:00Z").param("to", "2026-12-01T00:00:00Z")
                        .header("Authorization", "Bearer " + warehouseToken()))
                .andExpect(status().isBadRequest());

        String foreign = TestTokens.accessToken(otherTenantId, UUID.randomUUID(), "OWNER", List.of("inventory.history.read"));
        mockMvc.perform(get("/api/inventory/transactions").header("Authorization", "Bearer " + foreign))
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/inventory/reservations/history").header("Authorization", "Bearer " + warehouseToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }
}
