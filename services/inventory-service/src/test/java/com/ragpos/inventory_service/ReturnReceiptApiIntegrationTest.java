package com.ragpos.inventory_service;

import com.ragpos.inventory_service.application.port.out.SalesPort.ReturnLine;
import com.ragpos.inventory_service.application.port.out.SalesPort.ReturnSnapshot;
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

/** FR-INV10: goods of an approved return come back; only the sellable part re-enters S; Sales learns the cumulative figures. */
class ReturnReceiptApiIntegrationTest extends InventoryDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    StubSalesConfig.InMemorySalesPort sales;

    final UUID tenant = UUID.randomUUID();
    final UUID warehouse = UUID.randomUUID();
    final UUID coffee = UUID.randomUUID();
    final UUID rice = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();
    final UUID coffeeLine = UUID.randomUUID();
    final UUID riceLine = UUID.randomUUID();
    final UUID returnId = UUID.randomUUID();
    final UUID coffeeReturnItem = UUID.randomUUID();
    final UUID riceReturnItem = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("DELETE FROM stock_transactions");
        jdbc.update("DELETE FROM return_receipt_items");
        jdbc.update("DELETE FROM return_receipts");
        jdbc.update("DELETE FROM reservation_history");
        jdbc.update("DELETE FROM stock_reservation_items");
        jdbc.update("DELETE FROM stock_reservations");
        jdbc.update("DELETE FROM operation_requests");
        jdbc.update("DELETE FROM inventory_balances");
        jdbc.update("INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity) VALUES (?, ?, 'cai', 0, 10, 0)", tenant, coffee);
        jdbc.update("INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity) VALUES (?, ?, 'kg', 3, 5.000, 0)", tenant, rice);
        sales.reset();
        // the sale this return reverses: 4 coffees and 2.5 kg rice went out through a committed hold
        String reservationId = body(mvc.perform(internal(post("/internal/reservations")).header("Idempotency-Key", orderId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"lines\":[{\"orderItemId\":\"" + coffeeLine + "\",\"productId\":\"" + coffee
                                + "\",\"quantity\":4},{\"orderItemId\":\"" + riceLine + "\",\"productId\":\"" + rice + "\",\"quantity\":2.5}]}"))
                .andExpect(status().isCreated()).andReturn()).get("reservationId").asText();
        mvc.perform(internal(post("/internal/reservations/{id}/commit", reservationId)).header("Idempotency-Key", orderId.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + orderId + "\"}")).andExpect(status().isOk());
        // Sales approved 3 coffees and 1.5 kg rice back
        sales.returns.put(returnId, new ReturnSnapshot(returnId, orderId, "HD-TEST-0001", "PROCESSING", "PENDING", UUID.randomUUID(), List.of(
                new ReturnLine(coffeeReturnItem, coffeeLine, coffee, "CF-01", "Ca phe sua", "cai", 0, new BigDecimal("3"), BigDecimal.ZERO),
                new ReturnLine(riceReturnItem, riceLine, rice, "RC-01", "Gao ST25", "kg", 3, new BigDecimal("1.500"), BigDecimal.ZERO))));
    }

    @AfterEach
    void tearDown() {
        // receipts reference stock_transactions and inventory_balances; leave nothing behind for the other test classes
        jdbc.update("DELETE FROM stock_transactions WHERE movement_type = 'RETURN_IN'");
        jdbc.update("DELETE FROM return_receipt_items");
        jdbc.update("DELETE FROM return_receipts");
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder request) {
        return request.header("X-Internal-Token", TestTokens.INTERNAL_SECRET).header("X-Tenant-Id", tenant.toString())
                .header("X-Actor-User-Id", UUID.randomUUID().toString()).header("X-Source-Service", "order-service");
    }

    private String token(String... permissions) {
        return TestTokens.accessToken(tenant, warehouse, "WAREHOUSE_STAFF", List.of(permissions));
    }

    private MvcResult create(String token, String itemsJson, int expected) throws Exception {
        return mvc.perform(post("/api/inventory/return-receipts").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"returnId\":\"" + returnId + "\",\"note\":\"Khach mang toi quay\",\"items\":[" + itemsJson + "]}"))
                .andExpect(status().is(expected)).andReturn();
    }

    private static String item(UUID returnItemId, String sellable, String damaged) {
        return "{\"returnItemId\":\"" + returnItemId + "\",\"sellableQuantity\":" + sellable + ",\"damagedQuantity\":" + damaged
                + (damaged.equals("0") ? "" : ",\"conditionNote\":\"Mop lon\"") + "}";
    }

    private BigDecimal onHand(UUID productId) {
        return jdbc.queryForObject("SELECT on_hand_quantity FROM inventory_balances WHERE product_id = ?", BigDecimal.class, productId);
    }

    @Test
    void confirmStocksOnlyTheSellablePartOnceAndTellsSalesTheCumulativeFigures() throws Exception {
        String token = token("inventory.read", "inventory.return.receive");
        assertThat(onHand(coffee)).isEqualByComparingTo("6");
        assertThat(onHand(rice)).isEqualByComparingTo("2.500");

        // draft: 2 sellable + 1 damaged coffee, 1.5 kg rice
        JsonNode draft = body(create(token, item(coffeeReturnItem, "2", "1") + "," + item(riceReturnItem, "1.5", "0"), 201));
        String receiptId = draft.get("receiptId").asText();
        assertThat(draft.get("status").asText()).isEqualTo("DRAFT");
        assertThat(draft.get("items")).hasSize(2);
        assertThat(draft.get("items").get(0).get("saleTransactionId").asText()).isNotBlank();
        assertThat(onHand(coffee)).isEqualByComparingTo("6"); // a draft moves nothing

        // the draft already claims the 3 coffees: another receipt for 1 more is refused
        JsonNode over = body(create(token, item(coffeeReturnItem, "1", "0"), 409));
        assertThat(over.get("errorCode").asText()).isEqualTo("RECEIVED_EXCEEDS_APPROVED");
        assertThat(over.get("fieldErrors").has(coffeeReturnItem.toString())).isTrue();

        // Sales down while confirming: nothing moves, the receipt stays a draft
        sales.stockReceivedUnavailable = true;
        mvc.perform(post("/api/inventory/return-receipts/{id}/confirm", receiptId).header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.errorCode").value("SALES_UNAVAILABLE"));
        assertThat(onHand(coffee)).isEqualByComparingTo("6");
        assertThat(jdbc.queryForObject("SELECT status FROM return_receipts WHERE receipt_id = ?::uuid", String.class, receiptId)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM operation_requests WHERE operation_type = 'RETURN_IN'", Long.class)).isZero();

        // Sales back: RETURN_IN for the sellable part only, one operation, cumulative figures reported
        sales.stockReceivedUnavailable = false;
        JsonNode confirmed = body(mvc.perform(post("/api/inventory/return-receipts/{id}/confirm", receiptId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn());
        assertThat(confirmed.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(confirmed.get("stockOperationId").asText()).isNotBlank();
        assertThat(onHand(coffee)).isEqualByComparingTo("8"); // 6 + 2 sellable, the damaged one stays out
        assertThat(onHand(rice)).isEqualByComparingTo("4.000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE movement_type = 'RETURN_IN' AND receipt_item_id IS NOT NULL", Long.class)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT operation_id) FROM stock_transactions WHERE movement_type = 'RETURN_IN'", Long.class)).isEqualTo(1L);
        assertThat(sales.received).hasSize(1);
        assertThat(sales.received.getFirst().lines()).extracting(l -> l.returnItemId() + "=" + l.receivedQuantity().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder(coffeeReturnItem + "=3", riceReturnItem + "=1.5");
        assertThat(sales.returns.get(returnId).status()).isEqualTo("COMPLETED");

        // confirming again changes nothing
        mvc.perform(post("/api/inventory/return-receipts/{id}/confirm", receiptId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(onHand(coffee)).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE movement_type = 'RETURN_IN'", Long.class)).isEqualTo(2L);
        assertThat(sales.received).hasSize(1);

        // read back, and the completed return takes no further receipt
        JsonNode list = body(mvc.perform(get("/api/inventory/return-receipts?returnId=" + returnId).header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
        assertThat(list.get("totalItems").asInt()).isEqualTo(1);
        mvc.perform(get("/api/inventory/return-receipts/{id}", receiptId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stockOperationId").value(confirmed.get("stockOperationId").asText()));
        assertThat(body(create(token, item(coffeeReturnItem, "1", "0"), 409)).get("errorCode").asText()).isEqualTo("RETURN_NOT_RECEIVABLE");
        // the RETURN_IN shows in the product's history
        mvc.perform(get("/api/inventory/transactions?productId=" + coffee + "&type=RETURN_IN").header("Authorization", "Bearer " + token("inventory.read", "inventory.history.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void receiptsNeedThePermissionAnApprovedReturnAndValidLines() throws Exception {
        assertThat(create(token("inventory.read", "inventory.stock_in"), item(coffeeReturnItem, "1", "0"), 403)).isNotNull();
        String token = token("inventory.return.receive");

        mvc.perform(post("/api/inventory/return-receipts").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"returnId\":\"" + UUID.randomUUID() + "\",\"items\":[" + item(coffeeReturnItem, "1", "0") + "]}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("RETURN_NOT_FOUND"));
        assertThat(body(create(token, item(UUID.randomUUID(), "1", "0"), 400)).get("errorCode").asText()).isEqualTo("RETURN_ITEM_NOT_FOUND");
        assertThat(body(create(token, item(coffeeReturnItem, "0", "0"), 400)).get("errorCode").asText()).isEqualTo("INVALID_QUANTITY");
        assertThat(body(create(token, item(riceReturnItem, "1.2345", "0"), 400)).get("errorCode").asText()).isEqualTo("INVALID_QUANTITY");
        assertThat(body(create(token, item(coffeeReturnItem, "1", "0") + "," + item(coffeeReturnItem, "1", "0"), 400)).get("errorCode").asText()).isEqualTo("RETURN_ITEM_DUPLICATED");
        assertThat(body(create(token, item(coffeeReturnItem, "4", "0"), 409)).get("errorCode").asText()).isEqualTo("RECEIVED_EXCEEDS_APPROVED");

        // a return that is not approved yet takes no receipt
        ReturnSnapshot pending = sales.returns.get(returnId);
        sales.returns.put(returnId, new ReturnSnapshot(pending.returnId(), pending.orderId(), pending.orderNumber(), "REQUESTED", "NOT_REQUIRED",
                pending.stockOperationId(), pending.items()));
        assertThat(body(create(token, item(coffeeReturnItem, "1", "0"), 409)).get("errorCode").asText()).isEqualTo("RETURN_NOT_RECEIVABLE");

        // damaged goods only: a valid receipt that stocks nothing
        sales.returns.put(returnId, pending);
        String receiptId = body(create(token, item(coffeeReturnItem, "0", "3"), 201)).get("receiptId").asText();
        mvc.perform(post("/api/inventory/return-receipts/{id}/confirm", receiptId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(onHand(coffee)).isEqualByComparingTo("6");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions WHERE movement_type = 'RETURN_IN'", Long.class)).isZero();
        assertThat(sales.received.getFirst().lines()).extracting(l -> l.receivedQuantity().stripTrailingZeros().toPlainString()).containsExactly("3");
    }
}
