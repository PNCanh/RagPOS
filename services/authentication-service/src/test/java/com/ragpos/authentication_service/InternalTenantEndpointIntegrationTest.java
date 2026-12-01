package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerCommand;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerResult;
import com.ragpos.authentication_service.domain.model.RoleCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Covers the service-to-service tenant lookup and the tenant block on /api/auth/me.
 */
@SpringBootTest
@ActiveProfiles("test")
class InternalTenantEndpointIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;
    @Autowired
    private TenantRepository tenantRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordHistoryRepository passwordHistoryRepository;
    @Autowired
    private AuthSessionRepository authSessionRepository;
    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;
    @Autowired
    private RegisterOwnerUseCase registerOwnerUseCase;
    @Autowired
    private tools.jackson.databind.ObjectMapper objectMapper;

    private MockMvc mockMvc;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
        authAuditLogRepository.deleteAll();
        authSessionRepository.deleteAll();
        passwordHistoryRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getRoleCode() != RoleCode.SYSTEM_ADMIN)
                .forEach(userRepository::delete);
        tenantRepository.deleteAll();

        RegisterOwnerResult registered = registerOwnerUseCase.registerOwner(new RegisterOwnerCommand(
                "Tạp hóa Hoa Mai", "Nguyễn Thị Hoa", "0901234567", "owner.hoa@example.com",
                "0312345678", "12 Lê Lợi, Quận 1", "Owner@123", "Owner@123"));
        tenantId = registered.tenantId();
    }

    @Test
    void internalTenantLookupRequiresSharedSecret() throws Exception {
        mockMvc.perform(get("/api/auth/internal/tenants/{id}", tenantId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/internal/tenants/{id}", tenantId)
                        .header("X-Internal-Token", "wrong-secret"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/internal/tenants/{id}", tenantId)
                        .header("X-Internal-Token", "test-internal-secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.businessName").value("Tạp hóa Hoa Mai"))
                .andExpect(jsonPath("$.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.currency").value("VND"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        mockMvc.perform(get("/api/auth/internal/tenants/{id}", UUID.randomUUID())
                        .header("X-Internal-Token", "test-internal-secret"))
                .andExpect(status().isNotFound());
    }

    @Test
    void loginResponseCarriesTenantProfile() throws Exception {
        var tenant = tenantRepository.findById(tenantId).orElseThrow();
        tenant.setStatus(com.ragpos.authentication_service.domain.model.TenantStatus.ACTIVE);
        tenantRepository.save(tenant);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner.hoa@example.com",
                                "password", "Owner@123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.tenant.tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.user.tenant.taxCode").value("0312345678"))
                .andExpect(jsonPath("$.user.tenant.address").value("12 Lê Lợi, Quận 1"))
                .andExpect(jsonPath("$.user.tenant.status").value("ACTIVE"));
    }
}
