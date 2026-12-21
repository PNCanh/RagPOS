package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionResponse;
import com.ragpos.authentication_service.application.port.in.TenantApproverQueryUseCase;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase.VerifySessionCommand;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Internal-only authentication verification endpoints for api-gateway.
 * Must NEVER be exposed publicly through api-gateway routes.
 */
@Hidden
@RestController
@RequestMapping("/internal/auth")
public class InternalAuthController {

    public static final String INTERNAL_SECRET_HEADER = InternalSecretInterceptor.INTERNAL_SECRET_HEADER;

    private final VerifyInternalSessionUseCase verifyInternalSessionUseCase;
    private final TenantApproverQueryUseCase tenantApproverQueryUseCase;

    public InternalAuthController(
            VerifyInternalSessionUseCase verifyInternalSessionUseCase,
            TenantApproverQueryUseCase tenantApproverQueryUseCase
    ) {
        this.verifyInternalSessionUseCase = verifyInternalSessionUseCase;
        this.tenantApproverQueryUseCase = tenantApproverQueryUseCase;
    }

    /** Inventory asks this before an Owner's count mismatch becomes an adjustment someone else must approve. */
    @GetMapping("/tenants/{tenantId}/has-other-approver")
    public Map<String, Boolean> hasOtherApprover(
            @PathVariable UUID tenantId,
            @RequestParam String permission,
            @RequestParam UUID excludeUserId
    ) {
        return Map.of("hasOtherApprover", tenantApproverQueryUseCase.hasOtherApprover(tenantId, permission, excludeUserId));
    }

    @PostMapping("/verify-session")
    public ResponseEntity<InternalVerifySessionResponse> verifySession(
            @Valid @RequestBody InternalVerifySessionRequest body
    ) {
        InternalVerifySessionResponse response = InternalVerifySessionResponse.from(
                verifyInternalSessionUseCase.verifySession(new VerifySessionCommand(
                        body.sessionId(),
                        body.userId(),
                        body.tenantId(),
                        body.userAuthVersion(),
                        body.tenantAuthVersion()
                ))
        );
        return ResponseEntity.ok(response);
    }
}
