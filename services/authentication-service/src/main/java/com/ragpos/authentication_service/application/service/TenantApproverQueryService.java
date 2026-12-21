package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.TenantApproverQueryUseCase;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class TenantApproverQueryService implements TenantApproverQueryUseCase {

    private final UserRepository userRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;

    public TenantApproverQueryService(UserRepository userRepository, EffectivePermissionResolver effectivePermissionResolver) {
        this.userRepository = userRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOtherApprover(UUID tenantId, String permission, UUID excludeUserId) {
        return userRepository.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .filter(user -> user.getStatus() == UserStatus.ACTIVE
                        && user.getRoleCode() == RoleCode.OWNER
                        && !user.getUserId().equals(excludeUserId))
                .anyMatch(user -> effectivePermissionResolver
                        .resolvePermissions(tenantId, user.getUserId(), user.getRoleCode())
                        .contains(permission));
    }
}
