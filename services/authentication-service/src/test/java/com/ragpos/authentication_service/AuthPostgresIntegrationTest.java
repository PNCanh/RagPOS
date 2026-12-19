package com.ragpos.authentication_service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.notification.ConsoleOtpDeliveryAdapter;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RoleRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.util.PSQLException;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL 16 integration tests validating ddl-auto=validate, JSONB/CHAR(3) mappings,
 * all 5 database security triggers, and the multi-tenant auth security lifecycle.
 *
 * <p>NEVER deletes from {@code auth_audit_logs} because {@code auth_audit_immutable} blocks
 * UPDATE/DELETE on PostgreSQL. Every test isolates itself using random UUID suffixes.
 */
@SpringBootTest
@ActiveProfiles({"postgres-test", "local"})
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = ".+")
class AuthPostgresIntegrationTest {

    private static final String INTERNAL_SECRET = "test-internal-secret";
    private static final String ADMIN_EMAIL = "admin@ragpos.test";
    private static final String ADMIN_PASSWORD = "Admin@123456";
    private static final String TEMP_PASSWORD = "Temp@12345";
    private static final Pattern OTP_LOG_PATTERN = Pattern.compile("otp=(\\d{6})");

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RolePermissionRepository rolePermissionRepository;

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SecurityPolicyRepository securityPolicyRepository;

    @Autowired
    private AuthSessionRepository authSessionRepository;

    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;

    @Autowired
    private AuthAuditLogger authAuditLogger;

    @Autowired
    private SecurityPolicyProvider securityPolicyProvider;

    private MockMvc mockMvc;
    private TransactionTemplate transactionTemplate;
    private ListAppender<ILoggingEvent> otpLogAppender;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        transactionTemplate = new TransactionTemplate(transactionManager);
        Logger otpLogger = (Logger) LoggerFactory.getLogger(ConsoleOtpDeliveryAdapter.class);
        otpLogAppender = new ListAppender<>();
        otpLogAppender.start();
        otpLogger.addAppender(otpLogAppender);
    }

    @AfterEach
    void tearDown() {
        if (otpLogAppender != null) {
            Logger otpLogger = (Logger) LoggerFactory.getLogger(ConsoleOtpDeliveryAdapter.class);
            otpLogger.detachAppender(otpLogAppender);
            otpLogAppender.stop();
        }
    }

    @Test
    void schemaValidationSeederAndJsonbMappingWorkOnPostgres() {
        assertThat(roleRepository.count()).isEqualTo(5);
        assertThat(permissionRepository.count()).isEqualTo(32);
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.OWNER))
                .hasSize(29)
                .extracting(rp -> rp.getId().getPermissionCode())
                .contains("product.read", "product.manage", "product.export", "customer.manage");
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.MANAGER))
                .hasSize(10)
                .extracting(rp -> rp.getId().getPermissionCode())
                .contains("product.read", "product.manage", "product.export", "customer.manage");

        UserEntity admin = userRepository.findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode.SYSTEM_ADMIN)
                .orElseThrow();
        assertThat(admin.getTenantId()).isNull();
        assertThat(admin.getEmailNormalized()).isEqualTo(ADMIN_EMAIL);

        assertThat(securityPolicyRepository.count()).isEqualTo(SecurityPolicyDefaults.allDefaults().size());
        SecurityPolicySet loaded = securityPolicyProvider.loadPolicies();
        assertThat(loaded).isEqualTo(SecurityPolicyDefaults.defaultPolicySet());

        TenantEntity pendingTenant = new TenantEntity();
        pendingTenant.setBusinessName("PG Char Test " + shortSuffix());
        pendingTenant.setTaxCode(randomTaxCode());
        pendingTenant.setPhone(randomPhone());
        pendingTenant.setAddress("123 Nguyen Hue");
        pendingTenant.setStatus(TenantStatus.PENDING);
        TenantEntity saved = tenantRepository.saveAndFlush(pendingTenant);

        TenantEntity reloaded = tenantRepository.findById(saved.getTenantId()).orElseThrow();
        assertThat(reloaded.getCurrency()).isEqualTo("VND");
    }

    @Test
    void postgresTriggersEnforceAuditImmutabilityTenantImmutabilityAndGuards() throws Exception {
        Cookie[] adminCookies = login(ADMIN_EMAIL, ADMIN_PASSWORD);
        RegisteredTenant tenantA = registerAndApprove(adminCookies, "Trigger A");
        RegisteredTenant tenantB = registerAndApprove(adminCookies, "Trigger B");
        Cookie[] ownerACookies = login(tenantA.ownerEmail(), tenantA.ownerPassword());

        String salesEmail = uniqueEmail("trigger.sales");
        UUID salesId = createStaff(ownerACookies, "Trigger Sales", salesEmail, randomPhone(), RoleCode.SALES_STAFF);

        // 1. auth_audit_immutable: UPDATE and DELETE must fail with SQLSTATE 23514.
        authAuditLogger.log(
                tenantA.tenantId(),
                tenantA.ownerId(),
                salesId,
                "PG_TRIGGER_CHECK",
                "authentication-service",
                AuditResult.SUCCEEDED,
                Map.of("check", "immutable")
        );
        AuthAuditLogEntity audit = authAuditLogRepository.findAll().stream()
                .filter(entry -> tenantA.tenantId().equals(entry.getTenantId()) && "PG_TRIGGER_CHECK".equals(entry.getAction()))
                .findFirst()
                .orElseThrow();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE auth_audit_logs SET action = 'TAMPERED' WHERE audit_id = ?",
                audit.getAuditId()
        ))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "auth_audit_immutable UPDATE"));

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM auth_audit_logs WHERE audit_id = ?",
                audit.getAuditId()
        ))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "auth_audit_immutable DELETE"));

        // 2. users_tenant_immutable: moving user to another tenant must fail with SQLSTATE 23514.
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE users SET tenant_id = ? WHERE user_id = ?",
                tenantB.tenantId(),
                salesId
        ))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "users_tenant_immutable"));

        // 3. recovery_owner_guard: recovery_challenges for SALES_STAFF must fail with SQLSTATE 23514.
        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                INSERT INTO recovery_challenges (tenant_id, user_id, channel, destination, code_hash, expires_at)
                VALUES (?, ?, 'EMAIL', ?, 'dummy-hash', ?)
                """,
                tenantA.tenantId(),
                salesId,
                salesEmail,
                Timestamp.from(Instant.now().plus(15, ChronoUnit.MINUTES))
        ))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "recovery_owner_guard"));

        // 4. security_policy_admin_guard: modified_by must be SYSTEM_ADMIN.
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE security_policies SET modified_by = ? WHERE policy_key = ?",
                tenantA.ownerId(),
                SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES
        ))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "security_policy_admin_guard"));

        // 5. tenant_activation_guard (DEFERRABLE INITIALLY DEFERRED): fails on commit when no ACTIVE OWNER exists.
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update(
                """
                INSERT INTO tenants (business_name, tax_code, phone, address, status)
                VALUES (?, ?, ?, 'No Owner St', 'ACTIVE')
                """,
                "No Owner Tenant " + shortSuffix(),
                randomTaxCode(),
                randomPhone()
        )))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertSqlState23514(ex, "tenant_activation_guard"));
    }

    @Test
    void fullMultiTenantSecurityLifecycleOnPostgres() throws Exception {
        Cookie[] adminCookies = login(ADMIN_EMAIL, ADMIN_PASSWORD);
        RegisteredTenant tenantA = registerAndApprove(adminCookies, "Lifecycle A");
        RegisteredTenant tenantB = registerAndApprove(adminCookies, "Lifecycle B");

        Cookie[] ownerACookies = login(tenantA.ownerEmail(), tenantA.ownerPassword());
        Cookie[] ownerBCookies = login(tenantB.ownerEmail(), tenantB.ownerPassword());

        // Create Manager A1 (verify onboarding guards on GET /api/auth/staff), Manager A2, and Sales A
        String manager1Email = uniqueEmail("mgr1");
        UUID manager1Id = createStaff(ownerACookies, "Manager A1", manager1Email, randomPhone(), RoleCode.MANAGER);
        Cookie[] manager1Cookies = onboardStaff(manager1Email, "Manager1@12345", "112233", true);

        String manager2Email = uniqueEmail("mgr2");
        UUID manager2Id = createStaff(ownerACookies, "Manager A2", manager2Email, randomPhone(), RoleCode.MANAGER);

        String salesEmail = uniqueEmail("sales");
        String salesPassword = "Sales@12345";
        String salesPin = "445566";
        UUID salesId = createStaff(ownerACookies, "Sales A", salesEmail, randomPhone(), RoleCode.SALES_STAFF);

        Cookie[] salesCookies = onboardStaff(salesEmail, salesPassword, salesPin, false);

        // Multi-tenant isolation: Owner A cannot manage Owner B or read Tenant B audit logs
        mockMvc.perform(patch("/api/auth/staff/{userId}", tenantB.ownerId())
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("fullName", "Tampered"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", tenantB.ownerId())
                        .cookie(ownerACookies))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/auth/staff/{userId}/permissions", tenantB.ownerId())
                        .cookie(ownerACookies))
                .andExpect(status().isNotFound());

        MvcResult auditRes = mockMvc.perform(get("/api/auth/staff/audit-logs")
                        .param("tenantId", tenantB.tenantId().toString())
                        .param("size", "50")
                        .cookie(ownerACookies))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auditItems = objectMapper.readTree(auditRes.getResponse().getContentAsString()).get("items");
        assertThat(auditItems.size()).isGreaterThan(0);
        for (JsonNode item : auditItems) {
            assertThat(item.get("tenantId").asText()).isEqualTo(tenantA.tenantId().toString());
        }

        // Anti-escalation: Manager A1 cannot touch Owner A or Manager A2; SYSTEM_ADMIN blocked on tenant endpoints
        for (UUID forbiddenTarget : List.of(tenantA.ownerId(), manager2Id)) {
            mockMvc.perform(post("/api/auth/staff/{userId}/lock", forbiddenTarget).cookie(manager1Cookies))
                    .andExpect(status().isForbidden());
            mockMvc.perform(put("/api/auth/staff/{userId}/permissions", forbiddenTarget)
                            .cookie(manager1Cookies)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("overrides", List.of()))))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/auth/staff").cookie(adminCookies)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/auth/staff/audit-logs").cookie(adminCookies)).andExpect(status().isForbidden());

        // Brute-force password lockout (5 failures -> 6th right password 403 -> unlock -> login 200)
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "identifier", salesEmail,
                                    "password", "Wrong@99999"
                            ))))
                    .andExpect(status().is(org.hamcrest.Matchers.anyOf(
                            org.hamcrest.Matchers.is(401),
                            org.hamcrest.Matchers.is(403))));
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", salesEmail,
                                "password", salesPassword
                        ))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/auth/staff/{userId}/unlock", salesId).cookie(ownerACookies))
                .andExpect(status().isOk());
        salesCookies = login(salesEmail, salesPassword);

        // Brute-force Quick PIN lockout (5 failures -> 6th right PIN 403 -> reset-pin sets mustSetupPin=true)
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login/pin")
                            .cookie(ownerACookies)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "tenantId", tenantA.tenantId().toString(),
                                    "userId", salesId.toString(),
                                    "pin", "000000"
                            ))))
                    .andExpect(status().is(org.hamcrest.Matchers.anyOf(
                            org.hamcrest.Matchers.is(401),
                            org.hamcrest.Matchers.is(403))));
        }
        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.tenantId().toString(),
                                "userId", salesId.toString(),
                                "pin", salesPin
                        ))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/auth/staff/{userId}/reset-pin", salesId).cookie(ownerACookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustSetupPin").value(true));

        // Instant session revocation (BR-FR01-06) via POST /internal/auth/verify-session
        // (a) Permission change (ALLOW/DENY)
        AuthSessionEntity salesSessionBeforePerm = latestSessionFor(salesId);
        verifySession(salesSessionBeforePerm, true);
        mockMvc.perform(put("/api/auth/staff/{userId}/permissions", salesId)
                        .cookie(ownerACookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "overrides", List.of(Map.of("permissionCode", "sales.order.create", "effect", "DENY"))
                        ))))
                .andExpect(status().isOk());
        verifySession(salesSessionBeforePerm, false);

        // (b) Password change
        Cookie[] manager1Fresh = login(manager1Email, "Manager1@12345");
        AuthSessionEntity mgrSessionBeforePwd = latestSessionFor(manager1Id);
        verifySession(mgrSessionBeforePwd, true);
        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(manager1Fresh)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Manager1@12345",
                                "newPassword", "Manager1@New54321",
                                "confirmNewPassword", "Manager1@New54321"
                        ))))
                .andExpect(status().isOk());
        verifySession(mgrSessionBeforePwd, false);

        // (c) Staff lock
        AuthSessionEntity mgrSessionBeforeLock = latestSessionFor(
                loginAndReturnUserId(manager1Email, "Manager1@New54321")
        );
        verifySession(mgrSessionBeforeLock, true);
        mockMvc.perform(post("/api/auth/staff/{userId}/lock", manager1Id).cookie(ownerACookies))
                .andExpect(status().isOk());
        verifySession(mgrSessionBeforeLock, false);

        // (d) Tenant lock
        AuthSessionEntity ownerBSession = latestSessionFor(tenantB.ownerId());
        verifySession(ownerBSession, true);
        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/lock", tenantB.tenantId()).cookie(adminCookies))
                .andExpect(status().isOk());
        verifySession(ownerBSession, false);
        // Verify ownerB cookies are rejected immediately on /api/auth/me as well
        mockMvc.perform(get("/api/auth/me").cookie(ownerBCookies))
                .andExpect(status().isUnauthorized());

        // UC04 Forgot/Reset Password with ConsoleOtpDeliveryAdapter + OTP single-use + password_history
        otpLogAppender.list.clear();
        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", tenantA.ownerEmail()))))
                .andExpect(status().isOk());

        String otp = extractLatestOtp();
        String resetPassword = "OwnerA@Reset54321";
        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", tenantA.ownerEmail(),
                                "otp", otp,
                                "newPassword", resetPassword,
                                "confirmNewPassword", resetPassword
                        ))))
                .andExpect(status().isOk());

        // Reusing the same OTP must fail
        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", tenantA.ownerEmail(),
                                "otp", otp,
                                "newPassword", "OwnerA@Another1",
                                "confirmNewPassword", "OwnerA@Another1"
                        ))))
                .andExpect(status().isBadRequest());

        // Reusing previous password from password_history must fail
        Cookie[] ownerAResetCookies = login(tenantA.ownerEmail(), resetPassword);
        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(ownerAResetCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", resetPassword,
                                "newPassword", tenantA.ownerPassword(),
                                "confirmNewPassword", tenantA.ownerPassword()
                        ))))
                .andExpect(status().isBadRequest());
    }

    private RegisteredTenant registerAndApprove(Cookie[] adminCookies, String label) throws Exception {
        String email = uniqueEmail("owner." + label.toLowerCase().replace(" ", ""));
        String password = "Owner@12345";
        MvcResult regResult = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "businessName", label + " " + shortSuffix(),
                                "fullName", "Owner " + label,
                                "phone", randomPhone(),
                                "email", email,
                                "taxCode", randomTaxCode(),
                                "address", "123 Le Loi, TP. HCM",
                                "password", password,
                                "confirmPassword", password
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        JsonNode regJson = objectMapper.readTree(regResult.getResponse().getContentAsString());
        UUID tenantId = UUID.fromString(regJson.get("tenantId").asText());
        UUID ownerId = UUID.fromString(regJson.get("ownerUserId").asText());

        mockMvc.perform(post("/api/auth/admin/tenants/{tenantId}/approve", tenantId)
                        .cookie(adminCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        return new RegisteredTenant(tenantId, ownerId, email, password);
    }

    private UUID createStaff(Cookie[] ownerCookies, String fullName, String email, String phone, RoleCode roleCode) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/staff")
                        .cookie(ownerCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "fullName", fullName,
                                "email", email,
                                "phone", phone,
                                "roleCode", roleCode.name(),
                                "temporaryPassword", TEMP_PASSWORD
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("userId").asText());
    }

    private Cookie[] onboardStaff(String email, String newPassword, String pin, boolean verifyGuards) throws Exception {
        Cookie[] firstCookies = login(email, TEMP_PASSWORD);
        if (verifyGuards) {
            mockMvc.perform(get("/api/auth/staff").cookie(firstCookies))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        }
        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(firstCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", TEMP_PASSWORD,
                                "newPassword", newPassword,
                                "confirmNewPassword", newPassword
                        ))))
                .andExpect(status().isOk());

        Cookie[] secondCookies = login(email, newPassword);
        if (verifyGuards) {
            mockMvc.perform(get("/api/auth/staff").cookie(secondCookies))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("PIN_SETUP_REQUIRED"));
        }
        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(secondCookies)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "pin", pin,
                                "confirmPin", pin
                        ))))
                .andExpect(status().isOk());

        if (verifyGuards) {
            mockMvc.perform(get("/api/auth/staff").cookie(secondCookies))
                    .andExpect(status().isOk());
        }
        return secondCookies;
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
        return extractAuthCookies(result);
    }

    private UUID loginAndReturnUserId(String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", identifier,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("user").get("userId").asText());
    }

    private Cookie[] extractAuthCookies(MvcResult result) {
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .map(header -> {
                    String pair = header.split(";", 2)[0];
                    String[] parts = pair.split("=", 2);
                    return new Cookie(parts[0], parts.length > 1 ? parts[1] : "");
                })
                .filter(cookie -> AuthCookieService.ACCESS_TOKEN_COOKIE.equals(cookie.getName())
                        || AuthCookieService.REFRESH_TOKEN_COOKIE.equals(cookie.getName()))
                .toArray(Cookie[]::new);
    }

    private AuthSessionEntity latestSessionFor(UUID userId) {
        return authSessionRepository.findAll().stream()
                .filter(s -> s.getUserId().equals(userId))
                .max(Comparator.comparing(AuthSessionEntity::getCreatedAt))
                .orElseThrow();
    }

    private void verifySession(AuthSessionEntity session, boolean expectedValid) throws Exception {
        mockMvc.perform(post("/internal/auth/verify-session")
                        .header("X-Internal-Secret", INTERNAL_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sessionId", session.getSessionId().toString(),
                                "userId", session.getUserId().toString(),
                                "tenantId", session.getTenantId().toString(),
                                "userAuthVersion", session.getUserAuthVersion(),
                                "tenantAuthVersion", session.getTenantAuthVersion()
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(expectedValid));
    }

    private String extractLatestOtp() {
        for (int i = otpLogAppender.list.size() - 1; i >= 0; i--) {
            Matcher matcher = OTP_LOG_PATTERN.matcher(otpLogAppender.list.get(i).getFormattedMessage());
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        throw new AssertionError("No OTP log entry captured from ConsoleOtpDeliveryAdapter");
    }

    private static void assertSqlState23514(Throwable ex, String label) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof PSQLException psqlEx) {
                assertThat(psqlEx.getSQLState())
                        .as("SQLSTATE for trigger %s", label)
                        .isEqualTo("23514");
                return;
            }
            cursor = cursor.getCause();
        }
        throw new AssertionError("Expected PSQLException with SQLSTATE 23514 for " + label + ", got: " + ex);
    }

    private static String shortSuffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static String uniqueEmail(String prefix) {
        return prefix + "." + shortSuffix() + "@pgtest.example.com";
    }

    private static String randomTaxCode() {
        return "03" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    private static String randomPhone() {
        return "09" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    private record RegisteredTenant(UUID tenantId, UUID ownerId, String ownerEmail, String ownerPassword) {
    }
}
