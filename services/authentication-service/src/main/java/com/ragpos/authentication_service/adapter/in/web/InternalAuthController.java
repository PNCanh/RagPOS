package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.InternalVerifySessionResponse;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase.VerifySessionCommand;
import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.AuthException;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Internal-only authentication verification endpoints for api-gateway.
 * Must NEVER be exposed publicly through api-gateway routes.
 */
@RestController
@RequestMapping("/internal/auth")
public class InternalAuthController {

    public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

    private final VerifyInternalSessionUseCase verifyInternalSessionUseCase;
    private final AuthProperties authProperties;

    public InternalAuthController(
            VerifyInternalSessionUseCase verifyInternalSessionUseCase,
            AuthProperties authProperties
    ) {
        this.verifyInternalSessionUseCase = verifyInternalSessionUseCase;
        this.authProperties = authProperties;
    }

    @PostMapping("/verify-session")
    public ResponseEntity<InternalVerifySessionResponse> verifySession(
            @RequestHeader(name = INTERNAL_SECRET_HEADER, required = false) String providedSecret,
            @Valid @RequestBody InternalVerifySessionRequest body
    ) {
        requireValidInternalSecret(providedSecret);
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

    private void requireValidInternalSecret(String providedSecret) {
        String expected = authProperties.getInternal().getSecret();
        if (expected == null || expected.isBlank() || providedSecret == null || providedSecret.isBlank()) {
            throw AuthException.unauthorized("INVALID_INTERNAL_SECRET", "Thiếu hoặc sai mã xác thực nội bộ.");
        }
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSecret.getBytes(StandardCharsets.UTF_8)
        );
        if (!matched) {
            throw AuthException.unauthorized("INVALID_INTERNAL_SECRET", "Thiếu hoặc sai mã xác thực nội bộ.");
        }
    }
}
