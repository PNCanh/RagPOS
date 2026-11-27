package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.StaffResetPasswordRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.StaffSupportResponse;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase.ResetStaffPasswordCommand;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase.StaffSupportResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Staff account support endpoints for FR03/UC05 (unlock, temporary password reset, PIN reset).
 */
@RestController
@RequestMapping("/api/auth/staff")
public class StaffSupportController {

    private final StaffSupportUseCase staffSupportUseCase;
    private final AuthCookieService authCookieService;

    public StaffSupportController(
            StaffSupportUseCase staffSupportUseCase,
            AuthCookieService authCookieService
    ) {
        this.staffSupportUseCase = staffSupportUseCase;
        this.authCookieService = authCookieService;
    }

    @PostMapping("/{userId}/unlock")
    public ResponseEntity<StaffSupportResponse> unlockStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffSupportResult result = staffSupportUseCase.unlockStaff(rawAccessToken, userId);
        return ResponseEntity.ok(StaffSupportResponse.from(result));
    }

    @PostMapping("/{userId}/reset-password")
    public ResponseEntity<StaffSupportResponse> resetStaffPassword(
            @PathVariable UUID userId,
            @Valid @RequestBody StaffResetPasswordRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffSupportResult result = staffSupportUseCase.resetStaffPassword(new ResetStaffPasswordCommand(
                rawAccessToken,
                userId,
                body.temporaryPassword(),
                body.confirmTemporaryPassword()
        ));
        return ResponseEntity.ok(StaffSupportResponse.from(result));
    }

    @PostMapping("/{userId}/reset-pin")
    public ResponseEntity<StaffSupportResponse> resetStaffPin(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffSupportResult result = staffSupportUseCase.resetStaffPin(rawAccessToken, userId);
        return ResponseEntity.ok(StaffSupportResponse.from(result));
    }
}
