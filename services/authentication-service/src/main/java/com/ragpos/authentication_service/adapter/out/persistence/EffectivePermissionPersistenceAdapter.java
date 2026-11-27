package com.ragpos.authentication_service.adapter.out.persistence;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Resolves EffectivePermissions = (role_permissions U user_permissions[ALLOW]) \ user_permissions[DENY].
 */
@Component
public class EffectivePermissionPersistenceAdapter implements EffectivePermissionResolver {

    private final RolePermissionRepository rolePermissionRepository;
    private final UserPermissionRepository userPermissionRepository;

    public EffectivePermissionPersistenceAdapter(
            RolePermissionRepository rolePermissionRepository,
            UserPermissionRepository userPermissionRepository
    ) {
        this.rolePermissionRepository = rolePermissionRepository;
        this.userPermissionRepository = userPermissionRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> resolvePermissions(UUID tenantId, UUID userId, RoleCode roleCode) {
        Set<String> effective = new TreeSet<>();
        for (RolePermissionEntity rolePermission : rolePermissionRepository.findByIdRoleCode(roleCode)) {
            effective.add(rolePermission.getId().getPermissionCode());
        }

        if (tenantId == null || userId == null) {
            return List.copyOf(effective);
        }

        List<UserPermissionEntity> overrides = userPermissionRepository.findByIdTenantIdAndIdUserId(tenantId, userId);
        for (UserPermissionEntity override : overrides) {
            if (override.getEffect() == PermissionEffect.ALLOW) {
                effective.add(override.getId().getPermissionCode());
            }
        }
        // Apply DENY after ALLOW so explicit DENY always takes precedence.
        for (UserPermissionEntity override : overrides) {
            if (override.getEffect() == PermissionEffect.DENY) {
                effective.remove(override.getId().getPermissionCode());
            }
        }
        return List.copyOf(effective);
    }
}
