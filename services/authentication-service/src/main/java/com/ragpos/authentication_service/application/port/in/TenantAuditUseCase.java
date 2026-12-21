package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogPageView;
import com.ragpos.authentication_service.domain.model.AuditResult;

import java.time.Instant;
import java.util.UUID;

public interface TenantAuditUseCase {

    AuditLogPageView queryTenantAuditLogs(TenantAuditLogQuery query);

    record TenantAuditLogQuery(
            String rawAccessToken,
            UUID actorUserId,
            String action,
            AuditResult result,
            Instant from,
            Instant to,
            int page,
            int size
    ) {
    }
}
