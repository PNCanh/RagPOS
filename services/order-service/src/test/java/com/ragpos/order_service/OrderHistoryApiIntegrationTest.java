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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** FR-POS09 search and detail, FR-POS10 cancel, plus the completed-orders feed Report reconciles from. */
class OrderHistoryApiIntegrationTest extends OrderDatabaseTest {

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

    @BeforeEach
    void setUp() {
        tenant = UUID.randomUUID();
        cashier = UUID.randomUUID();
        owner = UUID.randomUUID();
        cashierToken = TestTokens.accessToken(tenant, cashier, "SALES_STAFF", List.of("sales.order.create", "sales.order.read.own"));
        ownerToken = TestTokens.accessToken(tenant, owner, "OWNER",
                List.of("sales.order.create", "sales.order.read.own", "sales.order.read.all", "sales.order.cancel"));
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

    private String draft(String token, ProductSnapshot product, String qty) throws Exception {
        String orderId = body(mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andExpect(status().isCreated()).andReturn()).get("orderId").asText();
        mvc.perform(post("/api/orders/{id}/items", orderId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"" + product.productId() + "\",\"quantity\":" + qty + "}"))
                .andExpect(status().isOk());
        return orderId;
    }

    private String confirmed(String token, ProductSnapshot product, String qty) throws Exception {
        String orderId = draft(token, product, qty);
        mvc.perform(post("/api/orders/{id}/confirm", orderId).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        return orderId;
    }

    private String completed(String token, ProductSnapshot product, String qty) throws Exception {
        String orderId = confirmed(token, product, qty);
        mvc.perform(post("/api/orders/{id}/payments", orderId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"method\":\"CASH\",\"cashReceived\":9999999}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.order.status").value("COMPLETED"));
        return orderId;
    }

    private MvcResult cancel(String token, String orderId, String bodyJson, int expected) throws Exception {
        return mvc.perform(post("/api/orders/{id}/cancel", orderId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(bodyJson))
                .andExpect(status().is(expected)).andReturn();
    }

    private JsonNode search(String token, String query) throws Exception {
        return body(mvc.perform(get("/api/orders" + query).header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder builder, UUID tenantId) {
        builder.header("X-Internal-Token", "test-internal-secret").header("X-Source-Service", "report-service");
        return tenantId == null ? builder : builder.header("X-Tenant-Id", tenantId.toString());
    }

    @Test
    void searchFiltersByStatusDateCashierProductAndNumberWithinVisibility() throws Exception {
        String cashierDraft = draft(cashierToken, coffee, "1");
        String cashierSale = completed(cashierToken, rice, "2.500");
        String ownerSale = completed(ownerToken, coffee, "3");
        String today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).toString();

        // read.own: only mine, whatever filter I ask for
        JsonNode mine = search(cashierToken, "");
        assertThat(mine.get("totalItems").asInt()).isEqualTo(2);
        assertThat(search(cashierToken, "?createdBy=" + owner).get("totalItems").asInt()).isEqualTo(2); // filter ignored, still mine

        // read.all: whole tenant, filterable by cashier
        assertThat(search(ownerToken, "").get("totalItems").asInt()).isEqualTo(3);
        assertThat(search(ownerToken, "?createdBy=" + cashier).get("totalItems").asInt()).isEqualTo(2);
        assertThat(search(ownerToken, "?status=COMPLETED").get("totalItems").asInt()).isEqualTo(2);
        assertThat(search(ownerToken, "?status=DRAFT").get("items").get(0).get("orderId").asText()).isEqualTo(cashierDraft);
        assertThat(search(ownerToken, "?productId=" + rice.productId()).get("items").get(0).get("orderId").asText()).isEqualTo(cashierSale);
        assertThat(search(ownerToken, "?from=" + today + "&to=" + today).get("totalItems").asInt()).isEqualTo(3);
        assertThat(search(ownerToken, "?from=2000-01-01&to=2000-01-02").get("totalItems").asInt()).isZero();
        String number = search(ownerToken, "?status=COMPLETED&createdBy=" + owner).get("items").get(0).get("orderNumber").asText();
        JsonNode byNumber = search(ownerToken, "?q=" + number.substring(number.length() - 4));
        assertThat(byNumber.get("items")).anyMatch(o -> o.get("orderId").asText().equals(ownerSale));
        mvc.perform(get("/api/orders?from=2026-02-02&to=2026-01-01").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));

        // newest first
        JsonNode all = search(ownerToken, "?size=2");
        assertThat(all.get("items")).hasSize(2);
        assertThat(all.get("totalPages").asInt()).isEqualTo(2);
        assertThat(all.get("items").get(0).get("orderId").asText()).isEqualTo(ownerSale);
    }

    @Test
    void detailCarriesHistoryAndPaymentAndRespectsOwnership() throws Exception {
        String orderId = completed(cashierToken, coffee, "2");
        JsonNode detail = body(mvc.perform(get("/api/orders/{id}/detail", orderId).header("Authorization", "Bearer " + cashierToken))
                .andExpect(status().isOk()).andReturn());
        assertThat(detail.get("order").get("status").asText()).isEqualTo("COMPLETED");
        assertThat(detail.get("payment").get("method").asText()).isEqualTo("CASH");
        assertThat(detail.get("payment").get("cashChange").decimalValue()).isEqualByComparingTo("9949999");
        List<String> actions = detail.get("history").valueStream().map(h -> h.get("action").asText()).toList();
        assertThat(actions).containsExactly("CREATE", "ITEM_ADDED", "CONFIRM", "PAYMENT_STARTED", "PAID", "COMPLETE");
        assertThat(detail.get("history").get(2).get("details").get("reservationId").asText()).isNotBlank();

        String stranger = TestTokens.accessToken(tenant, UUID.randomUUID(), "SALES_STAFF", List.of("sales.order.read.own"));
        mvc.perform(get("/api/orders/{id}/detail", orderId).header("Authorization", "Bearer " + stranger)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/{id}/detail", orderId).header("Authorization", "Bearer " + ownerToken)).andExpect(status().isOk());
    }

    @Test
    void cancelFreesHoldExpiresPendingQrAndRefusesPaidOrders() throws Exception {
        // permission: a cashier without sales.order.cancel is refused outright
        String draftId = draft(cashierToken, coffee, "1");
        cancel(cashierToken, draftId, "{\"reason\":\"khach doi y\"}", 403);
        cancel(ownerToken, draftId, "{\"reason\":\" \"}", 400);
        JsonNode cancelled = body(cancel(ownerToken, draftId, "{\"reason\":\"khach doi y\"}", 200));
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("cancelledAt").asText()).isNotBlank();
        assertThat(cancelled.get("cancellationReason").asText()).isEqualTo("khach doi y");
        assertThat(body(cancel(ownerToken, draftId, "{\"reason\":\"lai\"}", 200)).get("cancellationReason").asText()).isEqualTo("khach doi y");

        // awaiting payment with a pending QR: QR expired, hold released
        String qrOrder = confirmed(ownerToken, coffee, "2");
        String reservationId = body(mvc.perform(get("/api/orders/{id}", qrOrder).header("Authorization", "Bearer " + ownerToken)).andReturn())
                .get("reservationId").asText();
        JsonNode started = body(mvc.perform(post("/api/orders/{id}/payments", qrOrder).header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"method\":\"QR\"}")).andExpect(status().isCreated()).andReturn());
        UUID paymentId = UUID.fromString(started.get("payment").get("paymentId").asText());
        JsonNode view = body(cancel(ownerToken, qrOrder, "{\"reason\":\"khach khong chuyen khoan\"}", 200));
        assertThat(view.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(payments.expired).containsExactly(paymentId);
        assertThat(inventory.released).containsExactly(UUID.fromString(reservationId));

        // paid orders cannot be cancelled: returns are the way
        String paid = completed(ownerToken, coffee, "1");
        assertThat(body(cancel(ownerToken, paid, "{\"reason\":\"nham\"}", 409)).get("errorCode").asText()).isEqualTo("ORDER_PAID");
        String settledQr = confirmed(ownerToken, coffee, "1");
        UUID settled = UUID.fromString(body(mvc.perform(post("/api/orders/{id}/payments", settledQr).header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"method\":\"QR\"}")).andReturn()).get("payment").get("paymentId").asText());
        payments.settle(settled, "SUCCEEDED");
        assertThat(body(cancel(ownerToken, settledQr, "{\"reason\":\"nham\"}", 409)).get("errorCode").asText()).isEqualTo("ORDER_PAID");

        // cancelled orders show up in the history with their reason
        JsonNode list = search(ownerToken, "?status=CANCELLED");
        assertThat(list.get("totalItems").asInt()).isEqualTo(2);
    }

    @Test
    void completedFeedListsSalesInCompletionOrderPerTenantOrAcrossTenants() throws Exception {
        String first = completed(ownerToken, coffee, "1");
        String second = completed(cashierToken, rice, "1.500");
        draft(ownerToken, coffee, "1");

        JsonNode feed = body(mvc.perform(internal(get("/internal/orders/completed"), tenant)).andExpect(status().isOk()).andReturn());
        assertThat(feed.get("totalItems").asInt()).isEqualTo(2);
        assertThat(feed.get("items").get(0).get("orderId").asText()).isEqualTo(first);
        assertThat(feed.get("items").get(1).get("orderId").asText()).isEqualTo(second);
        JsonNode sale = feed.get("items").get(1);
        assertThat(sale.get("orderNumber").asText()).isNotBlank();
        assertThat(sale.get("paymentId").asText()).isNotBlank();
        assertThat(sale.get("stockOperationId").asText()).isNotBlank();
        assertThat(sale.get("items").get(0).get("sku").asText()).isEqualTo("RC-01");
        assertThat(sale.get("items").get(0).get("quantity").decimalValue()).isEqualByComparingTo("1.500");

        String since = feed.get("items").get(1).get("completedAt").asText();
        JsonNode later = body(mvc.perform(internal(get("/internal/orders/completed").param("since", since), tenant)).andReturn());
        assertThat(later.get("totalItems").asInt()).isEqualTo(1);
        assertThat(later.get("items").get(0).get("orderId").asText()).isEqualTo(second);

        // without a tenant header Report sees every tenant's sales
        JsonNode everyone = body(mvc.perform(internal(get("/internal/orders/completed").param("size", "500"), null)).andReturn());
        assertThat(everyone.get("totalItems").asInt()).isGreaterThanOrEqualTo(2);
        mvc.perform(get("/internal/orders/completed").header("Authorization", "Bearer " + ownerToken)).andExpect(status().isUnauthorized());
    }
}
