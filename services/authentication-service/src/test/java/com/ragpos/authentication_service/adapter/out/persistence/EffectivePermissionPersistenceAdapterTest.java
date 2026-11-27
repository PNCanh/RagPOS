package com.ragpos.authentication_service.adapter.out.persistence;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionId;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EffectivePermissionPersistenceAdapterTest {

    @Autowired
    private EffectivePermissionResolver effectivePermissionResolver;

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserPermissionRepository userPermissionRepository;

    @Autowired
    private SecretHasher secretHasher;

    @Test
    void combinesRoleDefaultsWithAllowAndPrioritizesDenyOverrides() {
        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName("Cửa hàng Minh An");
        tenant.setTaxCode("0319988776");
        tenant.setPhone("0909111222");
        tenant.setAddress("123 Nguyễn Trãi, TP.HCM");
        tenant.setStatus(TenantStatus.ACTIVE);
        TenantEntity savedTenant = tenantRepository.save(tenant);

        UserEntity grantor = createUser(savedTenant.getTenantId(), RoleCode.OWNER, "owner-perm@ragpos.test", "0909111223");
        UserEntity manager = createUser(savedTenant.getTenantId(), RoleCode.MANAGER, "manager-perm@ragpos.test", "0909111224");

        // Grant report.view (ALLOW) and inventory.read (ALLOW), while explicitly denying sales.order.create (role default)
        saveOverride(savedTenant.getTenantId(), manager.getUserId(), "report.view", PermissionEffect.ALLOW, grantor.getUserId());
        saveOverride(savedTenant.getTenantId(), manager.getUserId(), "inventory.read", PermissionEffect.ALLOW, grantor.getUserId());
        saveOverride(savedTenant.getTenantId(), manager.getUserId(), "sales.order.create", PermissionEffect.DENY, grantor.getUserId());

        List<String> resolved = effectivePermissionResolver.resolvePermissions(
                savedTenant.getTenantId(),
                manager.getUserId(),
                RoleCode.MANAGER
        );

        assertThat(resolved)
                .contains("staff.read", "staff.support", "law.access", "report.view", "inventory.read")
                .doesNotContain("sales.order.create", "report.export");
    }

    @Test
    void resolvesSystemAdminPermissionsWithoutTenant() {
        List<String> adminPermissions = effectivePermissionResolver.resolvePermissions(
                null,
                UUID.randomUUID(),
                RoleCode.SYSTEM_ADMIN
        );

        assertThat(adminPermissions).containsExactly("audit.view.system", "law.access", "policy.manage", "tenant.manage");
    }

    private UserEntity createUser(UUID tenantId, RoleCode roleCode, String email, String phone) {
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setRoleCode(roleCode);
        user.setFullName("Test " + roleCode.name());
        user.setEmailNormalized(email);
        user.setPhoneNormalized(phone);
        user.setPasswordHash(secretHasher.hash("Secret@123"));
        user.setStatus(UserStatus.ACTIVE);
        return userRepository.save(user);
    }

    private void saveOverride(UUID tenantId, UUID userId, String permissionCode, PermissionEffect effect, UUID grantedBy) {
        UserPermissionEntity override = new UserPermissionEntity();
        override.setId(new UserPermissionId(tenantId, userId, permissionCode));
        override.setEffect(effect);
        override.setGrantedBy(grantedBy);
        userPermissionRepository.save(override);
    }
}
