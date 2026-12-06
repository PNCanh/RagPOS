package com.ragpos.order_service;

import com.ragpos.order_service.application.port.out.ProductPort.ProductSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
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

/** FR-POS11: returns on completed orders, approval with a prorated refund, and the two independent settlement callbacks. */
class ReturnApiIntegrationTest extends OrderDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    UUID tenant;
    UUID cashier;
    UUID manager;
    String cashierToken;
    String managerToken;
    ProductSnapshot coffee;
    ProductSnapshot rice;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        manager = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF",
                List.of("sales.order.create", "sales.order.read.own", "sales.return.create"));
        managerToken = TestTokens.accessToken(tenant, manager, "MANAGER",
                List.of("sales.order.create", "sales.order.read.all", "sales.return.create", "sales.return.approve"));
        coffee = products.add("CF-01", "Ca phe sua", 0, "25000", "ACTIVE");
        rice = products.add("RC-01", "Gao ST25", 3, "32000", "ACTIVE");
        inventory.reset();
        payments.reset();
        inventory.available.put(coffee.productId(), new BigDecimal("50"));
        inventory.available.put(rice.productId(), new BigDecimal("50.000"));
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    /** A paid order with 4 coffees (100 000) and 2.5 kg rice (80 000) = 180 000. */
    private JsonNode completedOrder() throws Exception {
        String orderId = body(mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andExpect(status().isCreated()).andReturn()).get("orderId").asText();
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + cashierToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"productId\":\"" + coffee.productId() + "\",\"quantity\":4}")).andExpect(status().isOk());
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + cashierToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"productId\":\"" + rice.productId() + "\",\"quantity\":2.5}")).andExpect(status().isOk());
        mvc.perform(post("/api/orders/{id}/confirm", orderId).header("Authorization", "Bearer " + cashierToken)).andExpect(status().isOk());
        return body(mvc.perform(post("/api/orders/{id}/payments", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"method\":\"CASH\",\"cashReceived\":200000}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.order.status").value("COMPLETED")).andReturn()).get("order");
    }

    private static String lineId(JsonNode order, ProductSnapshot product) {
        for (JsonNode item : order.get("items")) {
            if (item.get("productId").asText().equals(product.productId().toString())) {
                return item.get("orderItemId").asText();
            }
        }
        throw new AssertionError("no line for " + product.sku());
    }

    private MvcResult createReturn(String token, String orderId, String items, int expected) throws Exception {
        return mvc.perform(post("/api/returns").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"reason\":\"Khach doi y\",\"items\":[" + items + "]}"))
                .andExpect(status().is(expected)).andReturn();
    }

    private static String line(String orderItemId, String quantity) {
        return "{\"orderItemId\":\"" + orderItemId + "\",\"quantity\":" + quantity + "}";
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder builder, String source) {
        return builder.header("X-Internal-Token", "test-internal-secret").header("X-Source-Service", source)
                .header("X-Tenant-Id", tenant.toString()).contentType(MediaType.APPLICATION_JSON);
    }

    private JsonNode order(String orderId) throws Exception {
        return body(mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + managerToken)).andExpect(status().isOk()).andReturn());
    }

    @Test
    void returnsAreBoundedBySoldQuantityAcrossRequestsAndRefundIsProrated() throws Exception {
        JsonNode sale = completedOrder();
        String orderId = sale.get("orderId").asText();
        String coffeeLine = lineId(sale, coffee);
        String riceLine = lineId(sale, rice);

        // over the sold quantity on one line
        JsonNode over = body(createReturn(cashierToken, orderId, line(coffeeLine, "5"), 409));
        assertThat(over.get("errorCode").asText()).isEqualTo("RETURN_EXCEEDS_SOLD");
        assertThat(over.get("fieldErrors").has(coffeeLine)).isTrue();

        // 2 coffees + 1 kg rice: 50 000 + 32 000 expected
        JsonNode first = body(createReturn(cashierToken, orderId, line(coffeeLine, "2") + "," + line(riceLine, "1"), 201));
        String returnId = first.get("returnId").asText();
        assertThat(first.get("status").asText()).isEqualTo("REQUESTED");
        assertThat(first.get("refundAmount").decimalValue()).isEqualByComparingTo("82000.00");
        assertThat(first.get("refundStatus").asText()).isEqualTo("NONE");

        // a pending request already claims its lines: 3 more coffees would exceed 4 sold
        assertThat(body(createReturn(cashierToken, orderId, line(coffeeLine, "3"), 409)).get("errorCode").asText()).isEqualTo("RETURN_EXCEEDS_SOLD");
        assertThat(order(orderId).get("status").asText()).isEqualTo("COMPLETED"); // a request alone changes nothing

        // only sales.return.approve may decide
        mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + cashierToken)).andExpect(status().isForbidden());

        // approve 1 coffee instead of 2 (rice as requested): 25 000 + 32 000
        JsonNode approved = body(mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[" + line(coffeeLine, "1") + "," + line(riceLine, "1") + "],\"note\":\"1 ly da uong\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(approved.get("refundAmount").decimalValue()).isEqualByComparingTo("57000.00");
        assertThat(approved.get("refundStatus").asText()).isEqualTo("SUCCEEDED"); // cash settles at once
        assertThat(approved.get("status").asText()).isEqualTo("PROCESSING"); // money back, goods still out
        assertThat(approved.get("stockReturnStatus").asText()).isEqualTo("PENDING");
        assertThat(payments.refundCalls).isEqualTo(1);
        assertThat(payments.refundsByReturn.get(UUID.fromString(returnId)).amount()).isEqualByComparingTo("57000.00");
        assertThat(order(orderId).get("status").asText()).isEqualTo("RETURN_PROCESSING");
        mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + managerToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("RETURN_ALREADY_DECIDED"));

        // the rejected coffee frees its quantity: 3 coffees now fit again (4 sold - 1 approved)
        JsonNode second = body(createReturn(managerToken, orderId, line(coffeeLine, "3"), 201));
        assertThat(second.get("refundAmount").decimalValue()).isEqualByComparingTo("75000.00");
        JsonNode rejected = body(mvc.perform(post("/api/returns/{id}/reject", second.get("returnId").asText()).header("Authorization", "Bearer " + managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Hang da qua han doi tra\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(rejected.get("status").asText()).isEqualTo("REJECTED");
        assertThat(rejected.get("decisionReason").asText()).isEqualTo("Hang da qua han doi tra");

        // Inventory reports the goods back → return completes, order partially returned
        String coffeeReturnItem = approved.get("items").get(0).get("returnItemId").asText();
        String riceReturnItem = approved.get("items").get(1).get("returnItemId").asText();
        JsonNode received = body(mvc.perform(internal(post("/internal/returns/{id}/stock-received", returnId), "inventory-service")
                        .content("{\"items\":[{\"returnItemId\":\"" + coffeeReturnItem + "\",\"receivedQuantity\":1},{\"returnItemId\":\""
                                + riceReturnItem + "\",\"receivedQuantity\":1.0}],\"stockOperationId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(received.get("stockReturnStatus").asText()).isEqualTo("RECEIVED");
        assertThat(received.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(order(orderId).get("status").asText()).isEqualTo("PARTIALLY_RETURNED");

        // more than approved is refused
        mvc.perform(internal(post("/internal/returns/{id}/stock-received", returnId), "inventory-service")
                        .content("{\"items\":[{\"returnItemId\":\"" + coffeeReturnItem + "\",\"receivedQuantity\":2}]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("RECEIVED_EXCEEDS_APPROVED"));

        // everything else comes back too → RETURNED
        JsonNode rest = body(createReturn(managerToken, orderId, line(coffeeLine, "3") + "," + line(riceLine, "1.5"), 201));
        String restId = rest.get("returnId").asText();
        mvc.perform(post("/api/returns/{id}/approve", restId).header("Authorization", "Bearer " + managerToken)).andExpect(status().isOk());
        assertThat(order(orderId).get("status").asText()).isEqualTo("RETURN_PROCESSING");
        JsonNode restView = body(mvc.perform(get("/api/returns/{id}", restId).header("Authorization", "Bearer " + cashierToken)).andExpect(status().isOk()).andReturn());
        StringBuilder items = new StringBuilder();
        for (JsonNode item : restView.get("items")) {
            if (!items.isEmpty()) {
                items.append(',');
            }
            items.append("{\"returnItemId\":\"").append(item.get("returnItemId").asText()).append("\",\"receivedQuantity\":")
                    .append(item.get("approvedQuantity").decimalValue().toPlainString()).append('}');
        }
        mvc.perform(internal(post("/internal/returns/{id}/stock-received", restId), "inventory-service").content("{\"items\":[" + items + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(order(orderId).get("status").asText()).isEqualTo("RETURNED");
        assertThat(body(createReturn(managerToken, orderId, line(coffeeLine, "1"), 409)).get("errorCode").asText()).isEqualTo("ORDER_NOT_RETURNABLE");

        // list and history
        JsonNode list = body(mvc.perform(get("/api/returns?orderId=" + orderId).header("Authorization", "Bearer " + managerToken)).andExpect(status().isOk()).andReturn());
        assertThat(list.get("totalItems").asInt()).isEqualTo(3);
        assertThat(body(mvc.perform(get("/api/returns?status=REJECTED").header("Authorization", "Bearer " + managerToken)).andReturn()).get("totalItems").asInt()).isEqualTo(1);
        JsonNode history = body(mvc.perform(get("/api/orders/{id}/detail", orderId).header("Authorization", "Bearer " + managerToken)).andReturn()).get("history");
        assertThat(history.valueStream().map(h -> h.get("action").asText()).toList())
                .contains("RETURN_REQUESTED", "RETURN_APPROVED", "RETURN_REJECTED", "RETURN_STOCK_RECEIVED");
    }

    @Test
    void refundAndStockSettleIndependently() throws Exception {
        JsonNode sale = completedOrder();
        String orderId = sale.get("orderId").asText();
        String coffeeLine = lineId(sale, coffee);
        payments.refundPending = true; // an asynchronous provider: the refund outcome arrives later

        String returnId = body(createReturn(cashierToken, orderId, line(coffeeLine, "4"), 201)).get("returnId").asText();
        JsonNode approved = body(mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + managerToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(approved.get("status").asText()).isEqualTo("APPROVED");
        assertThat(approved.get("refundStatus").asText()).isEqualTo("PENDING");
        assertThat(approved.get("stockReturnStatus").asText()).isEqualTo("PENDING");
        String refundId = approved.get("refundId").asText();
        String returnItem = approved.get("items").get(0).get("returnItemId").asText();

        // goods come back first: stock side done, money side untouched
        JsonNode received = body(mvc.perform(internal(post("/internal/returns/{id}/stock-received", returnId), "inventory-service")
                        .content("{\"items\":[{\"returnItemId\":\"" + returnItem + "\",\"receivedQuantity\":4}]}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(received.get("stockReturnStatus").asText()).isEqualTo("RECEIVED");
        assertThat(received.get("refundStatus").asText()).isEqualTo("PENDING");
        assertThat(received.get("status").asText()).isEqualTo("APPROVED");
        assertThat(received.get("items").get(0).get("refundedQuantity").decimalValue()).isZero();
        assertThat(order(orderId).get("status").asText()).isEqualTo("RETURN_PROCESSING");

        // a refund id that is not ours is refused; the right one settles the money side
        mvc.perform(internal(post("/internal/returns/{id}/refund-result", returnId), "payment-service")
                        .content("{\"refundId\":\"" + UUID.randomUUID() + "\",\"status\":\"SUCCEEDED\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REFUND_MISMATCH"));
        JsonNode refunded = body(mvc.perform(internal(post("/internal/returns/{id}/refund-result", returnId), "payment-service")
                        .content("{\"refundId\":\"" + refundId + "\",\"status\":\"SUCCEEDED\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(refunded.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(refunded.get("stockReturnStatus").asText()).isEqualTo("RECEIVED"); // unchanged by the money side
        assertThat(refunded.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(refunded.get("items").get(0).get("refundedQuantity").decimalValue()).isEqualByComparingTo("4");
        // replaying the callback changes nothing
        mvc.perform(internal(post("/internal/returns/{id}/refund-result", returnId), "payment-service")
                        .content("{\"refundId\":\"" + refundId + "\",\"status\":\"SUCCEEDED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(order(orderId).get("status").asText()).isEqualTo("PARTIALLY_RETURNED"); // rice was never returned

        // Inventory can read what it needs
        JsonNode internalView = body(mvc.perform(internal(get("/internal/returns/{id}", returnId), "inventory-service")).andExpect(status().isOk()).andReturn());
        assertThat(internalView.get("stockOperationId").asText()).isNotBlank();
        assertThat(internalView.get("items").get(0).get("productId").asText()).isEqualTo(coffee.productId().toString());
    }

    @Test
    void onlySoldOrdersAcceptReturnsAndLinesMustBelongToTheOrder() throws Exception {
        String draft = body(mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andExpect(status().isCreated()).andReturn()).get("orderId").asText();
        assertThat(body(createReturn(cashierToken, draft, line(UUID.randomUUID().toString(), "1"), 409)).get("errorCode").asText()).isEqualTo("ORDER_NOT_RETURNABLE");

        JsonNode sale = completedOrder();
        String orderId = sale.get("orderId").asText();
        assertThat(body(createReturn(cashierToken, orderId, line(UUID.randomUUID().toString(), "1"), 400)).get("errorCode").asText()).isEqualTo("RETURN_ITEM_NOT_IN_ORDER");
        String coffeeLine = lineId(sale, coffee);
        assertThat(body(createReturn(cashierToken, orderId, line(coffeeLine, "1") + "," + line(coffeeLine, "1"), 400)).get("errorCode").asText()).isEqualTo("RETURN_ITEM_DUPLICATED");
        assertThat(body(createReturn(cashierToken, orderId, line(coffeeLine, "0"), 400)).get("errorCode").asText()).isEqualTo("INVALID_QUANTITY");
        mvc.perform(post("/api/returns").header("Authorization", "Bearer " + cashierToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"reason\":\"\",\"items\":[" + line(coffeeLine, "1") + "]}"))
                .andExpect(status().isBadRequest());
        // another tenant sees nothing
        String other = TestTokens.accessToken(UUID.randomUUID(), UUID.randomUUID(), "OWNER", List.of("sales.return.create", "sales.return.approve"));
        createReturn(other, orderId, line(coffeeLine, "1"), 404);
    }
}
