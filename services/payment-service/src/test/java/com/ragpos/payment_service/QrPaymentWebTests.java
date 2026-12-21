package com.ragpos.payment_service;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.payment_service.application.command.QrPayments;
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

/** HTTP-level checks of the QR paths without a database or QR provider: filter scope, QR unavailable, no mock. */
@SpringBootTest(properties = {
        "PAYMENT_INTERNAL_TOKEN=test-only-payment-internal-token-123456",
        "ragpos.payment.webhook-secret=web-test-webhook-secret",
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"
})
class QrPaymentWebTests {

    private static final String JWT_SECRET = "payment-test-jwt-secret-0123456789abcdef";

    @MockitoBean JdbcClient jdbcClient;
    @MockitoBean QrPayments.Store store;
    @MockitoBean QrPayments.OrderNotifier notifier;
    @Autowired WebApplicationContext context;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(ragposAuthenticationFilter.getFilter()).build();
    }

    @Test
    void webhookIsPublicButNoProviderIsConfigured() throws Exception {
        mvc.perform(post("/api/payments/webhooks/MOCK_VIETQR").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "00ff")
                        .content("{\"eventId\":\"e\",\"transactionId\":\"MQR-x\",\"status\":\"SUCCEEDED\",\"amount\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("UNKNOWN_PROVIDER"));
        verifyNoInteractions(store, notifier, jdbcClient);
    }

    @Test
    void newInternalPathRequiresSharedSecret() throws Exception {
        mvc.perform(post("/internal/qr-payments").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/qr-payments/" + UUID.randomUUID()).header("X-Internal-Token", "wrong"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(store);
    }

    @Test
    void legacyCashPathKeepsBearerTokenAndIsOutsideTheFilter() throws Exception {
        mvc.perform(post("/internal/payments/close-unpaid")
                        .header("Authorization", "Bearer test-only-payment-internal-token-123456")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void publicApiRequiresJwtAndPermission() throws Exception {
        mvc.perform(get("/api/payments/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/payments/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + token(List.of("report.view"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(store);
    }

    @Test
    void mockConfirmEndpointIsGone() throws Exception {
        mvc.perform(post("/api/payments/" + UUID.randomUUID() + "/mock/confirm")
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create"))))
                .andExpect(status().isNotFound());
        verifyNoInteractions(store);
    }

    @Test
    void createQrIsUnavailableWithoutAProvider() throws Exception {
        mvc.perform(post("/internal/qr-payments").header("X-Internal-Token", "payment-test-internal-secret")
                        .header("X-Tenant-Id", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"%s\",\"reservationId\":\"%s\",\"amount\":1,\"currency\":\"VND\",\"actorId\":\"%s\"}"
                                .formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("QR_INTEGRATION_UNAVAILABLE"));
        verifyNoInteractions(store);
    }

    @Test
    void createRequiresIdempotencyKey() throws Exception {
        mvc.perform(post("/internal/qr-payments").header("X-Internal-Token", "payment-test-internal-secret")
                        .header("X-Tenant-Id", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"%s\",\"reservationId\":\"%s\",\"amount\":1,\"currency\":\"VND\",\"actorId\":\"%s\"}"
                                .formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
        verifyNoInteractions(store);
    }

    private static String token(List<String> permissions) {
        return Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", UUID.randomUUID().toString()).claim("tenant_id", UUID.randomUUID().toString())
                .claim("role", "CASHIER").claim("permissions", permissions).claim("sid", UUID.randomUUID().toString())
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }
}
