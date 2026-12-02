package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Branch feat/auth-staff-admin: staff administration, permission overrides, tenant administration,
 * security policies and audit browsing, including the role/permission matrix.
 */
@SpringBootTest
@ActiveProfiles("test")
class AuthStaffAdminIntegrationTest {

    private static final String ADMIN_EMAIL = "admin@ragpos.test";
    private static final String ADMIN_PASSWORD = "Admin@123456";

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
    private AuthSessionRepository authSessionRepository;
    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;
    @Autowired
    private SecurityPolicyRepository securityPolicyRepository;
    @Autowired
    private SecurityPolicyProvider securityPolicyProvider;
    @Autowired
    private SecretHasher secretHasher;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
        cleanupDatabase();
    }

    @AfterEach
    void tearDown() {
        cleanupDatabase();
        restoreDefaultPolicies();
    }

    private void cleanupDatabase() {
        authAuditLogRepository.deleteAll();
        userPermissionRepository.deleteAll();
        authSessionRepository.deleteAll();
        passwordHistoryRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getRoleCode() != RoleCode.SYSTEM_ADMIN)
                .forEach(userRepository::delete);
        tenantRepository.deleteAll();
    }

    private void restoreDefaultPolicies() {
        for (Map.Entry<String, Object> entry : SecurityPolicyDefaults.allDefaults().entrySet()) {
            securityPolicyRepository.findById(entry.getKey()).ifPresent(row -> {
                row.setPolicyValue(Map.of("value", entry.getValue()));
                securityPolicyRepository.save(row);
            });
        }
    }

    // ---------------------------------------------------------------------------------------
    // Staff administration
    // ---------------------------------------------------------------------------------------

    @Test
    void staffCrudLockDisableAndRoleMatrix() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318400001", "Cửa hàng Quản Trị A");
        TenantEntity tenantB = createActiveTenant("0318400002", "Cửa hàng Quản Trị B");
        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "Chủ Hộ A", "owner-adm@ragpos.vn", "0905000001", "Owner@123");
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "Quản Lý A", "manager-adm@ragpos.vn", "0905000002", "Manager@123");
        UserEntity cashierA = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "Thu Ngân A", "cashier-adm@ragpos.vn", "0905000003", "Staff@123");
        UserEntity warehouseA = createUser(tenantA.getTenantId(), RoleCode.WAREHOUSE_STAFF, "Kho A", "warehouse-adm@ragpos.vn", "0905000004", "Staff@123");
        UserEntity cashierB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "Thu Ngân B", "cashier-b-adm@ragpos.vn", "0905000005", "Staff@123");

        Cookie owner = login(ownerA.getEmailNormalized(), "Owner@123");
        Cookie manager = login(managerA.getEmailNormalized(), "Manager@123");
        Cookie cashier = login(cashierA.getEmailNormalized(), "Staff@123");

        // Read matrix: anonymous 401, cashier 403 (no staff.read), manager 200 with every tenant account.
        mockMvc.perform(get("/api/auth/staff"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/auth/staff").cookie(cashier))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/auth/staff").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)))
                .andExpect(jsonPath("$[*].userId", not(hasItem(cashierB.getUserId().toString()))));

        // Permission catalog excludes system-only permissions and includes the migration 003 permissions.
        mockMvc.perform(get("/api/auth/staff/permission-catalog").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].permissionCode", hasItem("product.manage")))
                .andExpect(jsonPath("$[*].permissionCode", hasItem("customer.manage")))
                .andExpect(jsonPath("$[*].permissionCode", not(hasItem("tenant.manage"))));

        // Create: manager lacks staff.create; owner creates a MANAGER who must change password and set up PIN.
        Map<String, Object> newManager = Map.of(
                "fullName", "Quản Lý Mới", "email", "manager-new@ragpos.vn", "phone", "0905000010",
                "role", "MANAGER", "temporaryPassword", "TempMgr@123", "confirmTemporaryPassword", "TempMgr@123");
        mockMvc.perform(post("/api/auth/staff").cookie(manager).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(newManager)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        MvcResult created = mockMvc.perform(post("/api/auth/staff").cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(newManager)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("MANAGER"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.mustSetupPin").value(true))
                .andReturn();
        UUID newManagerId = UUID.fromString(json(created).get("userId").asText());
        Cookie newManagerCookie = login("manager-new@ragpos.vn", "TempMgr@123");
        mockMvc.perform(get("/api/auth/me").cookie(newManagerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        // Create validation: duplicate email 409, weak password 400, no identifier 400, unknown role 400.
        mockMvc.perform(post("/api/auth/staff").cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Trùng Email", "email", cashierA.getEmailNormalized(),
                                "role", "SALES_STAFF", "temporaryPassword", "TempCash@123", "confirmTemporaryPassword", "TempCash@123"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.fieldErrors.email").exists());
        mockMvc.perform(post("/api/auth/staff").cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Yếu", "email", "weak@ragpos.vn",
                                "role", "SALES_STAFF", "temporaryPassword", "abc", "confirmTemporaryPassword", "abc"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
        mockMvc.perform(post("/api/auth/staff").cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Không Định Danh",
                                "role", "SALES_STAFF", "temporaryPassword", "TempCash@123", "confirmTemporaryPassword", "TempCash@123"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.email").exists());
        mockMvc.perform(post("/api/auth/staff").cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Chủ Hộ Giả", "email", "owner2@ragpos.vn",
                                "role", "OWNER", "temporaryPassword", "TempCash@123", "confirmTemporaryPassword", "TempCash@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Permission override lets the manager create staff, but only below MANAGER. The grant revokes the manager session.
        mockMvc.perform(put("/api/auth/staff/" + managerA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of(
                                Map.of("permissionCode", "staff.create", "effect", "ALLOW"),
                                Map.of("permissionCode", "report.view", "effect", "ALLOW"),
                                Map.of("permissionCode", "sales.order.create", "effect", "DENY"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overrides", hasSize(3)))
                .andExpect(jsonPath("$.effectivePermissions", hasItem("staff.create")))
                .andExpect(jsonPath("$.effectivePermissions", hasItem("report.view")))
                .andExpect(jsonPath("$.effectivePermissions", not(hasItem("sales.order.create"))));
        mockMvc.perform(get("/api/auth/me").cookie(manager))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));
        manager = login(managerA.getEmailNormalized(), "Manager@123");
        mockMvc.perform(get("/api/auth/me").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", hasItem("staff.create")))
                .andExpect(jsonPath("$.permissions", not(hasItem("sales.order.create"))));
        mockMvc.perform(post("/api/auth/staff").cookie(manager).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Thu Ngân Do QL Tạo", "phone", "0905000011",
                                "role", "SALES_STAFF", "temporaryPassword", "TempCash@123", "confirmTemporaryPassword", "TempCash@123"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").isEmpty())
                .andExpect(jsonPath("$.phone").value("0905000011"));
        mockMvc.perform(post("/api/auth/staff").cookie(manager).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Quản Lý Do QL Tạo", "email", "manager-x@ragpos.vn",
                                "role", "MANAGER", "temporaryPassword", "TempMgr@123", "confirmTemporaryPassword", "TempMgr@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Permission override rules.
        mockMvc.perform(put("/api/auth/staff/" + managerA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of(
                                Map.of("permissionCode", "inventory.adjust.approve", "effect", "ALLOW"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PERMISSION_OVERRIDES"))
                .andExpect(jsonPath("$.fieldErrors['inventory.adjust.approve']").exists());
        mockMvc.perform(put("/api/auth/staff/" + cashierA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of(
                                Map.of("permissionCode", "tenant.manage", "effect", "ALLOW"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors['tenant.manage']").exists());
        mockMvc.perform(put("/api/auth/staff/" + cashierA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of(
                                Map.of("permissionCode", "does.not.exist", "effect", "ALLOW"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors['does.not.exist']").exists());
        mockMvc.perform(put("/api/auth/staff/" + cashierA.getUserId() + "/permissions").cookie(manager)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(put("/api/auth/staff/" + ownerA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));
        mockMvc.perform(put("/api/auth/staff/" + managerA.getUserId() + "/permissions").cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overrides", hasSize(0)))
                .andExpect(jsonPath("$.effectivePermissions", not(hasItem("staff.create"))));
        assertThat(userPermissionRepository.findByIdTenantIdAndIdUserId(tenantA.getTenantId(), managerA.getUserId())).isEmpty();
        // Clearing overrides revokes the manager session again.
        manager = login(managerA.getEmailNormalized(), "Manager@123");

        // Update: owner changes cashier to WAREHOUSE_STAFF and the cashier session is revoked; owner cannot edit itself.
        mockMvc.perform(put("/api/auth/staff/" + cashierA.getUserId()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Thu Ngân A Đổi", "email", cashierA.getEmailNormalized(),
                                "phone", "0905000003", "role", "WAREHOUSE_STAFF"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Thu Ngân A Đổi"))
                .andExpect(jsonPath("$.role").value("WAREHOUSE_STAFF"));
        mockMvc.perform(get("/api/auth/me").cookie(cashier))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/auth/staff/" + ownerA.getUserId()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("fullName", "Chủ Hộ Sửa"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));
        mockMvc.perform(put("/api/auth/staff/" + managerA.getUserId()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", "Quản Lý A", "email", warehouseA.getEmailNormalized()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));

        // Lock: cross-tenant 404, manager lacks staff.lock, owner locks and login is refused until support unlocks.
        mockMvc.perform(post("/api/auth/staff/" + cashierB.getUserId() + "/lock").cookie(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STAFF_NOT_FOUND"));
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/lock").cookie(manager))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        cashier = login(cashierA.getEmailNormalized(), "Staff@123");
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/lock").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOCKED"));
        mockMvc.perform(get("/api/auth/me").cookie(cashier))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", cashierA.getEmailNormalized(), "password", "Staff@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        UserEntity locked = userRepository.findById(cashierA.getUserId()).orElseThrow();
        assertThat(locked.getAuthVersion()).isEqualTo(2L);
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/unlock").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        cashier = login(cashierA.getEmailNormalized(), "Staff@123");

        // Disable is terminal: later lock or permission edits answer 409, login is refused.
        mockMvc.perform(post("/api/auth/staff/" + warehouseA.getUserId() + "/disable").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
        mockMvc.perform(post("/api/auth/staff/" + warehouseA.getUserId() + "/lock").cookie(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_DISABLED"));
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", warehouseA.getEmailNormalized(), "password", "Staff@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));

        // Detail view and tenant-scoped audit.
        mockMvc.perform(get("/api/auth/staff/" + newManagerId).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff.userId").value(newManagerId.toString()))
                .andExpect(jsonPath("$.rolePermissions", hasItem("staff.support")))
                .andExpect(jsonPath("$.effectivePermissions", hasItem("product.manage")));
        mockMvc.perform(get("/api/auth/audit").cookie(cashier))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/auth/audit").cookie(owner).param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.systemScope").value(false))
                .andExpect(jsonPath("$.items[*].action", hasItem("STAFF_CREATE")))
                .andExpect(jsonPath("$.items[*].action", hasItem("STAFF_PERMISSION_UPDATE")))
                .andExpect(jsonPath("$.items[*].tenantId", not(hasItem(tenantB.getTenantId().toString()))));
        mockMvc.perform(get("/api/auth/audit").cookie(owner).param("action", "staff_lock").param("result", "SUCCEEDED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].actorName").value("Chủ Hộ A"))
                .andExpect(jsonPath("$.items[0].targetName").value("Thu Ngân A Đổi"));

        List<AuthAuditLogEntity> logs = authAuditLogRepository.findAll();
        assertThat(logs).extracting(AuthAuditLogEntity::getAction)
                .contains("STAFF_CREATE", "STAFF_UPDATE", "STAFF_LOCK", "STAFF_DISABLE", "STAFF_PERMISSION_UPDATE");
        assertThat(logs).allSatisfy(log -> {
            if (log.getDetails() != null) {
                assertThat(log.getDetails()).doesNotContainKey("temporaryPassword");
            }
        });
    }

    // ---------------------------------------------------------------------------------------
    // Tenant administration, security policies and system audit
    // ---------------------------------------------------------------------------------------

    @Test
    void tenantLifecyclePoliciesAndSystemAudit() throws Exception {
        Cookie admin = login(ADMIN_EMAIL, ADMIN_PASSWORD);

        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "businessName", "Tạp hóa Chờ Duyệt", "fullName", "Trần Văn Duyệt", "phone", "0906000001",
                                "email", "owner-pending@ragpos.vn", "taxCode", "0318500001", "address", "1 Lê Lợi, Quận 1",
                                "password", "Owner@123", "confirmPassword", "Owner@123"))))
                .andExpect(status().isCreated());
        TenantEntity pending = tenantRepository.findByTaxCode("0318500001").orElseThrow();
        TenantEntity other = createActiveTenant("0318500002", "Cửa hàng Đang Hoạt Động");
        UserEntity otherOwner = createUser(other.getTenantId(), RoleCode.OWNER, "Chủ Khác", "owner-other@ragpos.vn", "0906000002", "Owner@123");
        Cookie otherOwnerCookie = login(otherOwner.getEmailNormalized(), "Owner@123");

        // Tenant users never reach admin endpoints; the admin sees pending registrations with owner contact.
        mockMvc.perform(get("/api/auth/admin/tenants").cookie(otherOwnerCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/auth/admin/tenants").cookie(admin).param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].tenantId").value(pending.getTenantId().toString()))
                .andExpect(jsonPath("$[0].ownerName").value("Trần Văn Duyệt"))
                .andExpect(jsonPath("$[0].ownerEmail").value("owner-pending@ragpos.vn"));
        mockMvc.perform(get("/api/auth/admin/tenants").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));

        // Approve: login blocked before, allowed after; approving twice is a conflict; locking PENDING is a conflict.
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "owner-pending@ragpos.vn", "password", "Owner@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_PENDING"));
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/lock").cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TENANT_NOT_ACTIVE"));
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/approve").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/approve").cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TENANT_NOT_PENDING"));
        Cookie approvedOwner = login("owner-pending@ragpos.vn", "Owner@123");

        // Lock revokes every tenant session and blocks login; unlock restores access.
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/lock").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOCKED"));
        mockMvc.perform(get("/api/auth/me").cookie(approvedOwner))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "owner-pending@ragpos.vn", "password", "Owner@123"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_LOCKED"));
        mockMvc.perform(get("/api/auth/me").cookie(otherOwnerCookie))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/unlock").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/unlock").cookie(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TENANT_NOT_LOCKED"));
        login("owner-pending@ragpos.vn", "Owner@123");
        assertThat(tenantRepository.findById(pending.getTenantId()).orElseThrow().getAuthVersion()).isEqualTo(1L);

        // Extend: 12 months from now when no expiry is set; out-of-range months rejected; unknown tenant 404.
        MvcResult extended = mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/extend").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("months", 12))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceExpiresAt").exists())
                .andReturn();
        Instant expiry = Instant.parse(json(extended).get("serviceExpiresAt").asText());
        assertThat(expiry).isAfter(Instant.now().plus(360, ChronoUnit.DAYS));
        assertThat(expiry).isBefore(Instant.now().plus(370, ChronoUnit.DAYS));
        mockMvc.perform(post("/api/auth/admin/tenants/" + pending.getTenantId() + "/extend").cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("months", 0))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/auth/admin/tenants/" + UUID.randomUUID() + "/approve").cookie(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TENANT_NOT_FOUND"));

        // Security policies: read, bounded update, invalid key/value rejected, tenant owner forbidden.
        mockMvc.perform(get("/api/auth/admin/policies").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(SecurityPolicyDefaults.allDefaults().size())))
                .andExpect(jsonPath("$[*].key", hasItem(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS)));
        mockMvc.perform(put("/api/auth/admin/policies").cookie(otherOwnerCookie).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, 7))))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/auth/admin/policies").cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, 7,
                                SecurityPolicyDefaults.PASSWORD_REQUIRE_SPECIAL, false))))
                .andExpect(status().isOk());
        assertThat(securityPolicyProvider.loadPolicies().maxFailedAttempts()).isEqualTo(7);
        assertThat(securityPolicyProvider.loadPolicies().passwordRequireSpecial()).isFalse();
        SecurityPolicyEntity row = securityPolicyRepository.findById(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS).orElseThrow();
        assertThat(userRepository.findById(row.getModifiedBy()).orElseThrow().getRoleCode()).isEqualTo(RoleCode.SYSTEM_ADMIN);
        mockMvc.perform(put("/api/auth/admin/policies").cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, 99))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_POLICY_VALUES"))
                .andExpect(jsonPath("$.fieldErrors['" + SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS + "']").exists());
        mockMvc.perform(put("/api/auth/admin/policies").cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("auth.unknown", 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors['auth.unknown']").exists());
        assertThat(securityPolicyProvider.loadPolicies().maxFailedAttempts()).isEqualTo(7);

        // System audit: every tenant visible, tenant filter honoured; FAILED POLICY_UPDATE = owner forbidden + 2 invalid updates.
        mockMvc.perform(get("/api/auth/audit").cookie(admin).param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.systemScope").value(true))
                .andExpect(jsonPath("$.items[*].action", hasItem("TENANT_APPROVE")))
                .andExpect(jsonPath("$.items[*].action", hasItem("TENANT_LOCK")))
                .andExpect(jsonPath("$.items[*].action", hasItem("POLICY_UPDATE")))
                .andExpect(jsonPath("$.items[*].tenantId", hasItem(other.getTenantId().toString())));
        mockMvc.perform(get("/api/auth/audit").cookie(admin).param("tenantId", pending.getTenantId().toString()).param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].tenantId", not(hasItem(other.getTenantId().toString()))))
                .andExpect(jsonPath("$.items[*].action", hasItem("TENANT_EXTEND")));
        mockMvc.perform(get("/api/auth/audit").cookie(admin).param("result", "FAILED").param("action", "POLICY_UPDATE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3));
        // Tenant owner asking for another tenant's logs is pinned to its own tenant.
        mockMvc.perform(get("/api/auth/audit").cookie(otherOwnerCookie).param("tenantId", pending.getTenantId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.systemScope").value(false))
                .andExpect(jsonPath("$.items[*].tenantId", not(hasItem(pending.getTenantId().toString()))));
    }

    // ---------------------------------------------------------------------------------------

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private Cookie login(String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", identifier, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = result.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private TenantEntity createActiveTenant(String taxCode, String businessName) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(businessName);
        tenant.setTaxCode(taxCode);
        tenant.setPhone("0909" + taxCode.substring(taxCode.length() - 6));
        tenant.setAddress("123 Nguyễn Trãi, TP.HCM");
        tenant.setStatus(TenantStatus.ACTIVE);
        tenant.setServiceExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        tenant.setTimeZone("Asia/Ho_Chi_Minh");
        tenant.setCurrency("VND");
        tenant.setAuthVersion(0L);
        return tenantRepository.save(tenant);
    }

    private UserEntity createUser(UUID tenantId, RoleCode roleCode, String fullName, String email, String phone, String rawPassword) {
        String encoded = secretHasher.hash(rawPassword);
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setRoleCode(roleCode);
        user.setFullName(fullName);
        user.setEmailNormalized(email);
        user.setPhoneNormalized(phone);
        user.setPasswordHash(encoded);
        user.setStatus(UserStatus.ACTIVE);
        user.setAuthVersion(0L);
        UserEntity saved = userRepository.save(user);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(tenantId);
        history.setUserId(saved.getUserId());
        history.setPasswordHash(encoded);
        passwordHistoryRepository.save(history);
        return saved;
    }
}
