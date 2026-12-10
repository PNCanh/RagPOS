package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionResponse;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase.VerifySessionCommand;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    public InternalAuthController(VerifyInternalSessionUseCase verifyInternalSessionUseCase) {
        this.verifyInternalSessionUseCase = verifyInternalSessionUseCase;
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
