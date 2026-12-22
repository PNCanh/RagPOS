package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.out.persistence.SecurityPolicyPersistenceAdapter;
import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RoleRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.adapter.out.security.JjwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class AuthFoundationIntegrationTest {

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RolePermissionRepository rolePermissionRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SecurityPolicyRepository securityPolicyRepository;

    @Autowired
    private AuthAuditLogRepository authAuditLogRepository;

    @Autowired
    private SecurityPolicyProvider securityPolicyProvider;

    @Autowired
    private AuthAuditLogger authAuditLogger;

    @Autowired
    private SecretHasher secretHasher;

    @Autowired
    private TokenHasher tokenHasher;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Test
    void seedsCatalogRolesPermissionsAdminAndDefaultPolicies() {
        assertThat(roleRepository.count()).isEqualTo(5);
        assertThat(permissionRepository.count()).isEqualTo(33);
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.SYSTEM_ADMIN))
                .extracting(rp -> rp.getId().getPermissionCode())
                .containsExactlyInAnyOrder("tenant.manage", "policy.manage", "audit.view.system", "law.access")
                .doesNotContain("report.view", "sales.order.create", "inventory.read");
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.OWNER))
                .hasSize(30)
                .extracting(rp -> rp.getId().getPermissionCode())
                .contains("product.read", "product.manage", "product.export", "customer.manage");
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.MANAGER))
                .hasSize(10)
                .extracting(rp -> rp.getId().getPermissionCode())
                .contains("product.read", "product.manage", "product.export", "customer.manage");
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.SALES_STAFF))
                .extracting(rp -> rp.getId().getPermissionCode())
                .containsExactlyInAnyOrder("sales.order.create", "sales.order.read.own", "sales.return.create",
                        "sales.discount.manage", "law.access");

        assertThat(userRepository.findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode.SYSTEM_ADMIN))
                .isPresent()
                .get()
                .satisfies(admin -> {
                    assertThat(admin.getTenantId()).isNull();
                    assertThat(admin.getEmailNormalized()).isEqualTo("admin@ragpos.test");
                    assertThat(secretHasher.matches("Admin@123456", admin.getPasswordHash())).isTrue();
                });

        assertThat(securityPolicyRepository.count()).isEqualTo(SecurityPolicyDefaults.allDefaults().size());
        SecurityPolicySet loaded = securityPolicyProvider.loadPolicies();
        assertThat(loaded).isEqualTo(SecurityPolicyDefaults.defaultPolicySet());
    }

    @Test
    void redactsSensitiveFieldsInAuditLogs() {
        UUID tenantId = UUID.randomUUID();
        authAuditLogger.log(
                tenantId,
                null,
                null,
                "LOGIN_ATTEMPT",
                "authentication-service",
                AuditResult.FAILED,
                Map.of(
                        "identifier", "owner@example.com",
                        "password", "Secret@123",
                        "otp", "123456",
                        "newPin", "654321",
                        "confirmPin", "654321",
                        "mustSetupPin", true,
                        "pinLocked", false,
                        "nested", Map.of("refreshToken", "raw-refresh-token", "reason", "invalid_credentials")
                )
        );

        List<AuthAuditLogEntity> logs = authAuditLogRepository.findAll();
        AuthAuditLogEntity saved = logs.stream()
                .filter(entry -> tenantId.equals(entry.getTenantId()))
                .findFirst()
                .orElseThrow();
        assertThat(saved.getDetails().get("identifier")).isEqualTo("owner@example.com");
        assertThat(saved.getDetails().get("password")).isEqualTo("[REDACTED]");
        assertThat(saved.getDetails().get("otp")).isEqualTo("[REDACTED]");
        assertThat(saved.getDetails().get("newPin")).isEqualTo("[REDACTED]");
        assertThat(saved.getDetails().get("confirmPin")).isEqualTo("[REDACTED]");
        assertThat(saved.getDetails().get("mustSetupPin")).isEqualTo(true);
        assertThat(saved.getDetails().get("pinLocked")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) saved.getDetails().get("nested");
        assertThat(nested.get("refreshToken")).isEqualTo("[REDACTED]");
        assertThat(nested.get("reason")).isEqualTo("invalid_credentials");
    }

    @Test
    void issuesAndValidatesJwtAndHashesTokensDeterministically() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        var claims = new JwtTokenProvider.AccessTokenClaims(
                userId,
                tenantId,
                RoleCode.OWNER,
                List.of("staff.read", "report.view"),
                sessionId,
                2L,
                1L
        );

        Instant now = Instant.now();
        var issued = jwtTokenProvider.issueAccessToken(claims, now, now.plusSeconds(900));
        var parsed = jwtTokenProvider.parseAndValidate(issued.token());

        assertThat(parsed.userId()).isEqualTo(userId);
        assertThat(parsed.tenantId()).isEqualTo(tenantId);
        assertThat(parsed.role()).isEqualTo(RoleCode.OWNER);
        assertThat(parsed.permissions()).containsExactly("staff.read", "report.view");
        assertThat(parsed.sessionId()).isEqualTo(sessionId);
        assertThat(parsed.userAuthVersion()).isEqualTo(2L);
        assertThat(parsed.tenantAuthVersion()).isEqualTo(1L);

        assertThatThrownBy(() -> jwtTokenProvider.parseAndValidate(issued.token() + "tamper"))
                .isInstanceOf(AuthException.class);

        assertThat(tokenHasher.hash("refresh-token-1")).isEqualTo(tokenHasher.hash("refresh-token-1"));
        assertThat(tokenHasher.hash("refresh-token-1")).isNotEqualTo(tokenHasher.hash("refresh-token-2"));
    }

    @Test
    void rejectsShortJwtSecretAtStartupAndTokensMissingRequiredClaims() {
        AuthProperties badProps = new AuthProperties();
        badProps.getJwt().setSecret("too-short");
        assertThatThrownBy(() -> new JjwtTokenProvider(badProps))
                .isInstanceOf(IllegalStateException.class);

        String missingClaimsToken = Jwts.builder()
                .issuer("ragpos-auth")
                .subject(UUID.randomUUID().toString())
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(Keys.hmacShaKeyFor("test-only-jwt-secret-key-at-least-32-bytes-long".getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();

        assertThatThrownBy(() -> jwtTokenProvider.parseAndValidate(missingClaimsToken))
                .isInstanceOf(AuthException.class)
                .extracting(ex -> ((AuthException) ex).getErrorCode())
                .isEqualTo("INVALID_TOKEN");
    }

    @Test
    void clampsNonPositiveSecurityPoliciesToSafeLowerBounds() {
        SecurityPolicyRepository mockRepo = Mockito.mock(SecurityPolicyRepository.class);
        Mockito.when(mockRepo.findAll()).thenReturn(List.of(
                policyRow(SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES, 0),
                policyRow(SecurityPolicyDefaults.REFRESH_TOKEN_TTL_DAYS, -5),
                policyRow(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, 0),
                policyRow(SecurityPolicyDefaults.OTP_TTL_MINUTES, 0),
                policyRow(SecurityPolicyDefaults.OTP_MAX_ATTEMPTS, -1),
                policyRow(SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, 0),
                policyRow(SecurityPolicyDefaults.PASSWORD_HISTORY_SIZE, -3)
        ));

        SecurityPolicySet loaded = new SecurityPolicyPersistenceAdapter(mockRepo).loadPolicies();
        assertThat(loaded.accessTokenTtlMinutes()).isEqualTo(1);
        assertThat(loaded.refreshTokenTtlDays()).isEqualTo(1);
        assertThat(loaded.maxFailedAttempts()).isEqualTo(1);
        assertThat(loaded.otpTtlMinutes()).isEqualTo(1);
        assertThat(loaded.otpMaxAttempts()).isEqualTo(1);
        assertThat(loaded.passwordMinLength()).isEqualTo(1);
        assertThat(loaded.passwordHistorySize()).isEqualTo(0);
    }

    private SecurityPolicyEntity policyRow(String key, int value) {
        SecurityPolicyEntity entity = new SecurityPolicyEntity();
        entity.setPolicyKey(key);
        entity.setPolicyValue(Map.of("value", value));
        return entity;
    }
}
