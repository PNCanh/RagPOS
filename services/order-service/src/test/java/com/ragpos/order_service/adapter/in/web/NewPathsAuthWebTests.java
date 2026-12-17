package com.ragpos.order_service.adapter.in.web;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.adapter.out.persistence.OrderFeedQueries;
import com.ragpos.order_service.application.command.LinkOrderCustomer;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Filter scope and permissions of the new ragpos-common protected paths, with the real filter and no database. */
@SpringBootTest(properties = {
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
class NewPathsAuthWebTests {

    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";

    @MockitoBean JdbcClient jdbcClient;
    @MockitoBean LinkOrderCustomer.Store customerStore;
    @MockitoBean OrderFeedQueries feed;
    @Autowired WebApplicationContext context;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;

    private final UUID tenant = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(ragposAuthenticationFilter.getFilter()).build();
    }

    @Test
    void customerPathNeedsJwtAndPermission() throws Exception {
        String body = "{\"customerId\":null}";
        mvc.perform(put("/api/orders/{id}/customer", order).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/orders/{id}/customer", order).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.read.own"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(customerStore);

        mvc.perform(put("/api/orders/{id}/customer", order).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(order.toString()));
        verify(customerStore).set(tenant, user, order, null);
    }

    @Test
    void customerReadNeedsAnOrderReadPermissionAndHidesInaccessibleOrders() throws Exception {
        mvc.perform(get("/api/orders/{id}/customer", order)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isForbidden());
        when(customerStore.find(tenant, user, false, order)).thenReturn(Optional.empty());
        mvc.perform(get("/api/orders/{id}/customer", order)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.read.own"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ORDER_NOT_FOUND"));
        UUID customer = UUID.randomUUID();
        when(customerStore.find(tenant, user, true, order)).thenReturn(Optional.of(Optional.of(customer)));
        mvc.perform(get("/api/orders/{id}/customer", order)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.read.all"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(customer.toString()));
    }

    @Test
    void internalFeedNeedsSharedSecretAndTenant() throws Exception {
        mvc.perform(get("/internal/orders/{id}/payment-state", order)).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", "wrong")
                .header("X-Tenant-Id", tenant.toString())).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", INTERNAL))
                .andExpect(status().isForbidden());
        mvc.perform(get("/internal/orders/completed").header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(feed);

        when(feed.paymentState(tenant, order)).thenReturn(Optional.empty());
        mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isNotFound());
        when(feed.paymentState(tenant, order))
                .thenReturn(Optional.of(new OrderFeedQueries.PaymentState(order, "AWAITING_PAYMENT", null, "NONE")));
        mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentState").value("NONE"))
                .andExpect(jsonPath("$.orderStatus").value("AWAITING_PAYMENT"));
    }

    @Test
    void feedRejectsBadPagingAndPassesSinceThrough() throws Exception {
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "inventory-service").header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PAGE"));
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("size", "501"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(feed);
        Instant since = Instant.parse("2026-12-01T00:00:00Z");
        org.mockito.Mockito.doReturn(new OrderFeedQueries.CompletedPage(List.of(), 1, 3))
                .when(feed).completed(tenant, since, 1, 5);
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString())
                        .param("since", since.toString()).param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.totalPages").value(3));
    }

    @Test
    void existingOrderPathsStayOutsideTheNewFilter() throws Exception {
        // Still handled by AuthProfileClient: a missing bearer header is its 401, not the ragpos filter's.
        mvc.perform(get("/api/orders/{id}", order)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").doesNotExist());
    }

    private String token(List<String> permissions) {
        return Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", user.toString()).claim("tenant_id", tenant.toString())
                .claim("role", "CASHIER").claim("permissions", permissions).claim("sid", UUID.randomUUID().toString())
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }
}
