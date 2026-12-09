package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

/**
 * Internal session verification contract called by api-gateway for immediate revocation checks (BR-FR01-06).
 */
public interface VerifyInternalSessionUseCase {

    VerifySessionResult verifySession(VerifySessionCommand command);

    record VerifySessionCommand(
            UUID sessionId,
            UUID userId,
            UUID tenantId,
            long userAuthVersion,
            Long tenantAuthVersion
    ) {
    }

    record VerifySessionResult(
            boolean valid,
            String reason,
            UUID sessionId,
            UUID userId,
            UUID tenantId,
            RoleCode roleCode,
            List<String> permissions,
            boolean mustChangePassword,
            boolean mustSetupPin
    ) {
        public static VerifySessionResult invalid(String reason) {
            return new VerifySessionResult(false, reason, null, null, null, null, List.of(), false, false);
        }
    }
}
