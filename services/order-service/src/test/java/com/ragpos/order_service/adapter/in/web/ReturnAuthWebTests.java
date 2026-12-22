package com.ragpos.order_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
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
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.query.ReturnView;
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

/** /api/returns and /internal/returns behind the real ragpos-common filter and permissions, no database. */
@SpringBootTest(properties = {
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
class ReturnAuthWebTests {

    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";

    @MockitoBean JdbcClient jdbcClient;
    @MockitoBean ManageReturns.Store store;
    @Autowired WebApplicationContext context;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;

    private final UUID tenant = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID returnId = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(ragposAuthenticationFilter.getFilter()).build();
    }

    @Test
    void createNeedsJwtReturnPermissionAndIdempotencyKey() throws Exception {
        String body = "{\"orderId\":\"%s\",\"reason\":\"broken\",\"lines\":[{\"orderItemId\":\"%s\",\"quantity\":1}]}"
                .formatted(UUID.randomUUID(), UUID.randomUUID());
        mvc.perform(post("/api/returns").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/returns").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.create")))
                        .header("Idempotency-Key", "k1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
        mvc.perform(post("/api/returns").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + token(List.of("sales.return.create"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
        verifyNoInteractions(store);

        when(store.create(any())).thenReturn(view("REQUESTED"));
        mvc.perform(post("/api/returns").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("Authorization", "Bearer " + token(List.of("sales.return.create")))
                        .header("Idempotency-Key", "k1"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.returnId").value(returnId.toString()))
                .andExpect(jsonPath("$.refundErrorCode").doesNotExist());
    }

    @Test
    void approveRejectAndRetryNeedTheApprovePermission() throws Exception {
        String creator = token(List.of("sales.return.create"));
        mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + creator))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/returns/{id}/reject", returnId).header("Authorization", "Bearer " + creator)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/returns/{id}/refund/retry", returnId).header("Authorization", "Bearer " + creator))
                .andExpect(status().isForbidden());
        verifyNoInteractions(store);

        String approver = token(List.of("sales.return.approve"));
        when(store.approve(eq(tenant), eq(user), eq(returnId), any(), any())).thenReturn(view("PROCESSING"));
        mvc.perform(post("/api/returns/{id}/approve", returnId).header("Authorization", "Bearer " + approver))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSING"));
        mvc.perform(post("/api/returns/{id}/reject", returnId).header("Authorization", "Bearer " + approver)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("REJECT_REASON_REQUIRED"));
    }

    @Test
    void readsAcceptAnyReturnPermission() throws Exception {
        when(store.find(tenant, returnId)).thenReturn(Optional.of(view("APPROVED")));
        mvc.perform(get("/api/returns/{id}", returnId)
                        .header("Authorization", "Bearer " + token(List.of("sales.order.read.all"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/returns/{id}", returnId)
                        .header("Authorization", "Bearer " + token(List.of("inventory.return.receive"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        when(store.find(tenant, returnId)).thenReturn(Optional.empty());
        mvc.perform(get("/api/returns/{id}", returnId)
                        .header("Authorization", "Bearer " + token(List.of("sales.return.approve"))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("RETURN_NOT_FOUND"));
        when(store.list(tenant, null, null, 0, 20)).thenReturn(new ReturnView.Page(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/returns").header("Authorization", "Bearer " + token(List.of("sales.return.create"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void internalPathsNeedTheSharedSecretAndTenant() throws Exception {
        mvc.perform(get("/internal/returns/{id}", returnId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/returns/{id}", returnId).header("X-Internal-Token", "wrong")
                .header("X-Tenant-Id", tenant.toString())).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/returns/{id}", returnId).header("X-Internal-Token", INTERNAL))
                .andExpect(status().isForbidden());
        mvc.perform(get("/internal/returns/{id}", returnId)
                        .header("Authorization", "Bearer " + token(List.of("sales.return.approve"))))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(store);

        when(store.find(tenant, returnId)).thenReturn(Optional.of(view("APPROVED")));
        mvc.perform(get("/internal/returns/{id}", returnId).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));

        UUID item = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        when(store.stockReceived(eq(tenant), eq(returnId), any(), eq(operation), eq("inventory-service")))
                .thenReturn(view("APPROVED"));
        mvc.perform(post("/internal/returns/{id}/stock-received", returnId).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()).header("X-Source-Service", "inventory-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lines\":[{\"returnItemId\":\"%s\",\"receivedQuantity\":2}],\"stockOperationId\":\"%s\"}"
                                .formatted(item, operation)))
                .andExpect(status().isOk());
        verify(store).stockReceived(tenant, returnId, List.of(new ManageReturns.Received(item, new BigDecimal("2"))),
                operation, "inventory-service");
        mvc.perform(post("/internal/returns/{id}/refund-result", returnId).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refundId\":\"%s\",\"status\":\"MAYBE\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_REFUND_RESULT"));
    }

    private ReturnView view(String status) {
        return new ReturnView(returnId, UUID.randomUUID(), "ORD-1", status, "broken", BigDecimal.TEN, "VND", null, null,
                "NONE", "PENDING", null, user, null, null, null, Instant.now(), Instant.now(), List.of(), List.of(), null, "CASH");
    }

    private String token(List<String> permissions) {
        return Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", user.toString()).claim("tenant_id", tenant.toString())
                .claim("role", "CASHIER").claim("permissions", permissions).claim("sid", UUID.randomUUID().toString())
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }
}
