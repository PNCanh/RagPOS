package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthQuickPinAndPasswordIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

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
    private SecretHasher secretHasher;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        authAuditLogRepository.deleteAll();
        authSessionRepository.deleteAll();
        passwordHistoryRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getRoleCode() != RoleCode.SYSTEM_ADMIN)
                .forEach(userRepository::delete);
        tenantRepository.deleteAll();
    }

    @Test
    void posStaffListingFiltersTenantActivePinEligibleRoles() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318200001", "Cửa hàng A");
        TenantEntity tenantB = createActiveTenant("0318200002", "Cửa hàng B");

        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "Chủ hộ A", "owner-a@ragpos.vn", "0903000001", "Owner@123", UserStatus.ACTIVE, false, false);
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "Bình Quản Lý", "manager-a@ragpos.vn", "0903000002", "Staff@123", UserStatus.ACTIVE, false, false);
        managerA.setPinHash(secretHasher.hash("135790"));
        userRepository.save(managerA);

        UserEntity cashierA = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "An Thu Ngân", "cashier-a@ragpos.vn", "0903000003", "Staff@123", UserStatus.ACTIVE, false, true);
        createUser(tenantA.getTenantId(), RoleCode.WAREHOUSE_STAFF, "Cường Kho Nghỉ", "disabled-a@ragpos.vn", "0903000004", "Staff@123", UserStatus.DISABLED, false, true);
        createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "Khác Tenant", "cashier-b@ragpos.vn", "0903000005", "Staff@123", UserStatus.ACTIVE, false, true);

        mockMvc.perform(get("/api/auth/pos/staff"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        MvcResult ownerLogin = loginAndReturnResult(ownerA.getEmailNormalized(), "Owner@123");
        Cookie ownerAccess = ownerLogin.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(ownerAccess).isNotNull();

        MvcResult staffListResult = mockMvc.perform(get("/api/auth/pos/staff").cookie(ownerAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].fullName").value("An Thu Ngân"))
                .andExpect(jsonPath("$[0].pinConfigured").value(false))
                .andExpect(jsonPath("$[0].mustSetupPin").value(true))
                .andExpect(jsonPath("$[1].fullName").value("Bình Quản Lý"))
                .andExpect(jsonPath("$[1].pinConfigured").value(true))
                .andExpect(jsonPath("$[1].pinLocked").value(false))
                .andReturn();

        JsonNode listJson = objectMapper.readTree(staffListResult.getResponse().getContentAsString());
        assertThat(listJson.get(0).get("userId").asString()).isEqualTo(cashierA.getUserId().toString());
    }

    @Test
    void invoiceHeaderShowsTheCallerStoreAndNamesOnlyIssuersOfThatStore() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318200011", "Cửa hàng A");
        TenantEntity tenantB = createActiveTenant("0318200012", "Cửa hàng B");
        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "Chủ hộ A", "owner-inv-a@ragpos.vn", "0903200001", "Owner@123", UserStatus.ACTIVE, false, false);
        UserEntity cashierA = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "An Thu Ngân", "cashier-inv-a@ragpos.vn", "0903200002", "Staff@123", UserStatus.ACTIVE, false, false);
        UserEntity cashierB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "Khác Tenant", "cashier-inv-b@ragpos.vn", "0903200003", "Staff@123", UserStatus.ACTIVE, false, false);

        mockMvc.perform(get("/api/auth/invoice-header").param("issuedBy", ownerA.getUserId().toString()))
                .andExpect(status().isUnauthorized());

        Cookie cashierAccess = loginAndReturnResult(cashierA.getEmailNormalized(), "Staff@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(cashierAccess).isNotNull();

        mockMvc.perform(get("/api/auth/invoice-header").param("issuedBy", ownerA.getUserId().toString()).cookie(cashierAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessName").value("Cửa hàng A"))
                .andExpect(jsonPath("$.taxCode").value("0318200011"))
                .andExpect(jsonPath("$.address").value("123 Đường Chính, TP.HCM"))
                .andExpect(jsonPath("$.issuedByName").value("Chủ hộ A"));

        mockMvc.perform(get("/api/auth/invoice-header").param("issuedBy", cashierB.getUserId().toString()).cookie(cashierAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessName").value("Cửa hàng A"))
                .andExpect(jsonPath("$.issuedByName").doesNotExist());
    }

    @Test
    void setupPinValidatesFormatConfirmationRoleAndEnablesQuickPinLogin() throws Exception {
        TenantEntity tenant = createActiveTenant("0318200003", "Tạp hóa Minh Anh");
        UserEntity owner = createUser(tenant.getTenantId(), RoleCode.OWNER, "Chủ hộ", "owner-pin@ragpos.vn", "0903100001", "Owner@123", UserStatus.ACTIVE, false, false);
        UserEntity cashier = createUser(tenant.getTenantId(), RoleCode.SALES_STAFF, "Mai Thu Ngân", "cashier-pin@ragpos.vn", "0903100002", "Staff@123", UserStatus.ACTIVE, false, true);

        Cookie ownerAccess = loginAndReturnResult(owner.getEmailNormalized(), "Owner@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(ownerAccess).isNotNull();

        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pin", "123456", "confirmPin", "123456"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_NOT_SUPPORTED_FOR_ROLE"));

        Cookie cashierAccess = loginAndReturnResult(cashier.getEmailNormalized(), "Staff@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(cashierAccess).isNotNull();

        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(cashierAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pin", "12a456", "confirmPin", "12a456"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PIN"));

        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(cashierAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pin", "246810", "confirmPin", "246811"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.confirmPin").exists());

        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(cashierAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pin", "246810", "confirmPin", "246810"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.mustSetupPin").value(false));

        UserEntity updatedCashier = userRepository.findById(cashier.getUserId()).orElseThrow();
        assertThat(updatedCashier.isMustSetupPin()).isFalse();
        assertThat(secretHasher.matches("246810", updatedCashier.getPinHash())).isTrue();

        MvcResult pinLoginResult = mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "userId", cashier.getUserId(),
                                "pin", "246810"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.userId").value(cashier.getUserId().toString()))
                .andExpect(jsonPath("$.user.role").value("SALES_STAFF"))
                .andExpect(jsonPath("$.user.mustSetupPin").value(false))
                .andReturn();

        Cookie switchedAccess = pinLoginResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie switchedRefresh = pinLoginResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);
        assertThat(switchedAccess).isNotNull();
        assertThat(switchedRefresh).isNotNull();

        mockMvc.perform(get("/api/auth/me").cookie(switchedAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("cashier-pin@ragpos.vn"));
    }

    @Test
    void quickPinEnforcesUnconfiguredFirstLoginAndFiveFailedAttemptsLockout() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318200004", "Quán Cà Phê A");
        TenantEntity tenantB = createActiveTenant("0318200005", "Quán Cà Phê B");

        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "Chủ A", "owner-lock@ragpos.vn", "0903200001", "Owner@123", UserStatus.ACTIVE, false, false);
        UserEntity unconfiguredStaff = createUser(tenantA.getTenantId(), RoleCode.WAREHOUSE_STAFF, "Kho Chưa PIN", "nopin@ragpos.vn", "0903200002", "Staff@123", UserStatus.ACTIVE, false, true);
        UserEntity tempPassStaff = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "Mới Tạo", "temppass@ragpos.vn", "0903200003", "Staff@123", UserStatus.ACTIVE, true, false);
        tempPassStaff.setPinHash(secretHasher.hash("112233"));
        userRepository.save(tempPassStaff);

        UserEntity activePinStaff = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "Thu Ngân Bị Thử", "lockedpin@ragpos.vn", "0903200004", "Staff@123", UserStatus.ACTIVE, false, false);
        activePinStaff.setPinHash(secretHasher.hash("654321"));
        userRepository.save(activePinStaff);

        UserEntity staffB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "Nhân Viên B", "staffb@ragpos.vn", "0903200005", "Staff@123", UserStatus.ACTIVE, false, false);
        staffB.setPinHash(secretHasher.hash("654321"));
        userRepository.save(staffB);

        Cookie ownerAccess = loginAndReturnResult(ownerA.getEmailNormalized(), "Owner@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(ownerAccess).isNotNull();

        mockMvc.perform(post("/api/auth/login/pin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.getTenantId(),
                                "userId", activePinStaff.getUserId(),
                                "pin", "654321"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantB.getTenantId(),
                                "userId", staffB.getUserId(),
                                "pin", "654321"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CROSS_TENANT_ACCESS"));

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "userId", tempPassStaff.getUserId(),
                                "pin", "112233"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MUST_CHANGE_PASSWORD"));

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "userId", unconfiguredStaff.getUserId(),
                                "pin", "123456"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_NOT_CONFIGURED"));

        for (int attempt = 1; attempt <= 4; attempt++) {
            mockMvc.perform(post("/api/auth/login/pin")
                            .cookie(ownerAccess)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "userId", activePinStaff.getUserId(),
                                    "pin", "000000"
                            ))))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_PIN_CREDENTIALS"));
        }

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "userId", activePinStaff.getUserId(),
                                "pin", "000000"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_LOCKED"));

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "userId", activePinStaff.getUserId(),
                                "pin", "654321"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_LOCKED"));

        UserEntity reloaded = userRepository.findById(activePinStaff.getUserId()).orElseThrow();
        assertThat(reloaded.getPinFailCount()).isEqualTo(5);
        assertThat(reloaded.getStatus()).isEqualTo(UserStatus.ACTIVE);

        loginAndReturnResult(activePinStaff.getEmailNormalized(), "Staff@123");
    }

    @Test
    void changePasswordEnforcesCurrentPasswordComplexityHistoryAndRevokesAllSessions() throws Exception {
        TenantEntity tenant = createActiveTenant("0318200006", "Nhà sách Bình Minh");
        UserEntity staff = createUser(tenant.getTenantId(), RoleCode.MANAGER, "Lan Quản Lý", "manager-pw@ragpos.vn", "0903300001", "Pass#One1", UserStatus.ACTIVE, true, true);

        MvcResult firstSession = loginAndReturnResult(staff.getEmailNormalized(), "Pass#One1");
        Cookie access1 = firstSession.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie refresh1 = firstSession.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);
        assertThat(access1).isNotNull();
        assertThat(refresh1).isNotNull();

        MvcResult secondSession = loginAndReturnResult(staff.getEmailNormalized(), "Pass#One1");
        Cookie access2 = secondSession.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(access2).isNotNull();

        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(access1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Wrong@123",
                                "newPassword", "Pass#Two2",
                                "confirmNewPassword", "Pass#Two2"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"))
                .andExpect(jsonPath("$.fieldErrors.currentPassword").exists());

        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(access1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Pass#One1",
                                "newPassword", "weak",
                                "confirmNewPassword", "weak"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));

        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(access1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Pass#One1",
                                "newPassword", "Pass#One1",
                                "confirmNewPassword", "Pass#One1"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_REUSE"));

        MvcResult changeSuccess = mockMvc.perform(post("/api/auth/password/change")
                        .cookie(access1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Pass#One1",
                                "newPassword", "Pass#Two2",
                                "confirmNewPassword", "Pass#Two2"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        Cookie clearedAccess = changeSuccess.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(clearedAccess).isNotNull();
        assertThat(clearedAccess.getMaxAge()).isZero();

        mockMvc.perform(get("/api/auth/me").cookie(access1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        mockMvc.perform(get("/api/auth/me").cookie(access2))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        mockMvc.perform(post("/api/auth/refresh").cookie(refresh1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        Cookie freshAccess = loginAndReturnResult(staff.getEmailNormalized(), "Pass#Two2")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(freshAccess).isNotNull();

        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(freshAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Pass#Two2",
                                "newPassword", "Pass#One1",
                                "confirmNewPassword", "Pass#One1"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_REUSE"));

        UserEntity updatedStaff = userRepository.findById(staff.getUserId()).orElseThrow();
        assertThat(updatedStaff.isMustChangePassword()).isFalse();
        assertThat(updatedStaff.getAuthVersion()).isEqualTo(1L);
        assertThat(passwordHistoryRepository.findByUserIdOrderByCreatedAtDesc(
                staff.getUserId(),
                org.springframework.data.domain.PageRequest.of(0, 5)
        )).hasSize(2);
    }

    private MvcResult loginAndReturnResult(String identifier, String password) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", identifier,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
    }

    private TenantEntity createActiveTenant(String taxCode, String businessName) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(businessName);
        tenant.setTaxCode(taxCode);
        tenant.setPhone("0909" + taxCode.substring(taxCode.length() - 6));
        tenant.setAddress("123 Đường Chính, TP.HCM");
        tenant.setStatus(TenantStatus.ACTIVE);
        tenant.setServiceExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        tenant.setTimeZone("Asia/Ho_Chi_Minh");
        tenant.setCurrency("VND");
        tenant.setAuthVersion(0L);
        return tenantRepository.save(tenant);
    }

    private UserEntity createUser(
            UUID tenantId,
            RoleCode roleCode,
            String fullName,
            String email,
            String phone,
            String rawPassword,
            UserStatus status,
            boolean mustChangePassword,
            boolean mustSetupPin
    ) {
        String encoded = secretHasher.hash(rawPassword);
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setRoleCode(roleCode);
        user.setFullName(fullName);
        user.setEmailNormalized(email);
        user.setPhoneNormalized(phone);
        user.setPasswordHash(encoded);
        user.setStatus(status);
        user.setMustChangePassword(mustChangePassword);
        user.setMustSetupPin(mustSetupPin);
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
