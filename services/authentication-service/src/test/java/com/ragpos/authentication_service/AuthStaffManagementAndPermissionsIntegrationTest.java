package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionId;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RecoveryChallengeRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.PermissionEffect;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthStaffManagementAndPermissionsIntegrationTest {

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
    void ownerCanListCreateUpdateLockAndDisableStaffWithImmediateSessionRevocation() throws Exception {
        TenantEntity tenant = createActiveTenant("0312345678", "Cua Hang A");
        UserEntity owner = createUser(tenant.getTenantId(), RoleCode.OWNER, "owner.a@ragpos.test", "0901000001", "Owner@123456");
        Cookie[] ownerCookies = login("owner.a@ragpos.test", "Owner@123456");

        MvcResult createResult = mockMvc.perform(post("/api/auth/staff")
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Nhan Vien Ban Hang",
                                "email", "sales.a@ragpos.test",
                                "phone", "0901000002",
                                "roleCode", "SALES_STAFF",
                                "temporaryPassword", "Staff@123456"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roleCode").value("SALES_STAFF"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.mustSetupPin").value(true))
                .andReturn();

        UUID staffId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString()).get("userId").asText());

        mockMvc.perform(get("/api/auth/staff").cookie(ownerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        Cookie[] staffCookies = login("sales.a@ragpos.test", "Staff@123456");
        mockMvc.perform(get("/api/auth/me").cookie(staffCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(staffId.toString()));

        mockMvc.perform(patch("/api/auth/staff/{userId}", staffId)
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Nhan Vien Kho Moi",
                                "roleCode", "WAREHOUSE_STAFF"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Nhan Vien Kho Moi"))
                .andExpect(jsonPath("$.roleCode").value("WAREHOUSE_STAFF"));

        // Role change bumped auth_version and revoked previous session immediately.
        mockMvc.perform(get("/api/auth/me").cookie(staffCookies))
                .andExpect(status().isUnauthorized());

        // Re-login after role change, then lock -> immediate 401 on active session.
        Cookie[] refreshedStaffCookies = login("sales.a@ragpos.test", "Staff@123456");
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", staffId).cookie(ownerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOCKED"));

        mockMvc.perform(get("/api/auth/me").cookie(refreshedStaffCookies))
                .andExpect(status().isUnauthorized());

        // Disable transitions to DISABLED without deleting user row.
        mockMvc.perform(post("/api/auth/staff/{userId}/disable", staffId).cookie(ownerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));

        assertThat(userRepository.findById(staffId)).isPresent();
        assertThat(userRepository.findById(staffId).orElseThrow().getStatus()).isEqualTo(UserStatus.DISABLED);

        // Disabled staff cannot be updated or have permissions replaced.
        mockMvc.perform(patch("/api/auth/staff/{userId}", staffId)
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("fullName", "Disabled Staff Rename"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_DISABLED"));

        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", staffId)
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_DISABLED"));
    }

    @Test
    void managerHierarchyAndCrossTenantIsolationAreEnforcedAndSystemAdminIsBlocked() throws Exception {
        TenantEntity tenantA = createActiveTenant("0312345671", "Cua Hang A");
        TenantEntity tenantB = createActiveTenant("0312345672", "Cua Hang B");
        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "owner.a2@ragpos.test", "0902000001", "Owner@123456");
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "mgr.a2@ragpos.test", "0902000002", "Manager@123456");
        UserEntity managerA2 = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "mgr2.a2@ragpos.test", "0902000003", "Manager@123456");
        UserEntity staffB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "staff.b2@ragpos.test", "0902000004", "Staff@123456");

        grantPermission(tenantA.getTenantId(), managerA.getUserId(), ownerA.getUserId(), "staff.create", PermissionEffect.ALLOW);
        grantPermission(tenantA.getTenantId(), managerA.getUserId(), ownerA.getUserId(), "staff.update", PermissionEffect.ALLOW);
        grantPermission(tenantA.getTenantId(), managerA.getUserId(), ownerA.getUserId(), "staff.lock", PermissionEffect.ALLOW);

        Cookie[] managerCookies = login("mgr.a2@ragpos.test", "Manager@123456");

        // Manager cannot create another MANAGER or OWNER.
        mockMvc.perform(post("/api/auth/staff")
                        .cookie(managerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Unauthorized Manager",
                                "email", "mgr3.a2@ragpos.test",
                                "roleCode", "MANAGER",
                                "temporaryPassword", "Manager@123456"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Manager cannot lock peer MANAGER or OWNER.
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", managerA2.getUserId()).cookie(managerCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        mockMvc.perform(post("/api/auth/staff/{userId}/lock", ownerA.getUserId()).cookie(managerCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Cross-tenant staff cannot be modified by tenant A owner.
        Cookie[] ownerACookies = login("owner.a2@ragpos.test", "Owner@123456");
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", staffB.getUserId()).cookie(ownerACookies))
                .andExpect(status().isNotFound());

        // SYSTEM_ADMIN cannot call tenant staff management endpoints.
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");
        mockMvc.perform(get("/api/auth/staff").cookie(adminCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_CONTEXT_REQUIRED"));
    }

    @Test
    void ownerCanManageAllowAndDenyOverridesWithImmediateEffectAndCannotGrantSystemPermissions() throws Exception {
        TenantEntity tenant = createActiveTenant("0312345679", "Cua Hang Perm");
        createUser(tenant.getTenantId(), RoleCode.OWNER, "owner.perm@ragpos.test", "0903000001", "Owner@123456");
        UserEntity manager = createUser(tenant.getTenantId(), RoleCode.MANAGER, "mgr.perm@ragpos.test", "0903000002", "Manager@123456");

        Cookie[] ownerCookies = login("owner.perm@ragpos.test", "Owner@123456");
        Cookie[] managerCookies = login("mgr.perm@ragpos.test", "Manager@123456");

        // Grant report.view (ALLOW) and revoke sales.return.create (DENY — overrides MANAGER role default).
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", manager.getUserId())
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "overrides", List.of(
                                        Map.of("permissionCode", "report.view", "effect", "ALLOW"),
                                        Map.of("permissionCode", "sales.return.create", "effect", "DENY")
                                )
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectivePermissions", hasItem("report.view")))
                .andExpect(jsonPath("$.effectivePermissions", not(hasItem("sales.return.create"))))
                .andExpect(jsonPath("$.overrides.length()").value(2));

        // Previous session was invalidated immediately via auth_version bump + session revoke.
        mockMvc.perform(get("/api/auth/me").cookie(managerCookies))
                .andExpect(status().isUnauthorized());

        // Re-login sees updated effective permissions immediately.
        Cookie[] newManagerCookies = login("mgr.perm@ragpos.test", "Manager@123456");
        mockMvc.perform(get("/api/auth/me").cookie(newManagerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", hasItem("report.view")))
                .andExpect(jsonPath("$.permissions", not(hasItem("sales.return.create"))));

        // GET endpoint returns role defaults, explicit overrides, and effective permissions.
        mockMvc.perform(get("/api/auth/staff/{userId}/permissions", manager.getUserId()).cookie(ownerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rolePermissions", hasItem("sales.return.create")))
                .andExpect(jsonPath("$.effectivePermissions", not(hasItem("sales.return.create"))));

        // System-scoped permission (tenant.manage) cannot be granted inside a tenant.
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", manager.getUserId())
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "overrides", List.of(
                                        Map.of("permissionCode", "tenant.manage", "effect", "ALLOW")
                                )
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TENANT_PERMISSION"));
    }

    @Test
    void permissionOverridesEnforceValidationDenyPrecedenceHierarchySelfCheckIsolationAndAuditLogs() throws Exception {
        TenantEntity tenantA = createActiveTenant("0312345680", "Cua Hang Perm Edge A");
        TenantEntity tenantB = createActiveTenant("0312345681", "Cua Hang Perm Edge B");
        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "owner.edge@ragpos.test", "0904000001", "Owner@123456");
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "mgr1.edge@ragpos.test", "0904000002", "Manager@123456");
        UserEntity managerA2 = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "mgr2.edge@ragpos.test", "0904000003", "Manager@123456");
        UserEntity staffB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "staff.edgeb@ragpos.test", "0904000004", "Staff@123456");

        grantPermission(tenantA.getTenantId(), managerA.getUserId(), ownerA.getUserId(), "staff.permission.manage", PermissionEffect.ALLOW);

        Cookie[] ownerACookies = login("owner.edge@ragpos.test", "Owner@123456");
        Cookie[] managerACookies = login("mgr1.edge@ragpos.test", "Manager@123456");

        // Null element inside overrides list returns 400 VALIDATION_ERROR (never 500 NPE).
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA2.getUserId())
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"overrides\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Duplicate permission codes with ALLOW + DENY resolve to DENY (DENY takes precedence).
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA2.getUserId())
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "overrides", List.of(
                                        Map.of("permissionCode", "report.view", "effect", "ALLOW"),
                                        Map.of("permissionCode", "report.view", "effect", "DENY")
                                )
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overrides.length()").value(1))
                .andExpect(jsonPath("$.overrides[0].permissionCode").value("report.view"))
                .andExpect(jsonPath("$.overrides[0].effect").value("DENY"))
                .andExpect(jsonPath("$.effectivePermissions", not(hasItem("report.view"))));

        // Caller cannot modify their own permission overrides.
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA.getUserId())
                        .cookie(managerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SELF_OPERATION_NOT_ALLOWED"));

        // MANAGER with staff.permission.manage cannot modify OWNER or peer MANAGER permissions.
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", ownerA.getUserId())
                        .cookie(managerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA2.getUserId())
                        .cookie(managerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Cross-tenant GET/PUT returns 404 STAFF_NOT_FOUND.
        mockMvc.perform(get("/api/auth/staff/{userId}/permissions", staffB.getUserId()).cookie(ownerACookies))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STAFF_NOT_FOUND"));

        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", staffB.getUserId())
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STAFF_NOT_FOUND"));

        // SYSTEM_ADMIN is blocked on tenant permission endpoints.
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");
        mockMvc.perform(get("/api/auth/staff/{userId}/permissions", managerA2.getUserId()).cookie(adminCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_CONTEXT_REQUIRED"));

        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA2.getUserId())
                        .cookie(adminCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_CONTEXT_REQUIRED"));

        // Audit logs record both SUCCEEDED and FAILED STAFF_PERMISSIONS_UPDATE events.
        List<AuthAuditLogEntity> permissionAuditLogs = authAuditLogRepository.findAll().stream()
                .filter(log -> "STAFF_PERMISSIONS_UPDATE".equals(log.getAction()))
                .toList();
        assertThat(permissionAuditLogs)
                .extracting(AuthAuditLogEntity::getResult)
                .contains(AuditResult.SUCCEEDED, AuditResult.FAILED);
    }

    @Test
    void onboardingIncompleteUsersAreBlockedFromStaffManagementEndpoints() throws Exception {
        TenantEntity tenant = createActiveTenant("0312345690", "Cua Hang Onboarding");
        UserEntity mustChangeUser = createUser(tenant.getTenantId(), RoleCode.OWNER, "owner.chg@ragpos.test", "0905000001", "Owner@123456");
        mustChangeUser.setMustChangePassword(true);
        userRepository.save(mustChangeUser);

        Cookie[] mustChangeCookies = login("owner.chg@ragpos.test", "Owner@123456");
        mockMvc.perform(get("/api/auth/staff").cookie(mustChangeCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        UserEntity mustSetupPinUser = createUser(tenant.getTenantId(), RoleCode.MANAGER, "mgr.pin@ragpos.test", "0905000002", "Manager@123456");
        mustSetupPinUser.setMustSetupPin(true);
        userRepository.save(mustSetupPinUser);

        Cookie[] mustSetupPinCookies = login("mgr.pin@ragpos.test", "Manager@123456");
        mockMvc.perform(get("/api/auth/staff").cookie(mustSetupPinCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_SETUP_REQUIRED"));
    }

    @Test
    void tenantAuditLogsEnforceTenantIsolationAndAuditViewTenantPermission() throws Exception {
        TenantEntity tenantA = createActiveTenant("0312345691", "Cua Hang Audit A");
        TenantEntity tenantB = createActiveTenant("0312345692", "Cua Hang Audit B");
        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "owner.audita@ragpos.test", "0906000001", "Owner@123456");
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "mgr.audita@ragpos.test", "0906000002", "Manager@123456");
        UserEntity salesA = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "sales.audita@ragpos.test", "0906000003", "Staff@123456");
        UserEntity ownerB = createUser(tenantB.getTenantId(), RoleCode.OWNER, "owner.auditb@ragpos.test", "0906000004", "Owner@123456");

        saveAuditLog(tenantA.getTenantId(), ownerA.getUserId(), "TENANT_A_EVENT", AuditResult.SUCCEEDED);
        saveAuditLog(tenantB.getTenantId(), ownerB.getUserId(), "TENANT_B_EVENT", AuditResult.SUCCEEDED);
        saveAuditLog(null, null, "SYSTEM_SCOPE_EVENT", AuditResult.SUCCEEDED);

        Cookie[] ownerACookies = login("owner.audita@ragpos.test", "Owner@123456");
        Cookie[] managerACookies = login("mgr.audita@ragpos.test", "Manager@123456");
        Cookie[] salesACookies = login("sales.audita@ragpos.test", "Staff@123456");
        Cookie[] adminCookies = login("admin@ragpos.test", "Admin@123456");

        // OWNER sees only tenantA logs even if passing another tenantId in query string.
        MvcResult ownerAuditResult = mockMvc.perform(get("/api/auth/staff/audit-logs")
                        .cookie(ownerACookies)
                        .param("tenantId", tenantB.getTenantId().toString())
                        .param("page", "0")
                        .param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].action", hasItem("TENANT_A_EVENT")))
                .andExpect(jsonPath("$.items[*].action", not(hasItem("TENANT_B_EVENT"))))
                .andExpect(jsonPath("$.items[*].action", not(hasItem("SYSTEM_SCOPE_EVENT"))))
                .andReturn();
        var itemsNode = objectMapper.readTree(ownerAuditResult.getResponse().getContentAsString()).get("items");
        for (var item : itemsNode) {
            assertThat(item.get("tenantId").asText()).isEqualTo(tenantA.getTenantId().toString());
        }

        // MANAGER without audit.view.tenant -> 403 FORBIDDEN.
        mockMvc.perform(get("/api/auth/staff/audit-logs").cookie(managerACookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // SALES_STAFF -> 403 FORBIDDEN.
        mockMvc.perform(get("/api/auth/staff/audit-logs").cookie(salesACookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // SYSTEM_ADMIN -> 403 TENANT_CONTEXT_REQUIRED.
        mockMvc.perform(get("/api/auth/staff/audit-logs").cookie(adminCookies))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_CONTEXT_REQUIRED"));

        // After OWNER grants ALLOW audit.view.tenant to MANAGER, MANAGER can view tenantA logs.
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", managerA.getUserId())
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "overrides", List.of(Map.of("permissionCode", "audit.view.tenant", "effect", "ALLOW"))
                        ))))
                .andExpect(status().isOk());

        Cookie[] newManagerCookies = login("mgr.audita@ragpos.test", "Manager@123456");
        mockMvc.perform(get("/api/auth/staff/audit-logs").cookie(newManagerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].action", hasItem("TENANT_A_EVENT")))
                .andExpect(jsonPath("$.items[*].action", not(hasItem("TENANT_B_EVENT"))))
                .andExpect(jsonPath("$.items[*].action", not(hasItem("SYSTEM_SCOPE_EVENT"))));
    }

    private void saveAuditLog(UUID tenantId, UUID actorUserId, String action, AuditResult result) {
        AuthAuditLogEntity entity = new AuthAuditLogEntity();
        entity.setTenantId(tenantId);
        entity.setActorUserId(actorUserId);
        entity.setAction(action);
        entity.setSourceService("authentication-service");
        entity.setResult(result);
        authAuditLogRepository.save(entity);
    }

    private TenantEntity createActiveTenant(String taxCode, String name) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(name);
        tenant.setTaxCode(taxCode);
        tenant.setPhone("0909999999");
        tenant.setAddress("123 Le Loi");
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

    private void grantPermission(UUID tenantId, UUID userId, UUID grantedBy, String code, PermissionEffect effect) {
        UserPermissionEntity entity = new UserPermissionEntity();
        entity.setId(new UserPermissionId(tenantId, userId, code));
        entity.setEffect(effect);
        entity.setGrantedBy(grantedBy);
        userPermissionRepository.save(entity);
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
