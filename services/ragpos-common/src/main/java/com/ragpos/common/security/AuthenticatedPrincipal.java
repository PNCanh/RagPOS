package com.ragpos.common.security;

import java.util.List;
import java.util.UUID;

/**
 * Identity attached to the current request after the JWT or internal-token filter accepted it.
 * For service-to-service calls {@code internal} is true and the tenant comes from the X-Tenant-Id header.
 */
public record AuthenticatedPrincipal(
        UUID userId,
        UUID tenantId,
        String role,
        List<String> permissions,
        UUID sessionId,
        boolean internal,
        String sourceService
) {
    public static final String REQUEST_ATTRIBUTE = AuthenticatedPrincipal.class.getName();

    public boolean hasPermission(String permissionCode) {
        return internal || (permissions != null && permissions.contains(permissionCode));
    }

    public void requireService(String expected) {
        if (!internal || !expected.equals(sourceService)) {
            throw DomainExceptionSupport.forbidden("SERVICE_FORBIDDEN", "Dịch vụ không có quyền truy cập.");
        }
    }

    public boolean isSystemAdmin() {
        return "SYSTEM_ADMIN".equals(role);
    }

    /** Tenant-scoped callers must have a tenant; system admins and internal calls without a tenant header do not. */
    public UUID requireTenantId() {
        if (tenantId == null) {
            throw DomainExceptionSupport.forbidden("TENANT_REQUIRED", "Yêu cầu phải thuộc một hộ kinh doanh.");
        }
        return tenantId;
    }
}
