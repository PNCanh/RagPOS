package com.ragpos.payment_service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.command.Refunds;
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

/** /internal/refunds sits behind the shared-secret filter and reads the tenant from X-Tenant-Id. */
@SpringBootTest(properties = {
        "PAYMENT_INTERNAL_TOKEN=test-only-payment-internal-token-123456",
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"
})
class RefundWebTests {

    @MockitoBean JdbcClient jdbcClient;
    @MockitoBean QrPayments.Store qrStore;
    @MockitoBean QrPayments.OrderNotifier notifier;
    @MockitoBean Refunds.Store store;
    @Autowired WebApplicationContext context;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(ragposAuthenticationFilter.getFilter()).build();
    }

    @Test
    void refundPathsRequireTheInternalSecret() throws Exception {
        mvc.perform(get("/internal/refunds/succeeded")).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/refunds").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header("X-Internal-Token", "wrong").header("X-Tenant-Id", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(store);
    }

    @Test
    void feedRejectsNonReportCallers() throws Exception {
        mvc.perform(get("/internal/refunds/succeeded").header("X-Internal-Token", "payment-test-internal-secret")
                        .header("X-Source-Service", "inventory-service")).andExpect(status().isForbidden());
        mvc.perform(get("/internal/refunds/succeeded").header("X-Internal-Token", "payment-test-internal-secret"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(store);
    }

    @Test
    void feedAnswersWithoutTenantAndCreateNeedsOne() throws Exception {
        when(store.succeededSince(any(), anyInt(), anyInt())).thenReturn(new Refunds.Page(List.of(), 2, 5));
        mvc.perform(get("/internal/refunds/succeeded").param("since", "2026-01-01T00:00:00Z").param("page", "2")
                        .header("X-Internal-Token", "payment-test-internal-secret").header("X-Source-Service", "report-service"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.totalPages").value(5)).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post("/internal/refunds").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header("X-Internal-Token", "payment-test-internal-secret").header("Idempotency-Key", "k"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("TENANT_REQUIRED"));
        mvc.perform(post("/internal/refunds").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header("X-Internal-Token", "payment-test-internal-secret")
                        .header("X-Tenant-Id", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
    }
}
