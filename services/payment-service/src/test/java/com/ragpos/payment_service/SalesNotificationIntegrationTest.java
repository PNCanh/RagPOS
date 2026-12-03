package com.ragpos.payment_service;

import com.ragpos.payment_service.StubSalesConfig.Notification;
import com.ragpos.payment_service.application.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Branch 13: every terminal payment state reaches Sales exactly once, after commit. */
class SalesNotificationIntegrationTest extends PaymentDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PaymentService paymentService;
    @Autowired
    StubSalesConfig.RecordingSalesPort sales;

    UUID tenant;
    UUID cashier;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        sales.sent.clear();
        sales.refunds.clear();
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder builder) {
        return builder.header("X-Internal-Token", TestTokens.INTERNAL_SECRET)
                .header("X-Tenant-Id", tenant.toString())
                .header("X-Actor-User-Id", cashier.toString())
                .header("X-Source-Service", "order-service");
    }

    private JsonNode create(String key, String content, int expected) throws Exception {
        return json.readTree(mvc.perform(internal(post("/internal/payments")).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString());
    }

    @Test
    void cashSettlementIsReportedOnceEvenWhenTheRequestIsReplayed() throws Exception {
        UUID order = UUID.randomUUID();
        String body = "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":50000,\"cashReceived\":50000}";
        UUID paymentId = UUID.fromString(create("c1", body, 201).get("paymentId").asText());
        create("c1", body, 201);
        assertThat(sales.forOrder(order)).containsExactly(new Notification(tenant, order, paymentId, "SUCCEEDED"));
    }

    @Test
    void qrResultsAndExpiriesAreReportedToSales() throws Exception {
        UUID order = UUID.randomUUID();
        String qr = "{\"orderId\":\"" + order + "\",\"method\":\"QR\",\"amount\":15000}";
        UUID first = UUID.fromString(create("q1", qr, 201).get("paymentId").asText());
        assertThat(sales.forOrder(order)).isEmpty(); // pending is not a result

        mvc.perform(internal(post("/internal/payments/{id}/expire", first))).andExpect(status().isOk());
        mvc.perform(internal(post("/internal/payments/{id}/expire", first))).andExpect(status().isOk());
        assertThat(sales.forOrder(order)).containsExactly(new Notification(tenant, order, first, "EXPIRED"));

        UUID second = UUID.fromString(create("q2", qr, 201).get("paymentId").asText());
        String token = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create"));
        mvc.perform(post("/api/payments/{id}/mock/fail", second).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        assertThat(sales.forOrder(order)).hasSize(2).last().isEqualTo(new Notification(tenant, order, second, "FAILED"));

        UUID third = UUID.fromString(create("q3", qr, 201).get("paymentId").asText());
        mvc.perform(post("/api/payments/{id}/mock/confirm", third).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        assertThat(sales.forOrder(order)).hasSize(3).last().isEqualTo(new Notification(tenant, order, third, "SUCCEEDED"));

        // the overdue sweep reports too
        UUID lateOrder = UUID.randomUUID();
        UUID fourth = UUID.fromString(create("q4", "{\"orderId\":\"" + lateOrder + "\",\"method\":\"QR\",\"amount\":15000}", 201)
                .get("paymentId").asText());
        jdbc.update("update payments set expires_at = now() - interval '1 minute' where payment_id = ?", fourth);
        assertThat(paymentService.expireOverdue()).isGreaterThanOrEqualTo(1);
        assertThat(sales.forOrder(lateOrder)).containsExactly(new Notification(tenant, lateOrder, fourth, "EXPIRED"));
    }

    @Test
    void refundOfAReturnIsReportedToSalesOnce() throws Exception {
        UUID order = UUID.randomUUID();
        UUID returnId = UUID.randomUUID();
        UUID paymentId = UUID.fromString(create("r1", "{\"orderId\":\"" + order + "\",\"method\":\"CASH\",\"amount\":80000,\"cashReceived\":80000}", 201)
                .get("paymentId").asText());
        String refund = "{\"returnId\":\"" + returnId + "\",\"amount\":30000,\"reason\":\"Khach tra 1 mon\"}";
        UUID refundId = UUID.fromString(json.readTree(mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId))
                        .contentType(MediaType.APPLICATION_JSON).content(refund))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("refundId").asText());
        mvc.perform(internal(post("/internal/payments/{id}/refunds", paymentId)).contentType(MediaType.APPLICATION_JSON).content(refund))
                .andExpect(status().isCreated()); // replay
        assertThat(sales.refunds).containsExactly(new StubSalesConfig.RefundNotification(tenant, returnId, refundId, "SUCCEEDED"));
    }
}
