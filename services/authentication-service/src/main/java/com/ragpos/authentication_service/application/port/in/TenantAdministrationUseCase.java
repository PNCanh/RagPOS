package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Use case for FR01 system administration of tenants (hộ kinh doanh): list, approve, lock, unlock and extend service.
 */
public interface TenantAdministrationUseCase {

    List<TenantAdminView> listTenants(String rawAccessToken, TenantStatus status);

    TenantAdminView approveTenant(String rawAccessToken, UUID tenantId);

    TenantAdminView lockTenant(String rawAccessToken, UUID tenantId);

    TenantAdminView unlockTenant(String rawAccessToken, UUID tenantId);

    TenantAdminView extendTenant(String rawAccessToken, UUID tenantId, int months);

    record TenantAdminView(
            UUID tenantId,
            String businessName,
            String taxCode,
            String phone,
            String address,
            TenantStatus status,
            Instant serviceExpiresAt,
            Instant createdAt,
            String ownerName,
            String ownerEmail,
            String ownerPhone
    ) {
    }
}
