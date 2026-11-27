package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider.AccessTokenClaims;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.domain.model.AuthException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthRegisterLoginJwtIntegrationTest {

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

    @Autowired
    private TokenHasher tokenHasher;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private RegisterOwnerUseCase registerOwnerUseCase;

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
    void registerOwnerCreatesPendingTenantAndOwnerAtomically() throws Exception {
        Map<String, Object> body = Map.of(
                "businessName", "Tạp hóa Hoa Mai",
                "fullName", "Nguyễn Thị Hoa",
                "phone", "0901 234 567",
                "email", "Owner.Hoa@Example.COM ",
                "taxCode", "0312345678",
                "address", "12 Lê Lợi, Quận 1, TP.HCM",
                "password", "Owner@123",
                "confirmPassword", "Owner@123"
        );

        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.businessName").value("Tạp hóa Hoa Mai"))
                .andExpect(jsonPath("$.taxCode").value("0312345678"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID tenantId = UUID.fromString(json.get("tenantId").asString());
        UUID ownerUserId = UUID.fromString(json.get("ownerUserId").asString());

        TenantEntity tenant = tenantRepository.findById(tenantId).orElseThrow();
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.PENDING);

        UserEntity owner = userRepository.findById(ownerUserId).orElseThrow();
        assertThat(owner.getRoleCode()).isEqualTo(RoleCode.OWNER);
        assertThat(owner.getEmailNormalized()).isEqualTo("owner.hoa@example.com");
        assertThat(owner.getPhoneNormalized()).isEqualTo("0901234567");
        assertThat(secretHasher.matches("Owner@123", owner.getPasswordHash())).isTrue();
        assertThat(passwordHistoryRepository.findAll()).hasSize(1);
    }

    @Test
    void registerRejectsWeakPasswordAndDuplicatesWithFieldErrors() throws Exception {
        Map<String, Object> weakRequest = Map.of(
                "businessName", "Quán Cà Phê A",
                "fullName", "Trần Văn A",
                "phone", "0902222333",
                "email", "trana@example.com",
                "taxCode", "0311112222",
                "address", "45 Hai Bà Trưng",
                "password", "weakpass",
                "confirmPassword", "weakpass"
        );

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(weakRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));

        TenantEntity existingTenant = createTenant("Existing Shop", "0318889990", "0903333444", TenantStatus.ACTIVE, null);
        createUser(existingTenant.getTenantId(), RoleCode.OWNER, "dup@example.com", "0903333444", "Strong@123");

        Map<String, Object> duplicateRequest = Map.of(
                "businessName", "Another Shop",
                "fullName", "Another Owner",
                "phone", "0903333444",
                "email", "DUP@example.com",
                "taxCode", "0318889990",
                "address", "99 Pasteur",
                "password", "Strong@123",
                "confirmPassword", "Strong@123"
        );

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(duplicateRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REGISTRATION"))
                .andExpect(jsonPath("$.fieldErrors.taxCode").exists())
                .andExpect(jsonPath("$.fieldErrors.email").exists())
                .andExpect(jsonPath("$.fieldErrors.phone").exists());
    }

    @Test
    void loginRejectsPendingLockedAndExpiredTenantsAndAllowsActiveOwnerWithCookies() throws Exception {
        TenantEntity pendingTenant = createTenant("Pending Shop", "0310000001", "0904000001", TenantStatus.PENDING, null);
        createUser(pendingTenant.getTenantId(), RoleCode.OWNER, "pending@example.com", "0904000001", "Owner@123");

        performLogin(null, "pending@example.com", "Owner@123")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_PENDING"));

        pendingTenant.setStatus(TenantStatus.LOCKED);
        tenantRepository.save(pendingTenant);
        performLogin(null, "pending@example.com", "Owner@123")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_LOCKED"));

        pendingTenant.setStatus(TenantStatus.ACTIVE);
        pendingTenant.setServiceExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
        tenantRepository.save(pendingTenant);
        performLogin(null, "pending@example.com", "Owner@123")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_EXPIRED"));

        pendingTenant.setServiceExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        tenantRepository.save(pendingTenant);

        MvcResult successResult = performLogin("0310000001", "0904000001", "Owner@123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("OWNER"))
                .andExpect(jsonPath("$.user.businessName").value("Pending Shop"))
                .andExpect(jsonPath("$.user.permissions").isArray())
                .andExpect(jsonPath("$.accessTokenExpiresAt").exists())
                .andReturn();

        Cookie accessCookie = successResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie refreshCookie = successResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);
        assertThat(accessCookie).isNotNull();
        assertThat(accessCookie.isHttpOnly()).isTrue();
        assertThat(accessCookie.getPath()).isEqualTo("/");
        assertThat(refreshCookie).isNotNull();
        assertThat(refreshCookie.isHttpOnly()).isTrue();
        assertThat(refreshCookie.getPath()).isEqualTo("/api/auth");

        AccessTokenClaims claims = jwtTokenProvider.parseAndValidate(accessCookie.getValue());
        assertThat(claims.role()).isEqualTo(RoleCode.OWNER);
        assertThat(claims.tenantId()).isEqualTo(pendingTenant.getTenantId());
        assertThat(claims.permissions()).contains("staff.create", "sales.order.create", "report.export");

        AuthSessionEntity storedSession = authSessionRepository.findById(claims.sessionId()).orElseThrow();
        assertThat(storedSession.getRefreshTokenHash()).isEqualTo(tokenHasher.hash(refreshCookie.getValue()));
        assertThat(storedSession.getRefreshTokenHash()).isNotEqualTo(refreshCookie.getValue());

        mockMvc.perform(get("/api/auth/me").cookie(accessCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("pending@example.com"))
                .andExpect(jsonPath("$.role").value("OWNER"));
    }

    @Test
    void loginLocksUserAfterFiveFailedPasswordAttemptsAndRejectsSubsequentCorrectPassword() throws Exception {
        TenantEntity tenant = createTenant("Lock Test Shop", "0310000002", "0905000002", TenantStatus.ACTIVE, null);
        UserEntity staff = createUser(tenant.getTenantId(), RoleCode.SALES_STAFF, "cashier@example.com", "0905000002", "Cashier@123");

        for (int attempt = 1; attempt <= 4; attempt++) {
            performLogin(null, "cashier@example.com", "WrongPass@" + attempt)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }

        UserEntity afterFour = userRepository.findById(staff.getUserId()).orElseThrow();
        assertThat(afterFour.getPasswordFailCount()).isEqualTo(4);
        assertThat(afterFour.getStatus()).isEqualTo(UserStatus.ACTIVE);

        performLogin(null, "cashier@example.com", "WrongPass@5")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

        UserEntity lockedUser = userRepository.findById(staff.getUserId()).orElseThrow();
        assertThat(lockedUser.getPasswordFailCount()).isEqualTo(5);
        assertThat(lockedUser.getStatus()).isEqualTo(UserStatus.LOCKED);

        performLogin(null, "cashier@example.com", "Cashier@123")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
    }

    @Test
    void refreshRotatesTokensDetectsReuseAndLogoutRevokesSession() throws Exception {
        TenantEntity tenant = createTenant("Rotation Shop", "0310000003", "0906000003", TenantStatus.ACTIVE, null);
        UserEntity manager = createUser(tenant.getTenantId(), RoleCode.MANAGER, "manager@example.com", "0906000003", "Manager@123");

        MvcResult loginResult = performLogin(null, "manager@example.com", "Manager@123")
                .andExpect(status().isOk())
                .andReturn();
        Cookie firstAccess = loginResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie firstRefresh = loginResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);

        MvcResult refreshResult = mockMvc.perform(post("/api/auth/refresh").cookie(firstRefresh))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.userId").value(manager.getUserId().toString()))
                .andReturn();

        Cookie secondAccess = refreshResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie secondRefresh = refreshResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);
        assertThat(secondRefresh).isNotNull();
        assertThat(secondRefresh.getValue()).isNotEqualTo(firstRefresh.getValue());

        // Replaying the rotated old refresh token triggers reuse detection and revokes active sessions
        MvcResult replayResult = mockMvc.perform(post("/api/auth/refresh").cookie(firstRefresh))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"))
                .andReturn();
        assertThat(replayResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE).getMaxAge()).isZero();

        mockMvc.perform(get("/api/auth/me").cookie(secondAccess))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        // Fresh login followed by logout revokes session cleanly
        MvcResult secondLogin = performLogin(null, "manager@example.com", "Manager@123")
                .andExpect(status().isOk())
                .andReturn();
        Cookie activeAccess = secondLogin.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie activeRefresh = secondLogin.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);

        MvcResult logoutResult = mockMvc.perform(post("/api/auth/logout").cookie(activeAccess, activeRefresh))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(logoutResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE).getMaxAge()).isZero();
        assertThat(logoutResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE).getMaxAge()).isZero();

        mockMvc.perform(get("/api/auth/me").cookie(activeAccess))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh").cookie(activeRefresh))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void systemAdminLogsInWithoutTenantAndUnauthenticatedMeIsRejected() throws Exception {
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        performLogin("0310000001", "admin@ragpos.test", "Admin@123456")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        MvcResult adminLogin = performLogin(null, "admin@ragpos.test", "Admin@123456")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("SYSTEM_ADMIN"))
                .andExpect(jsonPath("$.user.tenantId").isEmpty())
                .andReturn();

        Cookie adminAccess = adminLogin.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        mockMvc.perform(get("/api/auth/me").cookie(adminAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SYSTEM_ADMIN"))
                .andExpect(jsonPath("$.permissions.length()").value(4));
    }

    @Test
    void registerRequiresNonNullConfirmPassword() throws Exception {
        Map<String, Object> missingConfirm = Map.of(
                "businessName", "Cửa hàng thiếu xác nhận",
                "fullName", "Lê Văn B",
                "phone", "0907777888",
                "email", "missingconfirm@example.com",
                "taxCode", "0317778889",
                "address", "10 Nguyễn Huệ",
                "password", "Owner@123"
        );

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingConfirm)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.confirmPassword").exists());

        assertThatThrownBy(() -> registerOwnerUseCase.registerOwner(
                new RegisterOwnerUseCase.RegisterOwnerCommand(
                        "Cửa hàng thiếu xác nhận",
                        "Lê Văn B",
                        "0907777888",
                        "missingconfirm@example.com",
                        "0317778889",
                        "10 Nguyễn Huệ",
                        "Owner@123",
                        null
                )))
                .isInstanceOf(AuthException.class)
                .extracting(ex -> ((AuthException) ex).getErrorCode())
                .isEqualTo("PASSWORD_MISMATCH");
    }

    @Test
    void concurrentRefreshAllowsAtMostOneSuccessAndRevokesReuse() throws Exception {
        TenantEntity tenant = createTenant("Concurrent Shop", "0310000099", "0909999000", TenantStatus.ACTIVE, null);
        createUser(tenant.getTenantId(), RoleCode.OWNER, "concurrent@example.com", "0909999000", "Owner@123");

        MvcResult loginResult = performLogin(null, "concurrent@example.com", "Owner@123")
                .andExpect(status().isOk())
                .andReturn();
        Cookie refreshCookie = loginResult.getResponse().getCookie(AuthCookieService.REFRESH_TOKEN_COOKIE);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> refreshCall = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/auth/refresh").cookie(refreshCookie))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            };
            Future<Integer> first = executor.submit(refreshCall);
            Future<Integer> second = executor.submit(refreshCall);
            ready.await();
            start.countDown();

            List<Integer> statuses = List.of(first.get(), second.get());
            assertThat(statuses.stream().filter(s -> s == 200).count()).isLessThanOrEqualTo(1L);
            assertThat(statuses).contains(401);
        }
    }

    private org.springframework.test.web.servlet.ResultActions performLogin(
            String tenantCode,
            String identifier,
            String password
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (tenantCode != null) {
            body.put("tenantCode", tenantCode);
        }
        body.put("identifier", identifier);
        body.put("password", password);
        return mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private TenantEntity createTenant(
            String businessName,
            String taxCode,
            String phone,
            TenantStatus status,
            Instant serviceExpiresAt
    ) {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(businessName);
        tenant.setTaxCode(taxCode);
        tenant.setPhone(phone);
        tenant.setAddress("123 Nguyễn Văn Cừ");
        tenant.setStatus(status);
        tenant.setServiceExpiresAt(serviceExpiresAt);
        return tenantRepository.save(tenant);
    }

    private UserEntity createUser(
            UUID tenantId,
            RoleCode roleCode,
            String email,
            String phone,
            String rawPassword
    ) {
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setRoleCode(roleCode);
        user.setFullName("Test " + roleCode.name());
        user.setEmailNormalized(email);
        user.setPhoneNormalized(phone);
        user.setPasswordHash(secretHasher.hash(rawPassword));
        user.setStatus(UserStatus.ACTIVE);
        return userRepository.save(user);
    }
}
