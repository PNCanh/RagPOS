package com.ragpos.order_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.application.command.QrCheckout;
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

/** Auth and permissions of the QR endpoints and the payment-result callback, real filter, no database. */
@SpringBootTest(properties = {
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
class QrCheckoutWebTests {

    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";

    @MockitoBean JdbcClient jdbcClient;
    @MockitoBean QrCheckout checkout;
    @Autowired WebApplicationContext context;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;

    private final UUID tenant = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID payment = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(ragposAuthenticationFilter.getFilter()).build();
    }

    @Test
    void createQrNeedsJwtAndOrderCreatePermission() throws Exception {
        mvc.perform(post("/api/orders/{id}/payments/qr", order).header("Idempotency-Key", "k"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/orders/{id}/payments/qr", order).header("Idempotency-Key", "k")
                        .header("Authorization", "Bearer " + token(List.of("sales.order.read.all"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(checkout);

        when(checkout.create(tenant, user, order, "k")).thenReturn(new QrCheckout.QrPayment(payment, "PENDING",
                "000201", Instant.parse("2026-12-16T02:10:00Z"), null, new BigDecimal("45000.00"), "VND"));
        mvc.perform(post("/api/orders/{id}/payments/qr", order).header("Idempotency-Key", "k")
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentId").value(payment.toString()))
                .andExpect(jsonPath("$.qrPayload").value("000201"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.expiresAt").value("2026-12-16T02:10:00Z"));
    }

    @Test
    void statusAndCancelNeedTheirPermissions() throws Exception {
        String reader = token(List.of("sales.order.read.own"));
        mvc.perform(get("/api/orders/{id}/payment-status", order)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/orders/{id}/payment-status", order)
                .header("Authorization", "Bearer " + token(List.of("report.view")))).andExpect(status().isForbidden());
        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", order).header("Authorization", "Bearer " + reader))
                .andExpect(status().isForbidden());

        when(checkout.status(tenant, user, false, order))
                .thenReturn(new QrCheckout.QrStatus(order, "AWAITING_PAYMENT", payment, "PENDING", null, null));
        mvc.perform(get("/api/orders/{id}/payment-status", order).header("Authorization", "Bearer " + reader))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        when(checkout.cancel(tenant, user, order, true))
                .thenReturn(new QrCheckout.QrStatus(order, "AWAITING_PAYMENT", payment, "EXPIRED", null, null));
        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", order)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create", "sales.order.cancel"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        when(checkout.cancel(tenant, user, order, false))
                .thenReturn(new QrCheckout.QrStatus(order, "AWAITING_PAYMENT", payment, "EXPIRED", null, null));
        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", order)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        verify(checkout).status(eq(tenant), eq(user), anyBoolean(), eq(order));
    }

    @Test
    void paymentResultNeedsTheSharedSecretAndTenant() throws Exception {
        String body = "{\"paymentId\":\"%s\",\"status\":\"SUCCEEDED\",\"paidAt\":null}".formatted(payment);
        mvc.perform(post("/internal/orders/{id}/payment-result", order).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/orders/{id}/payment-result", order).contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", "wrong").header("X-Tenant-Id", tenant.toString()).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/orders/{id}/payment-result", order).contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + token(List.of("sales.order.create"))).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/orders/{id}/payment-result", order).contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", INTERNAL).content(body)).andExpect(status().isForbidden());
        verifyNoInteractions(checkout);

        when(checkout.apply(eq(tenant), eq(order), eq(payment), eq("SUCCEEDED"), any())).thenReturn("COMPLETED");
        mvc.perform(post("/internal/orders/{id}/payment-result", order).contentType(MediaType.APPLICATION_JSON)
                        .header("X-Internal-Token", INTERNAL).header("X-Tenant-Id", tenant.toString())
                        .header("X-Source-Service", "payment-service").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("COMPLETED"));
    }

    @Test
    void openApiListsQrEndpointsButNotTheInternalCallback() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/orders/{orderId}/payments/qr'].post").exists())
                .andExpect(jsonPath("$.paths['/api/orders/{orderId}/payment-status'].get").exists())
                .andExpect(jsonPath("$.paths['/api/orders/{orderId}/payments/qr/cancel'].post").exists())
                .andExpect(jsonPath("$.paths['/internal/orders/{orderId}/payment-result']").doesNotExist());
    }

    private String token(List<String> permissions) {
        return Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", user.toString()).claim("tenant_id", tenant.toString())
                .claim("role", "CASHIER").claim("permissions", permissions).claim("sid", UUID.randomUUID().toString())
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }
}
