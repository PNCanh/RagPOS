package com.ragpos.authentication_service.application.port.out;

import com.ragpos.authentication_service.domain.model.AuditResult;

import java.util.Map;
import java.util.UUID;

/**
 * Records immutable authentication and authorization audit events.
 */
public interface AuthAuditLogger {

    void log(
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details
    );

    void logWithinTransaction(
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details
    );
}
