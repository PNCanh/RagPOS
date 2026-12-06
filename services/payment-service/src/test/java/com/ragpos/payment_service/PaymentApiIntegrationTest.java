package com.ragpos.payment_service;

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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentApiIntegrationTest extends PaymentDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    UUID tenant;
    UUID cashier;
    String cashierToken;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create"));
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder builder) {
        return builder.header("X-Internal-Token", TestTokens.INTERNAL_SECRET)
                .header("X-Tenant-Id", tenant.toString())
                .header("X-Actor-User-Id", cashier.toString())
                .header("X-Source-Service", "order-service");
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode createPayment(String key, String content, int expected) throws Exception {
        return body(mvc.perform(post("/api/payments").header("Authorization", "Bearer " + cashierToken)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().is(expected)).andReturn());
    }

    @Test
    void cashPaymentSucceedsImmediatelyAndOrderIsChargedOnce() throws Exception {
        UUID order = UUID.randomUUID();
        createPayment("k1", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":50000,\"cashReceived\":40000}", 400);
        JsonNode paid = createPayment("k2", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":50000,\"cashReceived\":60000}", 201);
        assertThat(paid.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(paid.get("cashChange").decimalValue()).isEqualByComparingTo("10000");
        assertThat(paid.get("paidAt").isNull()).isFalse();
        assertThat(paid.get("currency").asText()).isEqualTo("VND");
        JsonNode replay = createPayment("k2", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":50000,\"cashReceived\":60000}", 201);
        assertThat(replay.get("paymentId").asText()).isEqualTo(paid.get("paymentId").asText());
        JsonNode again = createPayment("k3", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":50000,\"cashReceived\":60000}", 409);
        assertThat(again.get("errorCode").asText()).isEqualTo("PAYMENT_ALREADY_COLLECTED");
    }

    @Test
    void qrSessionIsSettledOnlyByAValidSignedCallbackOnce() throws Exception {
        UUID order = UUID.randomUUID();
        JsonNode pending = createPayment("q1", "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":120000}", 201);
        assertThat(pending.get("status").asText()).isEqualTo("PENDING");
        assertThat(pending.get("qrPayload").asText()).startsWith("000201010212").contains("5303704").contains("5406120000");
        assertThat(pending.get("expiresAt").isNull()).isFalse();
        String tx = pending.get("providerTransactionId").asText();
        String paymentId = pending.get("paymentId").asText();

        // Same order, same amount, still pending -> the open session is reused.
        JsonNode reused = createPayment("q2", "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":120000}", 201);
        assertThat(reused.get("paymentId").asText()).isEqualTo(paymentId);

        String bad = "{\"eventId\":\"evt-bad\",\"transactionId\":\"" + tx + "\",\"status\":\"SUCCEEDED\",\"amount\":120000,\"currency\":\"VND\"}";
        mvc.perform(post("/api/payments/webhooks/MOCK_VIETQR").contentType(MediaType.APPLICATION_JSON).content(bad)
                        .header("X-Signature", "deadbeef"))
                .andExpect(status().isUnauthorized());

        String mismatch = "{\"eventId\":\"evt-mismatch\",\"transactionId\":\"" + tx + "\",\"status\":\"SUCCEEDED\",\"amount\":100000,\"currency\":\"VND\"}";
        mvc.perform(post("/api/payments/webhooks/MOCK_VIETQR").contentType(MediaType.APPLICATION_JSON).content(mismatch)
                        .header("X-Signature", TestTokens.hmac(mismatch)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AMOUNT_MISMATCH"));
        mvc.perform(get("/api/payments/{id}", paymentId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));

        String good = "{\"eventId\":\"evt-1\",\"transactionId\":\"" + tx + "\",\"status\":\"SUCCEEDED\",\"amount\":120000,\"currency\":\"VND\",\"paidAt\":\"2026-12-02T10:00:00Z\"}";
        mvc.perform(post("/api/payments/webhooks/MOCK_VIETQR").contentType(MediaType.APPLICATION_JSON).content(good)
                        .header("X-Signature", TestTokens.hmac(good)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("APPLIED"));
        mvc.perform(post("/api/payments/webhooks/MOCK_VIETQR").contentType(MediaType.APPLICATION_JSON).content(good)
                        .header("X-Signature", TestTokens.hmac(good)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("DUPLICATE_IGNORED"));
        mvc.perform(get("/api/payments/{id}", paymentId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.paidAt").value("2026-12-02T10:00:00Z"));

        Integer notifications = jdbc.queryForObject("select count(*) from payment_notifications where payment_id = ?::uuid", Integer.class, paymentId);
        assertThat(notifications).isEqualTo(2); // mismatch (rejected) + applied; unsigned and duplicate are not attached/stored twice
        Integer rejected = jdbc.queryForObject("select count(*) from payment_notifications where processing_status = 'REJECTED'", Integer.class);
        assertThat(rejected).isGreaterThanOrEqualTo(2);

        // Once collected, a second QR session for the same order is refused and the mock cannot flip it again.
        JsonNode blocked = createPayment("q3", "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":120000}", 409);
        assertThat(blocked.get("errorCode").asText()).isEqualTo("PAYMENT_ALREADY_COLLECTED");
        mvc.perform(post("/api/payments/{id}/mock/fail", paymentId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isConflict());
    }

    @Test
    void mockConfirmSettlesQrAndExpireWorksOnlyWhilePending() throws Exception {
        UUID order = UUID.randomUUID();
        String paymentId = createPayment("m1", "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":15000}", 201).get("paymentId").asText();
        mvc.perform(internal(post("/internal/payments/{id}/expire", paymentId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        mvc.perform(internal(post("/internal/payments/{id}/expire", paymentId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));

        // The expired session is replaced by a new one, which the mock then confirms.
        String second = createPayment("m2", "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":15000}", 201).get("paymentId").asText();
        assertThat(second).isNotEqualTo(paymentId);
        mvc.perform(post("/api/payments/{id}/mock/confirm", second).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        mvc.perform(internal(post("/internal/payments/{id}/expire", second)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_NOT_PENDING"));
        mvc.perform(internal(get("/internal/payments/by-order/{order}", order)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void refundsAreBoundedIdempotentPerReturnAndPublished() throws Exception {
        UUID order = UUID.randomUUID();
        String paymentId = createPayment("r1", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":100000,\"cashReceived\":100000}", 201)
                .get("paymentId").asText();
        UUID returnId = UUID.randomUUID();
        UUID orderItem = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        String refund30 = "{\"returnId\":\"" + returnId + "\",\"amount\":30000,\"reason\":\"Khách trả 1 món\",\"items\":[{\"orderItemId\":\""
                + orderItem + "\",\"productId\":\"" + product + "\",\"returnedQuantity\":1,\"allocatedAmount\":30000}]}";
        JsonNode first = body(mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId))
                        .contentType(MediaType.APPLICATION_JSON).content(refund30))
                .andExpect(status().isCreated()).andReturn());
        assertThat(first.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(first.get("allocationStatus").asText()).isEqualTo("COMPLETE");
        assertThat(first.get("items")).hasSize(1);

        JsonNode retry = body(mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId))
                        .contentType(MediaType.APPLICATION_JSON).content(refund30))
                .andExpect(status().isCreated()).andReturn());
        assertThat(retry.get("refundId").asText()).isEqualTo(first.get("refundId").asText());

        String tooMuch = "{\"returnId\":\"" + UUID.randomUUID() + "\",\"amount\":80000,\"reason\":\"vượt\"}";
        mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId)).contentType(MediaType.APPLICATION_JSON).content(tooMuch))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REFUND_EXCEEDS_PAYMENT"));

        String rest = "{\"returnId\":\"" + UUID.randomUUID() + "\",\"amount\":70000,\"reason\":\"trả nốt\"}";
        mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId)).contentType(MediaType.APPLICATION_JSON).content(rest))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.allocationStatus").value("NONE"));
        mvc.perform(internal(get("/internal/payments/{id}", paymentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUNDED"))
                .andExpect(jsonPath("$.refundedAmount").value(org.hamcrest.Matchers.closeTo(100000.0, 0.001)));

        Integer events = jdbc.queryForObject("select count(*) from outbox_events where event_type = 'RefundSucceeded' and tenant_id = ?::uuid",
                Integer.class, tenant.toString());
        assertThat(events).isEqualTo(2);
        mvc.perform(internal(get("/internal/refunds/succeeded").param("since", "2020-01-01T00:00:00Z")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)));
        mvc.perform(internal(get("/internal/payments/{id}/refunds", paymentId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void webhookPathIsPublicButInternalPathsNeedTheToken() throws Exception {
        mvc.perform(post("/api/payments/webhooks/UNKNOWN").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/internal/payments/by-order/{order}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/payments").param("orderId", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
    }
}
