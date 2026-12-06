package com.ragpos.order_service;

import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;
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
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** FR-POS06: confirm holds stock and freezes the lines; reopen gives them back while nothing was paid. */
class OrderLifecycleApiIntegrationTest extends OrderDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    UUID tenant;
    UUID cashier;
    String cashierToken;
    ProductSnapshot coffee;
    ProductSnapshot rice;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create", "sales.order.read.own"));
        coffee = products.add("CF-01", "Ca phe sua", 0, "25000", "ACTIVE");
        rice = products.add("RC-01", "Gao ST25", 3, "32000", "ACTIVE");
        inventory.available.put(coffee.productId(), new BigDecimal("10"));
        inventory.available.put(rice.productId(), new BigDecimal("2.000"));
        inventory.reserveCalls = 0;
        inventory.released.clear();
        payments.byOrder.clear();
    }

    private String draftWith(UUID productId, String qty) throws Exception {
        MvcResult created = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()).andReturn();
        String orderId = json.readTree(created.getResponse().getContentAsString()).get("orderId").asText();
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + productId + "\",\"quantity\":" + qty + "}"))
                .andExpect(status().isOk());
        return orderId;
    }

    private MvcResult confirm(String orderId, String body, int expected) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/orders/{id}/confirm", orderId)
                .header("Authorization", "Bearer " + cashierToken);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request).andExpect(status().is(expected)).andReturn();
    }

    private MockHttpServletRequestBuilder internalPaymentState(String orderId, UUID tenantId) {
        return get("/internal/orders/{id}/payment-state", orderId)
                .header("X-Internal-Token", "test-internal-secret")
                .header("X-Tenant-Id", tenantId.toString())
                .header("X-Source-Service", "inventory-service");
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void confirmHoldsStockFreezesLinesAndIsIdempotent() throws Exception {
        String orderId = draftWith(coffee.productId(), "3");
        JsonNode view = body(confirm(orderId, "{\"expectedTotal\":75000}", 200));
        assertThat(view.get("status").asText()).isEqualTo("AWAITING_PAYMENT");
        assertThat(view.get("reservationId").asText()).isNotBlank();
        assertThat(Instant.parse(view.get("reservationExpiresAt").asText())).isAfter(Instant.now());
        assertThat(view.get("confirmedAt").asText()).isNotBlank();
        assertThat(inventory.available.get(coffee.productId())).isEqualByComparingTo("7");

        // a retried confirm returns the same hold without asking Inventory again
        JsonNode again = body(confirm(orderId, null, 200));
        assertThat(again.get("reservationId").asText()).isEqualTo(view.get("reservationId").asText());
        assertThat(inventory.reserveCalls).isEqualTo(1);

        // lines are frozen while awaiting payment
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + rice.productId() + "\",\"quantity\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ORDER_NOT_DRAFT"));

        // the read model carries the expiry too
        mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reservationExpiresAt").value(view.get("reservationExpiresAt").asText()));
    }

    @Test
    void confirmRejectsEmptyOrderStaleTotalAndShortage() throws Exception {
        MvcResult created = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andReturn();
        String empty = json.readTree(created.getResponse().getContentAsString()).get("orderId").asText();
        assertThat(body(confirm(empty, null, 400)).get("errorCode").asText()).isEqualTo("ORDER_EMPTY");

        String orderId = draftWith(coffee.productId(), "2");
        assertThat(body(confirm(orderId, "{\"expectedTotal\":49000}", 409)).get("errorCode").asText()).isEqualTo("TOTAL_MISMATCH");

        String tooMany = draftWith(rice.productId(), "2.500");
        JsonNode shortage = body(confirm(tooMany, null, 409));
        assertThat(shortage.get("errorCode").asText()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(shortage.get("fieldErrors").get(rice.productId().toString()).asText()).contains("2.000");
        mvc.perform(get("/api/orders/{id}", tooMany).header("Authorization", "Bearer " + cashierToken))
                .andExpect(jsonPath("$.status").value("DRAFT"));
        assertThat(inventory.available.get(rice.productId())).isEqualByComparingTo("2.000");
    }

    @Test
    void reopenReleasesHoldUnlessMoneyIsCollectedOrPending() throws Exception {
        String orderId = draftWith(coffee.productId(), "1");
        String reservationId = body(confirm(orderId, null, 200)).get("reservationId").asText();

        UUID paymentId = UUID.randomUUID();
        payments.byOrder.put(UUID.fromString(orderId), new PaymentSnapshot(paymentId, "PENDING", "QR", new BigDecimal("25000"), null));
        mvc.perform(post("/api/orders/{id}/reopen", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_PENDING"));

        payments.byOrder.put(UUID.fromString(orderId), new PaymentSnapshot(paymentId, "SUCCEEDED", "QR", new BigDecimal("25000"), Instant.now()));
        mvc.perform(post("/api/orders/{id}/reopen", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_COLLECTED"));
        assertThat(inventory.released).isEmpty();

        payments.byOrder.put(UUID.fromString(orderId), new PaymentSnapshot(paymentId, "EXPIRED", "QR", new BigDecimal("25000"), null));
        JsonNode view = body(mvc.perform(post("/api/orders/{id}/reopen", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(view.get("status").asText()).isEqualTo("DRAFT");
        assertThat(view.get("reservationId").isNull()).isTrue();
        assertThat(view.get("reservationExpiresAt").isNull()).isTrue();
        assertThat(inventory.released).containsExactly(UUID.fromString(reservationId));

        // editable again and can be confirmed a second time with a fresh hold
        mvc.perform(put("/api/orders/{id}/items/{item}", orderId, view.get("items").get(0).get("orderItemId").asText())
                        .header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isOk());
        payments.byOrder.clear();
        JsonNode second = body(confirm(orderId, "{\"expectedTotal\":50000}", 200));
        assertThat(second.get("reservationId").asText()).isNotEqualTo(reservationId);
    }

    @Test
    void internalPaymentStateMapsPaymentStatusesForInventory() throws Exception {
        String orderId = draftWith(coffee.productId(), "1");
        confirm(orderId, null, 200);

        mvc.perform(internalPaymentState(orderId, tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("AWAITING_PAYMENT"))
                .andExpect(jsonPath("$.paymentState").value("NONE"));

        UUID paymentId = UUID.randomUUID();
        payments.byOrder.put(UUID.fromString(orderId), new PaymentSnapshot(paymentId, "REFUNDED", "CASH", new BigDecimal("25000"), Instant.now()));
        mvc.perform(internalPaymentState(orderId, tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(paymentId.toString()))
                .andExpect(jsonPath("$.paymentState").value("SUCCEEDED"));

        mvc.perform(internalPaymentState(orderId, UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(get("/internal/orders/{id}/payment-state", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isUnauthorized());
    }
}
