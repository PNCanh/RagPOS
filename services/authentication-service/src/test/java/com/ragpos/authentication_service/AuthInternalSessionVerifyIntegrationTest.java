package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthInternalSessionVerifyIntegrationTest {

    private static final String INTERNAL_SECRET = "test-internal-secret";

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
    void rejectsMissingOrWrongInternalSecretWith401() throws Exception {
        Map<String, Object> payload = Map.of(
                "sessionId", UUID.randomUUID().toString(),
                "userId", UUID.randomUUID().toString(),
                "userAuthVersion", 0
        );

        mockMvc.perform(post("/internal/auth/verify-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_SECRET"));

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", "wrong-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_SECRET"));

        // Missing X-Internal-Secret must return 401 even when body is empty {} or malformed JSON {.
        mockMvc.perform(post("/internal/auth/verify-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_SECRET"));

        mockMvc.perform(post("/internal/auth/verify-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_SECRET"));
    }

    @Test
    void hasOtherApproverCountsOnlyOtherActiveOwnersOfTheSameTenant() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318300001", "Cửa hàng A");
        TenantEntity tenantB = createActiveTenant("0318300002", "Cửa hàng B");
        UserEntity ownerA1 = createUser(tenantA.getTenantId(), RoleCode.OWNER, "owner-a1@ragpos.vn", "0904000001", "Owner@123");
        UserEntity ownerA2 = createUser(tenantA.getTenantId(), RoleCode.OWNER, "owner-a2@ragpos.vn", "0904000002", "Owner@123");
        createUser(tenantA.getTenantId(), RoleCode.MANAGER, "manager-a@ragpos.vn", "0904000003", "Staff@123");
        UserEntity ownerB = createUser(tenantB.getTenantId(), RoleCode.OWNER, "owner-b@ragpos.vn", "0904000004", "Owner@123");
        String path = "/internal/auth/tenants/{tenantId}/has-other-approver";

        mockMvc.perform(get(path, tenantA.getTenantId())
                        .param("permission", "inventory.adjust.approve")
                        .param("excludeUserId", ownerA1.getUserId().toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_SECRET"));

        mockMvc.perform(get(path, tenantA.getTenantId())
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .param("permission", "inventory.adjust.approve")
                        .param("excludeUserId", ownerA1.getUserId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasOtherApprover").value(true));

        ownerA2.setStatus(UserStatus.LOCKED);
        userRepository.save(ownerA2);
        // The manager does not count: only an OWNER may approve an adjustment.
        mockMvc.perform(get(path, tenantA.getTenantId())
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .param("permission", "inventory.adjust.approve")
                        .param("excludeUserId", ownerA1.getUserId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasOtherApprover").value(false));

        mockMvc.perform(get(path, tenantB.getTenantId())
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .param("permission", "inventory.adjust.approve")
                        .param("excludeUserId", ownerB.getUserId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasOtherApprover").value(false));
    }

    @Test
    void rejectsMissingUserAuthVersionWith400ValidationError() throws Exception {
        Map<String, Object> missingAuthVersionPayload = Map.of(
                "sessionId", UUID.randomUUID().toString(),
                "userId", UUID.randomUUID().toString()
        );

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingAuthVersionPayload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.userAuthVersion").value("userAuthVersion is required."));
    }

    @Test
    void verifiesActiveSessionAndDetectsImmediateLockOrTenantLock() throws Exception {
        TenantEntity tenant = createActiveTenant("0388880001", "Ho Internal");
        UserEntity owner = createUser(tenant.getTenantId(), RoleCode.OWNER, "owner.int@ragpos.test", "0922000001", "Owner@123456");
        UserEntity staff = createUser(tenant.getTenantId(), RoleCode.SALES_STAFF, "staff.int@ragpos.test", "0922000002", "Staff@123456");

        Cookie[] ownerCookies = login("owner.int@ragpos.test", "Owner@123456");
        login("staff.int@ragpos.test", "Staff@123456");

        AuthSessionEntity staffSession = authSessionRepository.findAll().stream()
                .filter(s -> s.getUserId().equals(staff.getUserId()))
                .findFirst()
                .orElseThrow();

        Map<String, Object> verifyStaffPayload = Map.of(
                "sessionId", staffSession.getSessionId().toString(),
                "userId", staff.getUserId().toString(),
                "tenantId", tenant.getTenantId().toString(),
                "userAuthVersion", staffSession.getUserAuthVersion(),
                "tenantAuthVersion", staffSession.getTenantAuthVersion()
        );

        // Active session returns valid=true with live permissions and flags.
        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyStaffPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.roleCode").value("SALES_STAFF"))
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.hasItem("sales.order.create")))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.mustSetupPin").value(false));

        // Locking staff immediately causes verify-session to return valid=false.
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", staff.getUserId()).cookie(ownerCookies))
                .andExpect(status().isOk());

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyStaffPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.reason").value("SESSION_REVOKED"));

        // SYSTEM_ADMIN session (tenantId=null, tenantAuthVersion=null) verifies validly with system permissions only.
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");
        UserEntity admin = userRepository.findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode.SYSTEM_ADMIN).orElseThrow();
        AuthSessionEntity adminSession = authSessionRepository.findAll().stream()
                .filter(s -> s.getUserId().equals(admin.getUserId()))
                .findFirst()
                .orElseThrow();

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sessionId", adminSession.getSessionId().toString(),
                                "userId", admin.getUserId().toString(),
                                "userAuthVersion", adminSession.getUserAuthVersion()
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.roleCode").value("SYSTEM_ADMIN"))
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.hasItem("tenant.manage")))
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("sales.order.create"))));

        // Locking tenant by SYSTEM_ADMIN immediately causes active user session in that tenant to return valid=false.
        AuthSessionEntity ownerSession = authSessionRepository.findAll().stream()
                .filter(s -> s.getUserId().equals(owner.getUserId()))
                .findFirst()
                .orElseThrow();

        Map<String, Object> verifyOwnerPayload = Map.of(
                "sessionId", ownerSession.getSessionId().toString(),
                "userId", owner.getUserId().toString(),
                "tenantId", tenant.getTenantId().toString(),
                "userAuthVersion", ownerSession.getUserAuthVersion(),
                "tenantAuthVersion", ownerSession.getTenantAuthVersion()
        );

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyOwnerPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.roleCode").value("OWNER"));

        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/lock", tenant.getTenantId()).cookie(adminCookies))
                .andExpect(status().isOk());

        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyOwnerPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.reason").value("SESSION_REVOKED"));
    }

    private TenantEntity createActiveTenant(String taxCode, String name) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(name);
        tenant.setTaxCode(taxCode);
        tenant.setPhone("0909777666");
        tenant.setAddress("789 Hai Ba Trung");
        tenant.setStatus(TenantStatus.ACTIVE);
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
