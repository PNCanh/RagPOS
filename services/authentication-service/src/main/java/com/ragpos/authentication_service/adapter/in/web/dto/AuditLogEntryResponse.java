package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogEntryView;
import com.ragpos.authentication_service.domain.model.AuditResult;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record AuditLogEntryResponse(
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
    public static AuditLogEntryResponse from(AuditLogEntryView view) {
        return new AuditLogEntryResponse(
                view.auditId(),
                view.tenantId(),
                view.actorUserId(),
                view.targetUserId(),
                view.action(),
                view.sourceService(),
                view.result(),
                view.details(),
                view.occurredAt()
        );
    }
}
