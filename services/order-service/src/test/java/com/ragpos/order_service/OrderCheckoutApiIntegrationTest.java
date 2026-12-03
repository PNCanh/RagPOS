package com.ragpos.order_service;

import com.ragpos.order_service.application.port.out.ProductPort.ProductSnapshot;
import com.ragpos.order_service.application.service.PendingStockScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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

/** FR-POS07/08: collect cash or QR, deduct stock through the hold, complete the order once and emit OrderCompleted once. */
class OrderCheckoutApiIntegrationTest extends OrderDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PendingStockScheduler scheduler;

    UUID tenant;
    UUID cashier;
    String cashierToken;
    ProductSnapshot coffee;

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create", "sales.order.read.own"));
        coffee = products.add("CF-01", "Ca phe sua", 0, "25000", "ACTIVE");
        inventory.reset();
        payments.reset();
        inventory.available.put(coffee.productId(), new BigDecimal("10"));
    }

    private String confirmedOrder(String qty) throws Exception {
        MvcResult created = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()).andReturn();
        String orderId = body(created).get("orderId").asText();
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + coffee.productId() + "\",\"quantity\":" + qty + "}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/orders/{id}/confirm", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk());
        return orderId;
    }

    private MvcResult pay(String orderId, String body, int expected) throws Exception {
        return mvc.perform(post("/api/orders/{id}/payments", orderId).header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn();
    }

    private MvcResult paymentResult(String orderId, UUID paymentId, String status, int expected) throws Exception {
        return mvc.perform(post("/internal/orders/{id}/payment-result", orderId)
                        .header("X-Internal-Token", "test-internal-secret")
                        .header("X-Tenant-Id", tenant.toString())
                        .header("X-Source-Service", "payment-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"" + paymentId + "\",\"status\":\"" + status + "\"}"))
                .andExpect(status().is(expected)).andReturn();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode order(String orderId) throws Exception {
        return body(mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
    }

    private int completedEvents(String orderId) {
        Integer n = jdbc.queryForObject("select count(*) from outbox_events where aggregate_id = ?::uuid and event_type = 'OrderCompleted'",
                Integer.class, orderId);
        return n == null ? 0 : n;
    }

    @Test
    void cashCompletesOrderDeductsStockAndEmitsOneEvent() throws Exception {
        String orderId = confirmedOrder("2");
        UUID reservationId = UUID.fromString(order(orderId).get("reservationId").asText());

        JsonNode view = body(pay(orderId, "{\"method\":\"CASH\",\"cashReceived\":60000}", 201));
        assertThat(view.get("order").get("status").asText()).isEqualTo("COMPLETED");
        assertThat(view.get("order").get("paidAt").asText()).isNotBlank();
        assertThat(view.get("order").get("completedAt").asText()).isNotBlank();
        assertThat(view.get("order").get("stockOperationId").asText()).isEqualTo(inventory.commitsByOrder.get(UUID.fromString(orderId)).toString());
        assertThat(view.get("payment").get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(view.get("payment").get("cashChange").decimalValue()).isEqualByComparingTo("10000");
        assertThat(inventory.holdStatus.get(reservationId)).isEqualTo("COMMITTED");
        assertThat(completedEvents(orderId)).isEqualTo(1);
        String payload = jdbc.queryForObject("select payload::text from outbox_events where aggregate_id = ?::uuid", String.class, orderId);
        assertThat(payload).contains("\"orderNumber\"").contains("\"items\"").contains(coffee.productId().toString());

        // a second attempt is refused: the order is done
        assertThat(body(pay(orderId, "{\"method\":\"CASH\",\"cashReceived\":60000}", 409)).get("errorCode").asText()).isEqualTo("ORDER_COMPLETED");
        assertThat(payments.createCalls).isEqualTo(1);
        assertThat(completedEvents(orderId)).isEqualTo(1);
    }

    @Test
    void qrStaysPendingUntilPaymentReportsSuccessAndResultIsIdempotent() throws Exception {
        String orderId = confirmedOrder("1");
        JsonNode started = body(pay(orderId, "{\"method\":\"QR\"}", 201));
        assertThat(started.get("order").get("status").asText()).isEqualTo("AWAITING_PAYMENT");
        assertThat(started.get("payment").get("status").asText()).isEqualTo("PENDING");
        assertThat(started.get("payment").get("qrPayload").asText()).startsWith("000201");
        UUID paymentId = UUID.fromString(started.get("payment").get("paymentId").asText());
        assertThat(order(orderId).get("paymentId").asText()).isEqualTo(paymentId.toString());

        // polling while nothing has happened changes nothing
        JsonNode polled = body(mvc.perform(get("/api/orders/{id}/payment-status", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(polled.get("order").get("status").asText()).isEqualTo("AWAITING_PAYMENT");
        assertThat(inventory.commitCalls).isZero();

        // Payment reports a result it does not actually hold: refused
        assertThat(body(paymentResult(orderId, paymentId, "SUCCEEDED", 409)).get("errorCode").asText()).isEqualTo("PAYMENT_NOT_COLLECTED");

        payments.settle(paymentId, "SUCCEEDED");
        assertThat(body(paymentResult(orderId, paymentId, "SUCCEEDED", 200)).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(body(paymentResult(orderId, paymentId, "SUCCEEDED", 200)).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(inventory.commitCalls).isEqualTo(1);
        assertThat(completedEvents(orderId)).isEqualTo(1);

        // the POS poll now sees the completed order with its payment
        JsonNode done = body(mvc.perform(get("/api/orders/{id}/payment-status", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(done.get("order").get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("payment").get("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void pollAppliesSettledQrWithoutCallback() throws Exception {
        String orderId = confirmedOrder("1");
        UUID paymentId = UUID.fromString(body(pay(orderId, "{\"method\":\"QR\"}", 201)).get("payment").get("paymentId").asText());
        payments.settle(paymentId, "SUCCEEDED");
        JsonNode polled = body(mvc.perform(get("/api/orders/{id}/payment-status", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(polled.get("order").get("status").asText()).isEqualTo("COMPLETED");
        assertThat(completedEvents(orderId)).isEqualTo(1);
    }

    @Test
    void inventoryOutageParksPaidOrderUntilSchedulerCompletesIt() throws Exception {
        String orderId = confirmedOrder("3");
        inventory.commitUnavailable = true;
        JsonNode view = body(pay(orderId, "{\"method\":\"CASH\",\"cashReceived\":75000}", 201));
        assertThat(view.get("order").get("status").asText()).isEqualTo("PAID_PENDING_STOCK");
        assertThat(view.get("order").get("paidAt").asText()).isNotBlank();
        assertThat(view.get("payment").get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(completedEvents(orderId)).isZero();

        // paying again is refused: the money is already in
        assertThat(body(pay(orderId, "{\"method\":\"CASH\",\"cashReceived\":75000}", 409)).get("errorCode").asText()).isEqualTo("ORDER_PAID");

        // still down: the scheduler leaves it parked
        assertThat(scheduler.retryPendingStock()).isZero();
        assertThat(order(orderId).get("status").asText()).isEqualTo("PAID_PENDING_STOCK");

        inventory.commitUnavailable = false;
        assertThat(scheduler.retryPendingStock()).isEqualTo(1);
        JsonNode done = order(orderId);
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("stockOperationId").asText()).isNotBlank();
        assertThat(completedEvents(orderId)).isEqualTo(1);
        assertThat(scheduler.retryPendingStock()).isZero();
    }

    @Test
    void failedResultKeepsOrderAwaitingAndGuardsRejectBadStates() throws Exception {
        // not confirmed yet
        MvcResult created = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + cashierToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andReturn();
        String draft = body(created).get("orderId").asText();
        assertThat(body(pay(draft, "{\"method\":\"CASH\",\"cashReceived\":1000}", 409)).get("errorCode").asText()).isEqualTo("ORDER_NOT_CONFIRMED");

        String orderId = confirmedOrder("1");
        assertThat(body(pay(orderId, "{\"method\":\"CARD\"}", 400)).get("errorCode").asText()).isEqualTo("INVALID_PAYMENT_METHOD");
        assertThat(body(pay(orderId, "{\"method\":\"CASH\",\"cashReceived\":20000}", 400)).get("errorCode").asText()).isEqualTo("CASH_INSUFFICIENT");

        UUID paymentId = UUID.fromString(body(pay(orderId, "{\"method\":\"QR\"}", 201)).get("payment").get("paymentId").asText());
        payments.settle(paymentId, "FAILED");
        assertThat(body(paymentResult(orderId, paymentId, "FAILED", 200)).get("status").asText()).isEqualTo("AWAITING_PAYMENT");
        assertThat(inventory.commitCalls).isZero();
        Integer failedHistory = jdbc.queryForObject(
                "select count(*) from order_history where order_id = ?::uuid and action = 'PAYMENT_FAILED'", Integer.class, orderId);
        assertThat(failedHistory).isEqualTo(1);

        // the cashier can start another collection; a lapsed hold stops that
        UUID reservationId = UUID.fromString(order(orderId).get("reservationId").asText());
        inventory.expire(reservationId);
        assertThat(body(pay(orderId, "{\"method\":\"QR\"}", 409)).get("errorCode").asText()).isEqualTo("RESERVATION_EXPIRED");
        assertThat(paymentResult(orderId, paymentId, "BOGUS", 400)).isNotNull();
    }
}
