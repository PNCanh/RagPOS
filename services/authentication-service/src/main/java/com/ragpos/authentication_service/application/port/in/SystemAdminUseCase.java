package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SYSTEM_ADMIN platform operations: tenant governance, security policies, and system audit logs.
 */
public interface SystemAdminUseCase {

    List<TenantSummaryView> listTenants(String rawAccessToken, TenantStatus statusFilter, String search);

    TenantSummaryView updateTenant(UpdateTenantCommand command);

    TenantSummaryView approveTenant(String rawAccessToken, UUID tenantId, Instant serviceExpiresAt);

    TenantSummaryView lockTenant(String rawAccessToken, UUID tenantId);

    TenantSummaryView unlockTenant(String rawAccessToken, UUID tenantId, Instant serviceExpiresAt);

    SecurityPoliciesView getSecurityPolicies(String rawAccessToken);

    SecurityPoliciesView updateSecurityPolicies(String rawAccessToken, Map<String, Object> updates);

    AuditLogPageView queryAuditLogs(AuditLogQuery query);

    record UpdateTenantCommand(
            String rawAccessToken,
            UUID tenantId,
            String businessName,
            String phone,
            String address,
            String timeZone,
            String currency,
            Instant serviceExpiresAt,
            boolean clearServiceExpiresAt
    ) {
    }

    record TenantSummaryView(
            UUID tenantId,
            String businessName,
            String taxCode,
            String phone,
            String address,
            TenantStatus status,
            String timeZone,
            String currency,
            Instant serviceExpiresAt,
            long authVersion,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    record SecurityPolicyEntryView(
            String policyKey,
            Object value,
            UUID modifiedBy,
            Instant updatedAt
    ) {
    }

    record SecurityPoliciesView(
            SecurityPolicySet effective,
            List<SecurityPolicyEntryView> entries
    ) {
    }

    record AuditLogQuery(
            String rawAccessToken,
            UUID tenantId,
            UUID actorUserId,
            String action,
            AuditResult result,
            Instant from,
            Instant to,
            int page,
            int size
    ) {
    }

    record AuditLogEntryView(
            UUID auditId,
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details,
            Instant occurredAt
    ) {
    }

    record AuditLogPageView(
            List<AuditLogEntryView> items,
            int page,
            int size,
            long totalElements,
            int totalPages
    ) {
    }
}
