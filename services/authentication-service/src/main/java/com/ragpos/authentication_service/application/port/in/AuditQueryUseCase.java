package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.AuditResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Use case for browsing {@code auth_audit_logs}: system-wide with {@code audit.view.system},
 * otherwise limited to the caller's tenant with {@code audit.view.tenant}.
 */
public interface AuditQueryUseCase {

    AuditPage query(AuditQuery query);

    record AuditQuery(
            String rawAccessToken,
            UUID tenantId,
            String action,
            AuditResult result,
            int page,
            int size
    ) {
    }

    record AuditEntryView(
            UUID auditId,
            UUID tenantId,
            UUID actorUserId,
            String actorName,
            UUID targetUserId,
            String targetName,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details,
            Instant occurredAt
    ) {
    }

    record AuditPage(List<AuditEntryView> items, int page, int size, long totalElements, boolean systemScope) {
    }
}
