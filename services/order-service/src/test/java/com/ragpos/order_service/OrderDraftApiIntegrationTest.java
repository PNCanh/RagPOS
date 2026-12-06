package com.ragpos.order_service;

import com.ragpos.order_service.application.port.out.CustomerPort.CustomerSnapshot;
import com.ragpos.order_service.application.port.out.ProductPort.ProductSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderDraftApiIntegrationTest extends OrderDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    UUID tenant;
    UUID cashier;
    UUID owner;
    String cashierToken;
    String ownerToken;
    ProductSnapshot coffee;
    ProductSnapshot rice;
    ProductSnapshot retired;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        owner = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create", "sales.order.read.own"));
        ownerToken = TestTokens.accessToken(tenant, owner, "OWNER",
                List.of("sales.order.create", "sales.order.read.all", "sales.discount.manage"));
        coffee = products.add("CF-01", "Cà phê sữa", 0, "25000", "ACTIVE");
        rice = products.add("RC-01", "Gạo ST25", 3, "32000", "ACTIVE");
        retired = products.add("OLD-01", "Hàng cũ", 0, "1000", "DISCONTINUED");
    }

    private JsonNode createDraft(String token, String key) throws Exception {
        MvcResult result = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", key))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode addItem(String token, String orderId, UUID productId, String qty, int expected) throws Exception {
        MvcResult result = mvc.perform(post("/api/orders/{id}/items", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + productId + "\",\"quantity\":" + qty + "}"))
                .andExpect(status().is(expected))
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private void setPolicy(String body) throws Exception {
        mvc.perform(put("/api/discounts/policy").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true));
    }

    private MvcResult discount(String orderId, String body, int expected) throws Exception {
        return mvc.perform(put("/api/orders/{id}/discount", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected))
                .andReturn();
    }

    @Test
    void createDraftIsIdempotentAndNumbered() throws Exception {
        JsonNode first = createDraft(cashierToken, "key-1");
        JsonNode again = createDraft(cashierToken, "key-1");
        assertThat(again.get("orderId").asText()).isEqualTo(first.get("orderId").asText());
        assertThat(first.get("orderNumber").asText()).matches("HD-\\d{8}-0001");
        JsonNode second = createDraft(cashierToken, "key-2");
        assertThat(second.get("orderNumber").asText()).endsWith("-0002");
    }

    @Test
    void addingSameProductMergesLinesAndRecalculatesTotals() throws Exception {
        String orderId = createDraft(cashierToken, UUID.randomUUID().toString()).get("orderId").asText();
        addItem(cashierToken, orderId, coffee.productId(), "2", 200);
        JsonNode view = addItem(cashierToken, orderId, coffee.productId(), "1", 200);
        assertThat(view.get("items")).hasSize(1);
        assertThat(view.get("items").get(0).get("quantity").decimalValue()).isEqualByComparingTo("3");
        assertThat(view.get("grossAmount").decimalValue()).isEqualByComparingTo("75000");
        assertThat(view.get("totalAmount").decimalValue()).isEqualByComparingTo("75000");
        assertThat(view.get("items").get(0).get("productName").asText()).isEqualTo("Cà phê sữa");
    }

    @Test
    void rejectsNonPositiveQuantityScaleOverflowAndDiscontinued() throws Exception {
        String orderId = createDraft(cashierToken, UUID.randomUUID().toString()).get("orderId").asText();
        assertThat(addItem(cashierToken, orderId, coffee.productId(), "0", 400).get("errorCode").asText()).isEqualTo("INVALID_QUANTITY");
        assertThat(addItem(cashierToken, orderId, coffee.productId(), "1.5", 400).get("errorCode").asText()).isEqualTo("INVALID_QUANTITY");
        addItem(cashierToken, orderId, rice.productId(), "1.250", 200);
        assertThat(addItem(cashierToken, orderId, retired.productId(), "1", 400).get("errorCode").asText()).isEqualTo("PRODUCT_DISCONTINUED");
    }

    @Test
    void discountIsCappedByPolicyAndProratedWithRemainderOnLastLine() throws Exception {
        String orderId = createDraft(cashierToken, UUID.randomUUID().toString()).get("orderId").asText();
        addItem(cashierToken, orderId, coffee.productId(), "1", 200);   // 25,000
        addItem(cashierToken, orderId, rice.productId(), "1.000", 200); // 32,000 -> gross 57,000

        MvcResult noPolicy = discount(orderId, "{\"type\":\"PERCENT\",\"value\":10}", 403);
        assertThat(json.readTree(noPolicy.getResponse().getContentAsString()).get("errorCode").asText()).isEqualTo("DISCOUNT_NOT_ALLOWED");

        setPolicy("{\"maxPercent\":10,\"maxAmount\":50000}");

        MvcResult tooMuch = discount(orderId, "{\"type\":\"PERCENT\",\"value\":15}", 403);
        assertThat(json.readTree(tooMuch.getResponse().getContentAsString()).get("errorCode").asText()).isEqualTo("DISCOUNT_EXCEEDS_POLICY");

        JsonNode view = json.readTree(discount(orderId, "{\"type\":\"AMOUNT\",\"value\":5000.01}", 200).getResponse().getContentAsString());
        assertThat(view.get("discountAmount").decimalValue()).isEqualByComparingTo("5000.01");
        assertThat(view.get("totalAmount").decimalValue()).isEqualByComparingTo("51999.99");
        BigDecimal lineSum = BigDecimal.ZERO;
        BigDecimal discountSum = BigDecimal.ZERO;
        for (JsonNode item : view.get("items")) {
            lineSum = lineSum.add(item.get("lineTotalAmount").decimalValue());
            discountSum = discountSum.add(item.get("lineDiscountAmount").decimalValue());
        }
        assertThat(lineSum).isEqualByComparingTo(view.get("totalAmount").decimalValue());
        assertThat(discountSum).isEqualByComparingTo("5000.01");
        // 5000.01 * 25000/57000 = 2192.99 rounded; the rounding remainder lands on the rice line.
        assertThat(view.get("items").get(0).get("lineDiscountAmount").decimalValue()).isEqualByComparingTo("2192.99");
        assertThat(view.get("items").get(1).get("lineDiscountAmount").decimalValue()).isEqualByComparingTo("2807.02");
    }

    @Test
    void removingLineKeepsDiscountWithinGrossAndOwnerSeesAllDrafts() throws Exception {
        String orderId = createDraft(cashierToken, UUID.randomUUID().toString()).get("orderId").asText();
        String itemId = addItem(cashierToken, orderId, coffee.productId(), "4", 200).get("items").get(0).get("orderItemId").asText();
        addItem(cashierToken, orderId, rice.productId(), "0.5", 200);
        setPolicy("{\"maxPercent\":100}");
        discount(orderId, "{\"type\":\"AMOUNT\",\"value\":100000}", 200);

        MvcResult removed = mvc.perform(delete("/api/orders/{id}/items/{item}", orderId, itemId)
                .header("Authorization", "Bearer " + cashierToken)).andExpect(status().isOk()).andReturn();
        JsonNode view = json.readTree(removed.getResponse().getContentAsString());
        assertThat(view.get("items")).hasSize(1);
        assertThat(view.get("grossAmount").decimalValue()).isEqualByComparingTo("16000");
        assertThat(view.get("discountAmount").decimalValue()).isEqualByComparingTo("16000");
        assertThat(view.get("totalAmount").decimalValue()).isEqualByComparingTo("0");

        String otherToken = TestTokens.accessToken(tenant, UUID.randomUUID(), "SALES_STAFF", List.of("sales.order.create", "sales.order.read.own"));
        mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/orders").header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void customerMustExistAndCanBeCleared() throws Exception {
        String orderId = createDraft(cashierToken, UUID.randomUUID().toString()).get("orderId").asText();
        UUID known = UUID.randomUUID();
        customers.customers.put(known, new CustomerSnapshot(known, "Nguyễn Văn A", "0900000000"));
        mvc.perform(put("/api/orders/{id}/customer", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"customerId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("CUSTOMER_NOT_FOUND"));
        mvc.perform(put("/api/orders/{id}/customer", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"customerId\":\"" + known + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.customerId").value(known.toString()));
        mvc.perform(put("/api/orders/{id}/customer", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.customerId").isEmpty());
    }
}
