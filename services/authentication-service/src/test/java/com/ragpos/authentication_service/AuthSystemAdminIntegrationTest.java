package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RecoveryChallengeRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthSystemAdminIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserPermissionRepository userPermissionRepository;

    @Autowired
    private PasswordHistoryRepository passwordHistoryRepository;

    @Autowired
    private RecoveryChallengeRepository recoveryChallengeRepository;

    @Autowired
    private AuthSessionRepository authSessionRepository;

    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;

    @Autowired
    private SecretHasher secretHasher;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        cleanupTenantData();
    }

    @Test
    void systemAdminCanApproveUpdateLockAndUnlockTenantAndRevokesAllTenantSessionsImmediately() throws Exception {
        TenantEntity tenant = createTenant("0399990001", "Ho Kinh Doanh Cho Duyet", TenantStatus.PENDING);
        createUser(tenant.getTenantId(), RoleCode.OWNER, "pending.owner@ragpos.test", "0911000001", "Owner@123456");

        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");

        // Filter PENDING tenants.
        mockMvc.perform(get("/api/auth/admin/tenants").param("status", "PENDING").cookie(adminCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tenantId").value(tenant.getTenantId().toString()));

        // Approve PENDING -> ACTIVE.
        Instant nextYear = Instant.now().plus(365, ChronoUnit.DAYS);
        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/approve", tenant.getTenantId())
                        .cookie(adminCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("serviceExpiresAt", nextYear.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // Owner can now log in.
        Cookie[] ownerCookies = login("pending.owner@ragpos.test", "Owner@123456");
        mockMvc.perform(get("/api/auth/me").cookie(ownerCookies))
                .andExpect(status().isOk());

        // Non-admin OWNER cannot access admin endpoints.
        mockMvc.perform(get("/api/auth/admin/tenants").cookie(ownerCookies))
                .andExpect(status().isForbidden());

        // Patch tenant metadata.
        mockMvc.perform(patch("/api/auth/admin/tenants/{tenantId}", tenant.getTenantId())
                        .cookie(adminCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("businessName", "Ho Kinh Doanh Da Cap Nhat"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessName").value("Ho Kinh Doanh Da Cap Nhat"));

        // Lock tenant -> bumps tenant.auth_version and revokes all active tenant sessions immediately.
        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/lock", tenant.getTenantId()).cookie(adminCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOCKED"))
                .andExpect(jsonPath("$.authVersion").value(1));

        mockMvc.perform(get("/api/auth/me").cookie(ownerCookies))
                .andExpect(status().isUnauthorized());

        // Unlock tenant -> ACTIVE again and owner can log in again.
        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/unlock", tenant.getTenantId()).cookie(adminCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        login("pending.owner@ragpos.test", "Owner@123456");
    }

    @Test
    void approvingTenantWithoutActiveOwnerIsRejectedMatchingActivationGuard() throws Exception {
        TenantEntity tenant = createTenant("0399990002", "Ho Khong Co Owner", TenantStatus.PENDING);
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");

        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/approve", tenant.getTenantId()).cookie(adminCookies))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_OWNER_REQUIRED"));
    }

    @Test
    void systemAdminCanReadAndUpdateSecurityPoliciesWithValidation() throws Exception {
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");

        mockMvc.perform(get("/api/auth/admin/security-policies").cookie(adminCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effective.maxFailedAttempts").value(5))
                .andExpect(jsonPath("$.entries.length()").value(10));

        try {
            mockMvc.perform(put("/api/auth/admin/security-policies")
                            .cookie(adminCookies)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "policies", Map.of(
                                            "auth.max_failed_attempts", 7,
                                            "auth.password_min_length", 10
                                    )
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.effective.maxFailedAttempts").value(7))
                    .andExpect(jsonPath("$.effective.passwordMinLength").value(10));
        } finally {
            // Restore defaults so other tests are unaffected.
            mockMvc.perform(put("/api/auth/admin/security-policies")
                            .cookie(adminCookies)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "policies", Map.of(
                                            "auth.max_failed_attempts", 5,
                                            "auth.password_min_length", 8
                                    )
                            ))))
                    .andExpect(status().isOk());
        }

        // Invalid policy type is rejected with 400.
        mockMvc.perform(put("/api/auth/admin/security-policies")
                        .cookie(adminCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "policies", Map.of("auth.max_failed_attempts", "not-a-number")
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_POLICY_VALUE"));
    }

    @Test
    void systemAdminCanFilterAuditLogsByTenantActionAndTimeRange() throws Exception {
        TenantEntity tenant = createTenant("0399990003", "Ho Audit", TenantStatus.PENDING);
        createUser(tenant.getTenantId(), RoleCode.OWNER, "audit.owner@ragpos.test", "0911000003", "Owner@123456");

        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");
        Instant beforeApprove = Instant.now().minusSeconds(5);

        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/approve", tenant.getTenantId()).cookie(adminCookies))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/admin/audit-logs")
                        .cookie(adminCookies)
                        .param("tenantId", tenant.getTenantId().toString())
                        .param("action", "TENANT_APPROVE")
                        .param("result", "SUCCEEDED")
                        .param("from", beforeApprove.toString())
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].action").value("TENANT_APPROVE"))
                .andExpect(jsonPath("$.items[0].tenantId").value(tenant.getTenantId().toString()));
    }

    @Test
    void nonSystemAdminCannotAccessSecurityPoliciesOrAuditLogs() throws Exception {
        TenantEntity tenant = createTenant("0399990004", "Ho Non Admin", TenantStatus.ACTIVE);
        createUser(tenant.getTenantId(), RoleCode.OWNER, "nonadmin.owner@ragpos.test", "0911000004", "Owner@123456");

        Cookie[] ownerCookies = login("nonadmin.owner@ragpos.test", "Owner@123456");

        mockMvc.perform(get("/api/auth/admin/security-policies").cookie(ownerCookies))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/auth/admin/audit-logs").cookie(ownerCookies))
                .andExpect(status().isForbidden());
    }

    @Test
    void systemAdminWithMustChangePasswordIsBlockedFromAdminEndpoints() throws Exception {
        UserEntity admin = userRepository.findByEmailNormalized("admin@ragpos.test").orElseThrow();
        admin.setMustChangePassword(true);
        userRepository.save(admin);
        try {
            Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");
            mockMvc.perform(get("/api/auth/admin/tenants").cookie(adminCookies))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        } finally {
            admin.setMustChangePassword(false);
            userRepository.save(admin);
        }
    }

    private TenantEntity createTenant(String taxCode, String name, TenantStatus status) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(name);
        tenant.setTaxCode(taxCode);
        tenant.setPhone("0909888777");
        tenant.setAddress("456 Nguyen Hue");
        tenant.setStatus(status);
        return tenantRepository.save(tenant);
    }

    private UserEntity createUser(UUID tenantId, RoleCode roleCode, String email, String phone, String rawPassword) {
        String hash = secretHasher.hash(rawPassword);
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setRoleCode(roleCode);
        user.setFullName(roleCode.name() + " User");
        user.setEmailNormalized(email);
        user.setPhoneNormalized(phone);
        user.setPasswordHash(hash);
        user.setStatus(UserStatus.ACTIVE);
        UserEntity saved = userRepository.save(user);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(tenantId);
        history.setUserId(saved.getUserId());
        history.setPasswordHash(hash);
        passwordHistoryRepository.save(history);
        return saved;
    }

    private Cookie[] login(String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", identifier,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        List<Cookie> cookies = result.getResponse().getHeaders("Set-Cookie").stream()
                .map(header -> {
                    String pair = header.split(";", 2)[0];
                    String[] parts = pair.split("=", 2);
                    return new Cookie(parts[0], parts.length > 1 ? parts[1] : "");
                })
                .filter(cookie -> AuthCookieService.ACCESS_TOKEN_COOKIE.equals(cookie.getName())
                        || AuthCookieService.REFRESH_TOKEN_COOKIE.equals(cookie.getName()))
                .toList();
        return cookies.toArray(Cookie[]::new);
    }

    private void cleanupTenantData() {
        authAuditLogRepository.deleteAll();
        authSessionRepository.deleteAll();
        recoveryChallengeRepository.deleteAll();
        userPermissionRepository.deleteAll();
        List<UserEntity> nonAdminUsers = userRepository.findAll().stream()
                .filter(u -> u.getRoleCode() != RoleCode.SYSTEM_ADMIN)
                .toList();
        List<UUID> nonAdminIds = nonAdminUsers.stream().map(UserEntity::getUserId).toList();
        passwordHistoryRepository.findAll().stream()
                .filter(h -> nonAdminIds.contains(h.getUserId()))
                .forEach(passwordHistoryRepository::delete);
        userRepository.deleteAll(nonAdminUsers);
        tenantRepository.deleteAll();
    }
}
