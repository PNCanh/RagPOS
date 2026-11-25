package com.ragpos.authentication_service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RoleRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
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
        assertThat(permissionRepository.count()).isEqualTo(28);
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.SYSTEM_ADMIN))
                .extracting(rp -> rp.getId().getPermissionCode())
                .containsExactlyInAnyOrder("tenant.manage", "policy.manage", "audit.view.system", "law.access")
                .doesNotContain("report.view", "sales.order.create", "inventory.read");
        assertThat(rolePermissionRepository.findByIdRoleCode(RoleCode.OWNER)).hasSize(25);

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
}
