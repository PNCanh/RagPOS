package com.ragpos.authentication_service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ragpos.authentication_service.adapter.in.web.AuthCookieService;
import com.ragpos.authentication_service.adapter.out.notification.ConsoleOtpDeliveryAdapter;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RecoveryChallengeEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RecoveryChallengeRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.PasswordRecoveryUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.OtpDeliveryPort;
import com.ragpos.authentication_service.application.port.out.OtpGenerator;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.PasswordRecoveryService;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class AuthRecoveryAndStaffSupportIntegrationTest {

    private static final Pattern OTP_LOG_PATTERN = Pattern.compile("otp=(\\d{6})");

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
    private RecoveryChallengeRepository recoveryChallengeRepository;

    @Autowired
    private AuthSessionRepository authSessionRepository;

    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;

    @Autowired
    private SecretHasher secretHasher;

    @Autowired
    private SecurityPolicyProvider securityPolicyProvider;

    @Autowired
    private OtpGenerator otpGenerator;

    @Autowired
    private ObjectProvider<OtpDeliveryPort> otpDeliveryPortProvider;

    @Autowired
    private AuthAuditLogger authAuditLogger;

    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private MockMvc mockMvc;
    private ListAppender<ILoggingEvent> otpLogAppender;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        cleanupDatabase();

        Logger otpLogger = (Logger) LoggerFactory.getLogger(ConsoleOtpDeliveryAdapter.class);
        otpLogAppender = new ListAppender<>();
        otpLogAppender.start();
        otpLogger.addAppender(otpLogAppender);
    }

    @AfterEach
    void tearDown() {
        Logger otpLogger = (Logger) LoggerFactory.getLogger(ConsoleOtpDeliveryAdapter.class);
        if (otpLogAppender != null) {
            otpLogger.detachAppender(otpLogAppender);
            otpLogAppender.stop();
        }
        cleanupDatabase();
    }

    private void cleanupDatabase() {
        authAuditLogRepository.deleteAll();
        recoveryChallengeRepository.deleteAll();
        authSessionRepository.deleteAll();
        passwordHistoryRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getRoleCode() != RoleCode.SYSTEM_ADMIN)
                .forEach(userRepository::delete);
        tenantRepository.deleteAll();
    }

    @Test
    void ownerRecoveryRejectsEnumerationInvalidatesPriorOtpEnforcesAttemptsAndRevokesSessions() throws Exception {
        TenantEntity tenant = createActiveTenant("0318300001", "Cửa hàng Khôi Phục");
        UserEntity owner = createUser(
                tenant.getTenantId(),
                RoleCode.OWNER,
                "Chủ Hộ A",
                "owner-rec@ragpos.vn",
                "0904000001",
                "Owner@123",
                UserStatus.LOCKED,
                false,
                false
        );
        owner.setPasswordFailCount(5);
        userRepository.save(owner);

        UserEntity cashier = createUser(
                tenant.getTenantId(),
                RoleCode.SALES_STAFF,
                "Nhân Viên A",
                "staff-rec@ragpos.vn",
                "0904000002",
                "Staff@123",
                UserStatus.ACTIVE,
                false,
                false
        );

        // Missing account and non-owner staff return neutral 200 without creating any OTP challenge.
        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "missing-user@ragpos.vn"))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", cashier.getEmailNormalized()))))
                .andExpect(status().isOk());

        assertThat(recoveryChallengeRepository.count()).isZero();
        assertThat(otpLogAppender.list).isEmpty();

        // Owner receives an existing session first (simulate pre-lockout session that must be revoked on reset).
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordFailCount(0);
        userRepository.save(owner);
        MvcResult ownerSessionResult = loginAndReturnResult(owner.getEmailNormalized(), "Owner@123");
        Cookie preResetAccess = ownerSessionResult.getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(preResetAccess).isNotNull();

        // Now lock owner via wrong password attempts or status update before recovery.
        owner.setStatus(UserStatus.LOCKED);
        owner.setPasswordFailCount(5);
        userRepository.save(owner);

        // First OTP request via phone (SMS).
        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "0904000001"))))
                .andExpect(status().isOk());

        String firstOtp = extractLatestLoggedOtp(0);
        assertThat(otpLogAppender.list).hasSize(1);
        assertThat(otpLogAppender.list.get(0).getFormattedMessage()).contains("channel=SMS");

        // Resend via email supersedes first challenge (BR-FR03-04).
        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "owner-rec@ragpos.vn"))))
                .andExpect(status().isOk());

        String secondOtp = extractLatestLoggedOtp(1);
        assertThat(otpLogAppender.list).hasSize(2);
        assertThat(otpLogAppender.list.get(1).getFormattedMessage()).contains("channel=EMAIL");

        List<RecoveryChallengeEntity> challenges = recoveryChallengeRepository.findAll();
        assertThat(challenges).hasSize(2);
        assertThat(challenges.stream().filter(c -> c.getUsedAt() == null).count()).isEqualTo(1);

        // Old superseded OTP no longer works.
        String wrongOtpCandidate = firstOtp.equals(secondOtp) ? "999999" : firstOtp;
        if (wrongOtpCandidate.equals(secondOtp)) {
            wrongOtpCandidate = "888888";
        }

        // Wrong OTP returns uniform error code (preventing account enumeration) and burns challenge after otp_max_attempts.
        int maxOtpAttempts = securityPolicyProvider.loadPolicies().otpMaxAttempts();
        assertThat(maxOtpAttempts).isGreaterThanOrEqualTo(3);
        for (int attempt = 1; attempt < maxOtpAttempts; attempt++) {
            mockMvc.perform(post("/api/auth/password/reset")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "identifier", "owner-rec@ragpos.vn",
                                    "otp", wrongOtpCandidate,
                                    "newPassword", "NewOwner@123",
                                    "confirmNewPassword", "NewOwner@123"
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_OTP"));
        }
        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner-rec@ragpos.vn",
                                "otp", wrongOtpCandidate,
                                "newPassword", "NewOwner@123",
                                "confirmNewPassword", "NewOwner@123"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_OTP"));

        // Even the real secondOtp is now rejected because challenge was burned after 3 wrong tries.
        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner-rec@ragpos.vn",
                                "otp", secondOtp,
                                "newPassword", "NewOwner@123",
                                "confirmNewPassword", "NewOwner@123"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_OTP"));

        // Issue a fresh OTP, test password reuse rejection does not consume OTP, then succeed.
        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", "owner-rec@ragpos.vn"))))
                .andExpect(status().isOk());
        String thirdOtp = extractLatestLoggedOtp(2);

        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner-rec@ragpos.vn",
                                "otp", thirdOtp,
                                "newPassword", "Owner@123",
                                "confirmNewPassword", "Owner@123"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_REUSE"));

        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner-rec@ragpos.vn",
                                "otp", thirdOtp,
                                "newPassword", "OwnerReset@2026",
                                "confirmNewPassword", "OwnerReset@2026"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").exists());

        // Pre-reset session is immediately revoked, owner account is unlocked, replay fails, and new password logs in.
        mockMvc.perform(get("/api/auth/me").cookie(preResetAccess))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", "owner-rec@ragpos.vn",
                                "otp", thirdOtp,
                                "newPassword", "Another@2026",
                                "confirmNewPassword", "Another@2026"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_OTP"));

        UserEntity reloadedOwner = userRepository.findById(owner.getUserId()).orElseThrow();
        assertThat(reloadedOwner.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(reloadedOwner.getPasswordFailCount()).isZero();
        assertThat(reloadedOwner.getAuthVersion()).isEqualTo(1L);

        loginAndReturnResult(owner.getEmailNormalized(), "OwnerReset@2026");

        List<AuthAuditLogEntity> auditLogs = authAuditLogRepository.findAll();
        assertThat(auditLogs)
                .extracting(AuthAuditLogEntity::getAction)
                .contains("PASSWORD_RECOVERY_REQUEST", "PASSWORD_RECOVERY_RESET");
        assertThat(auditLogs)
                .allSatisfy(log -> assertThat(log.getDetails()).doesNotContainKey("otp"));
    }

    @Test
    void expiredOtpReturnsOtpExpiredAndBurnsChallenge() throws Exception {
        TenantEntity tenant = createActiveTenant("0318300002", "Cửa hàng OTP Hết Hạn");
        UserEntity owner = createUser(
                tenant.getTenantId(),
                RoleCode.OWNER,
                "Chủ Hộ Hết Hạn",
                "owner-exp@ragpos.vn",
                "0904000010",
                "Owner@123",
                UserStatus.ACTIVE,
                false,
                false
        );

        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", owner.getEmailNormalized()))))
                .andExpect(status().isOk());
        String otp = extractLatestLoggedOtp(0);

        RecoveryChallengeEntity challenge = recoveryChallengeRepository
                .findFirstByTenantIdAndUserIdAndUsedAtIsNullOrderByCreatedAtDesc(tenant.getTenantId(), owner.getUserId())
                .orElseThrow();
        challenge.setExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        recoveryChallengeRepository.save(challenge);

        mockMvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "identifier", owner.getEmailNormalized(),
                                "otp", otp,
                                "newPassword", "ExpiredFix@123",
                                "confirmNewPassword", "ExpiredFix@123"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_OTP"));

        RecoveryChallengeEntity burned = recoveryChallengeRepository.findById(challenge.getChallengeId()).orElseThrow();
        assertThat(burned.getUsedAt()).isNotNull();
    }

    @Test
    void concurrentOtpResetAllowsOnlyOneSuccessAndRejectsReplay() throws Exception {
        TenantEntity tenant = createActiveTenant("0318300099", "Cửa hàng Concurrent OTP");
        UserEntity owner = createUser(
                tenant.getTenantId(),
                RoleCode.OWNER,
                "Chủ Hộ Race",
                "owner-race@ragpos.vn",
                "0904999000",
                "Owner@123",
                UserStatus.ACTIVE,
                false,
                false
        );

        mockMvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("identifier", owner.getEmailNormalized()))))
                .andExpect(status().isOk());
        String otp = extractLatestLoggedOtp(0);

        String payload = objectMapper.writeValueAsString(Map.of(
                "identifier", owner.getEmailNormalized(),
                "otp", otp,
                "newPassword", "RaceFixed@123",
                "confirmNewPassword", "RaceFixed@123"
        ));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> resetCall = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/auth/password/reset")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            };
            Future<Integer> first = executor.submit(resetCall);
            Future<Integer> second = executor.submit(resetCall);
            ready.await();
            start.countDown();

            List<Integer> statuses = List.of(first.get(), second.get());
            assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1L);
            assertThat(statuses.stream().filter(s -> s == 400).count()).isEqualTo(1L);
        }
    }

    @Test
    void staffSupportEnforcesRoleHierarchyTenantIsolationUnlockTempPasswordAndPinReset() throws Exception {
        TenantEntity tenantA = createActiveTenant("0318300003", "Cửa hàng Nhân Sự A");
        TenantEntity tenantB = createActiveTenant("0318300004", "Cửa hàng Nhân Sự B");

        UserEntity ownerA = createUser(tenantA.getTenantId(), RoleCode.OWNER, "Chủ Hộ A", "owner-sup@ragpos.vn", "0904000020", "Owner@123", UserStatus.ACTIVE, false, false);
        UserEntity managerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "Quản Lý A", "manager-sup@ragpos.vn", "0904000021", "Manager@123", UserStatus.ACTIVE, false, false);
        UserEntity peerManagerA = createUser(tenantA.getTenantId(), RoleCode.MANAGER, "Quản Lý A2", "manager2-sup@ragpos.vn", "0904000022", "Manager@123", UserStatus.ACTIVE, false, false);
        UserEntity cashierA = createUser(tenantA.getTenantId(), RoleCode.SALES_STAFF, "Thu Ngân A", "cashier-sup@ragpos.vn", "0904000023", "Staff@123", UserStatus.ACTIVE, false, false);
        UserEntity disabledA = createUser(tenantA.getTenantId(), RoleCode.WAREHOUSE_STAFF, "Kho Nghỉ A", "disabled-sup@ragpos.vn", "0904000024", "Staff@123", UserStatus.DISABLED, false, false);
        UserEntity cashierB = createUser(tenantB.getTenantId(), RoleCode.SALES_STAFF, "Thu Ngân B", "cashier-b-sup@ragpos.vn", "0904000025", "Staff@123", UserStatus.ACTIVE, false, false);

        cashierA.setPinHash(secretHasher.hash("246810"));
        cashierA.setPinFailCount(5);
        cashierA.setStatus(UserStatus.LOCKED);
        cashierA.setPasswordFailCount(5);
        cashierA.setLockedUntil(Instant.now().plus(30, ChronoUnit.MINUTES));
        userRepository.save(cashierA);

        Cookie ownerCookie = loginAndReturnResult(ownerA.getEmailNormalized(), "Owner@123").getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        Cookie managerCookie = loginAndReturnResult(managerA.getEmailNormalized(), "Manager@123").getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(ownerCookie).isNotNull();
        assertThat(managerCookie).isNotNull();

        // Unauthenticated & unauthorized checks.
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/unlock"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Manager cannot unlock/reset Owner or peer Manager (BR-FR03-03).
        mockMvc.perform(post("/api/auth/staff/" + ownerA.getUserId() + "/unlock").cookie(managerCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"))
                .andExpect(jsonPath("$.message").value("Bạn không có quyền thực hiện thao tác này trên tài khoản đã chọn."));

        mockMvc.perform(post("/api/auth/staff/" + peerManagerA.getUserId() + "/reset-password")
                        .cookie(managerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "temporaryPassword", "TempPass@123",
                                "confirmTemporaryPassword", "TempPass@123"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));

        // Cross-tenant isolation returns 404.
        mockMvc.perform(post("/api/auth/staff/" + cashierB.getUserId() + "/unlock").cookie(ownerCookie))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STAFF_NOT_FOUND"));

        // Disabled target returns 409 USER_DISABLED.
        mockMvc.perform(post("/api/auth/staff/" + disabledA.getUserId() + "/unlock").cookie(ownerCookie))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_DISABLED"));

        // Manager unlocks SALES_STAFF successfully.
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/unlock").cookie(managerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.pinLocked").value(false));

        UserEntity unlockedCashier = userRepository.findById(cashierA.getUserId()).orElseThrow();
        assertThat(unlockedCashier.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(unlockedCashier.getPasswordFailCount()).isZero();
        assertThat(unlockedCashier.getPinFailCount()).isZero();
        assertThat(unlockedCashier.getLockedUntil()).isNull();

        // Cashier logs in with password and holds an active session, and can also fail without staff.support permission.
        Cookie cashierCookie = loginAndReturnResult(cashierA.getEmailNormalized(), "Staff@123").getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(cashierCookie).isNotNull();

        mockMvc.perform(post("/api/auth/staff/" + disabledA.getUserId() + "/unlock").cookie(cashierCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/reset-password")
                        .cookie(managerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("temporaryPassword", "TempCashier@123"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.confirmTemporaryPassword").exists());

        // Manager resets cashier password -> revokes active cashier session & enforces mustChangePassword.
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/reset-password")
                        .cookie(managerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "temporaryPassword", "TempCashier@123",
                                "confirmTemporaryPassword", "TempCashier@123"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        mockMvc.perform(get("/api/auth/me").cookie(cashierCookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REVOKED"));

        // Cashier logs in with temporary password, receives mustChangePassword=true, then changes password.
        Cookie tempSessionCookie = loginAndReturnResult(cashierA.getEmailNormalized(), "TempCashier@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(tempSessionCookie).isNotNull();

        mockMvc.perform(get("/api/auth/me").cookie(tempSessionCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        // Manager resets cashier PIN -> clears pinHash and forces mustSetupPin=true; Owner resets Manager PIN.
        mockMvc.perform(post("/api/auth/staff/" + cashierA.getUserId() + "/reset-pin").cookie(managerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustSetupPin").value(true))
                .andExpect(jsonPath("$.pinLocked").value(false));

        UserEntity pinResetCashier = userRepository.findById(cashierA.getUserId()).orElseThrow();
        assertThat(pinResetCashier.getPinHash()).isNull();
        assertThat(pinResetCashier.isMustSetupPin()).isTrue();
        assertThat(pinResetCashier.getPinFailCount()).isZero();

        mockMvc.perform(post("/api/auth/pin/setup")
                        .cookie(tempSessionCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pin", "654321", "confirmPin", "654321"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.user.mustSetupPin").value(false));

        // Quick PIN remains blocked while mustChangePassword=true; after password/change and re-login it succeeds.
        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(tempSessionCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userId", cashierA.getUserId().toString(), "pin", "654321"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MUST_CHANGE_PASSWORD"));

        mockMvc.perform(post("/api/auth/password/change")
                        .cookie(tempSessionCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "TempCashier@123",
                                "newPassword", "CashierFinal@123",
                                "confirmNewPassword", "CashierFinal@123"
                        ))))
                .andExpect(status().isOk());

        Cookie cashierFinalCookie = loginAndReturnResult(cashierA.getEmailNormalized(), "CashierFinal@123")
                .getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE);
        assertThat(cashierFinalCookie).isNotNull();

        mockMvc.perform(post("/api/auth/login/pin")
                        .cookie(cashierFinalCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userId", cashierA.getUserId().toString(), "pin", "654321"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.userId").value(cashierA.getUserId().toString()));

        // Owner CAN reset peerManagerA password, while rejecting PIN reset on OWNER if attempted.
        mockMvc.perform(post("/api/auth/staff/" + peerManagerA.getUserId() + "/reset-password")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "temporaryPassword", "TempManager@123",
                                "confirmTemporaryPassword", "TempManager@123"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        mockMvc.perform(post("/api/auth/staff/" + ownerA.getUserId() + "/reset-pin").cookie(ownerCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE_HIERARCHY"));
    }

    @Test
    void recoveryResendCooldownSuppressesImmediateDuplicateOtp() throws Exception {
        TenantEntity tenant = createActiveTenant("0318300088", "Cửa hàng Cooldown");
        UserEntity owner = createUser(
                tenant.getTenantId(),
                RoleCode.OWNER,
                "Chủ Cooldown",
                "owner-cooldown@ragpos.vn",
                "0904888000",
                "Owner@123",
                UserStatus.ACTIVE,
                false,
                false
        );

        Class<?> supportClass = Class.forName("com.ragpos.authentication_service.application.service.PasswordCredentialSupport");
        var ctor = PasswordRecoveryService.class.getConstructor(
                TenantRepository.class,
                RecoveryChallengeRepository.class,
                SecurityPolicyProvider.class,
                SecretHasher.class,
                OtpGenerator.class,
                ObjectProvider.class,
                AuthAuditLogger.class,
                supportClass,
                long.class
        );
        PasswordRecoveryUseCase cooldownService = (PasswordRecoveryUseCase) ctor.newInstance(
                tenantRepository,
                recoveryChallengeRepository,
                securityPolicyProvider,
                secretHasher,
                otpGenerator,
                otpDeliveryPortProvider,
                authAuditLogger,
                applicationContext.getBean(supportClass),
                60L
        );

        cooldownService.requestPasswordRecovery(new PasswordRecoveryUseCase.ForgotPasswordCommand(owner.getEmailNormalized()));
        cooldownService.requestPasswordRecovery(new PasswordRecoveryUseCase.ForgotPasswordCommand(owner.getEmailNormalized()));

        assertThat(otpLogAppender.list).hasSize(1);
        assertThat(recoveryChallengeRepository.findByTenantIdAndUserIdAndUsedAtIsNull(tenant.getTenantId(), owner.getUserId()))
                .hasSize(1);
    }

    private String extractLatestLoggedOtp(int expectedIndex) {
        assertThat(otpLogAppender.list.size()).isGreaterThan(expectedIndex);
        String msg = otpLogAppender.list.get(expectedIndex).getFormattedMessage();
        Matcher matcher = OTP_LOG_PATTERN.matcher(msg);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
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
        tenant.setAddress("123 Nguyễn Trãi, TP.HCM");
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
