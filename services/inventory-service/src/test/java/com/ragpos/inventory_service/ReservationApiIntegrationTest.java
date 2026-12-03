package com.ragpos.inventory_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ReserveCommand;
import com.ragpos.inventory_service.application.port.in.ReservationUseCase;
import com.ragpos.inventory_service.application.service.ReservationExpiryScheduler;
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
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** FR-INV08 / FR-INV09: holds are all-or-nothing and serialised; commit deducts once; expiry asks Sales first. */
class ReservationApiIntegrationTest extends InventoryDatabaseTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ReservationUseCase reservations;
    @Autowired
    ReservationExpiryScheduler scheduler;
    @Autowired
    StubSalesConfig.InMemorySalesPort sales;

    final UUID tenant = UUID.randomUUID();
    final UUID cashier = UUID.randomUUID();
    final UUID coffee = UUID.randomUUID();
    final UUID rice = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM stock_transactions");
        jdbc.update("DELETE FROM reservation_history");
        jdbc.update("DELETE FROM stock_reservation_items");
        jdbc.update("DELETE FROM stock_reservations");
        jdbc.update("DELETE FROM operation_requests");
        jdbc.update("DELETE FROM inventory_balances");
        jdbc.update("INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity) VALUES (?, ?, 'cai', 0, 10, 0)", tenant, coffee);
        jdbc.update("INSERT INTO inventory_balances (tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity) VALUES (?, ?, 'kg', 3, 2.000, 0)", tenant, rice);
        sales.states.clear();
    }

    private MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder request) {
        return request.header("X-Internal-Token", "test-internal-secret")
                .header("X-Tenant-Id", tenant.toString())
                .header("X-Actor-User-Id", cashier.toString())
                .header("X-Source-Service", "order-service");
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private static String line(UUID productId, String quantity) {
        return "{\"orderItemId\":\"" + UUID.randomUUID() + "\",\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}";
    }

    private MvcResult reserve(UUID orderId, String key, int expected, String... lines) throws Exception {
        return mvc.perform(internal(post("/internal/reservations"))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"lines\":[" + String.join(",", lines) + "]}"))
                .andExpect(status().is(expected)).andReturn();
    }

    private BigDecimal column(String column, UUID productId) {
        return jdbc.queryForObject("SELECT " + column + " FROM inventory_balances WHERE product_id = ?", BigDecimal.class, productId);
    }

    @Test
    void reserveHoldsEveryLineAndReplaysForTheSameOrder() throws Exception {
        UUID orderId = UUID.randomUUID();
        String coffeeLine = line(coffee, "3");
        String riceLine = line(rice, "1.500");
        JsonNode view = body(reserve(orderId, orderId.toString(), 201, coffeeLine, riceLine));
        assertThat(view.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(view.get("lines")).hasSize(2);
        assertThat(Instant.parse(view.get("expiresAt").asText())).isBetween(Instant.now().plusSeconds(9 * 60), Instant.now().plusSeconds(11 * 60));
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("3");
        assertThat(column("reserved_quantity", rice)).isEqualByComparingTo("1.500");
        assertThat(column("on_hand_quantity", coffee)).isEqualByComparingTo("10");

        // same key: same hold, nothing reserved twice
        JsonNode again = body(reserve(orderId, orderId.toString(), 201, coffeeLine, riceLine));
        assertThat(again.get("reservationId").asText()).isEqualTo(view.get("reservationId").asText());
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("3");

        // another key for the same order while a hold is ACTIVE: reuse it rather than double-hold
        JsonNode other = body(reserve(orderId, UUID.randomUUID().toString(), 201, line(coffee, "3")));
        assertThat(other.get("reservationId").asText()).isEqualTo(view.get("reservationId").asText());
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("3");

        mvc.perform(internal(get("/internal/reservations/{id}", view.get("reservationId").asText())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderId").value(orderId.toString()));
    }

    @Test
    void reserveIsAllOrNothingAndReportsEveryShortProduct() throws Exception {
        UUID orderId = UUID.randomUUID();
        JsonNode error = body(reserve(orderId, orderId.toString(), 409, line(coffee, "3"), line(rice, "5")));
        assertThat(error.get("errorCode").asText()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(error.get("fieldErrors").get(rice.toString()).asText()).contains("2");
        assertThat(error.get("fieldErrors").has(coffee.toString())).isFalse();
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_reservations", Long.class)).isZero();
    }

    @Test
    void twoOrdersRacingForTheLastUnitOnlyOneWins() throws Exception {
        jdbc.update("UPDATE inventory_balances SET on_hand_quantity = 1 WHERE product_id = ?", coffee);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<CompletableFuture<String>> attempts = List.of(attempt(pool), attempt(pool));
            List<String> outcomes = attempts.stream().map(CompletableFuture::join).toList();
            assertThat(outcomes).containsExactlyInAnyOrder("ACTIVE", "INSUFFICIENT_STOCK");
        } finally {
            pool.shutdownNow();
        }
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_reservations WHERE status = 'ACTIVE'", Long.class)).isEqualTo(1L);
    }

    private CompletableFuture<String> attempt(ExecutorService pool) {
        return CompletableFuture.supplyAsync(() -> {
            UUID orderId = UUID.randomUUID();
            try {
                return reservations.reserve(tenant, cashier, orderId.toString(),
                        new ReserveCommand(orderId, List.of(new ReserveCommand.Line(UUID.randomUUID(), coffee, BigDecimal.ONE)))).status().name();
            } catch (DomainException ex) {
                return ex.getErrorCode();
            }
        }, pool);
    }

    @Test
    void releaseFreesTheHoldAndCommitAfterReleaseIsRefused() throws Exception {
        UUID orderId = UUID.randomUUID();
        String reservationId = body(reserve(orderId, orderId.toString(), 201, line(coffee, "4"))).get("reservationId").asText();

        mvc.perform(internal(post("/internal/reservations/{id}/release", reservationId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Thu ngan mo lai don\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation_history WHERE action = 'RELEASE'", Long.class)).isEqualTo(1L);

        // idempotent
        mvc.perform(internal(post("/internal/reservations/{id}/release", reservationId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("0");

        mvc.perform(internal(post("/internal/reservations/{id}/commit", reservationId))
                        .header("Idempotency-Key", orderId.toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + orderId + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("RESERVATION_NOT_ACTIVE"));
        assertThat(column("on_hand_quantity", coffee)).isEqualByComparingTo("10");

        // the order can be held again after a release, even with the same key Sales always sends (its order id)
        String second = body(reserve(orderId, orderId.toString(), 201, line(coffee, "4"))).get("reservationId").asText();
        assertThat(second).isNotEqualTo(reservationId);
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("4");
    }

    @Test
    void commitDeductsOnHandOnceAndRepeatsAreReplayed() throws Exception {
        UUID orderId = UUID.randomUUID();
        String reservationId = body(reserve(orderId, orderId.toString(), 201, line(coffee, "3"), line(rice, "0.250"))).get("reservationId").asText();

        MockHttpServletRequestBuilder commit = internal(post("/internal/reservations/{id}/commit", reservationId))
                .header("Idempotency-Key", orderId.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + orderId + "\"}");
        JsonNode result = body(mvc.perform(commit).andExpect(status().isOk()).andReturn());
        assertThat(result.get("stockOperationId").asText()).isNotBlank();
        assertThat(result.get("lines")).hasSize(2);
        assertThat(column("on_hand_quantity", coffee)).isEqualByComparingTo("7");
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("0");
        assertThat(column("on_hand_quantity", rice)).isEqualByComparingTo("1.750");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM stock_transactions WHERE movement_type = 'SALE_OUT' AND order_id = ? AND reservation_id = ?::uuid",
                Long.class, orderId, reservationId)).isEqualTo(2L);

        JsonNode replay = body(mvc.perform(commit).andExpect(status().isOk()).andReturn());
        assertThat(replay.get("stockOperationId").asText()).isEqualTo(result.get("stockOperationId").asText());
        assertThat(column("on_hand_quantity", coffee)).isEqualByComparingTo("7");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transactions", Long.class)).isEqualTo(2L);

        mvc.perform(internal(post("/internal/reservations/{id}/release", reservationId)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("RESERVATION_COMMITTED"));
    }

    @Test
    void overdueHoldsAreExpiredOnlyWhenSalesConfirmsNoMoneyWasCollected() throws Exception {
        UUID unpaid = UUID.randomUUID();
        UUID paid = UUID.randomUUID();
        UUID pending = UUID.randomUUID();
        String unpaidHold = body(reserve(unpaid, unpaid.toString(), 201, line(coffee, "2"))).get("reservationId").asText();
        String paidHold = body(reserve(paid, paid.toString(), 201, line(coffee, "3"))).get("reservationId").asText();
        String pendingHold = body(reserve(pending, pending.toString(), 201, line(coffee, "4"))).get("reservationId").asText();
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("9");
        jdbc.update("UPDATE stock_reservations SET created_at = now() - interval '11 minutes', expires_at = now() - interval '1 minute'");
        sales.set(unpaid, "EXPIRED");
        sales.set(paid, "SUCCEEDED");
        sales.set(pending, "PENDING");

        assertThat(scheduler.expireOverdue()).isEqualTo(2);

        assertThat(jdbc.queryForObject("SELECT status FROM stock_reservations WHERE reservation_id = ?::uuid", String.class, unpaidHold)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT status FROM stock_reservations WHERE reservation_id = ?::uuid", String.class, paidHold)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT requires_reconciliation FROM stock_reservations WHERE reservation_id = ?::uuid", Boolean.class, paidHold)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM stock_reservations WHERE reservation_id = ?::uuid", String.class, pendingHold)).isEqualTo("ACTIVE");
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("7");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation_history WHERE action = 'EXPIRE'", Long.class)).isEqualTo(1L);

        // nothing left to do until Sales reports the pending payment as settled
        assertThat(scheduler.expireOverdue()).isZero();
        sales.set(pending, "FAILED");
        assertThat(scheduler.expireOverdue()).isEqualTo(1);
        assertThat(column("reserved_quantity", coffee)).isEqualByComparingTo("3");
    }
}
