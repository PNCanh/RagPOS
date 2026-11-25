package com.ragpos.authentication_service.application.port.out;

import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

/**
 * Resolves effective permission codes by combining role defaults with user-level ALLOW/DENY overrides.
 */
public interface EffectivePermissionResolver {

    List<String> resolvePermissions(UUID tenantId, UUID userId, RoleCode roleCode);
}
