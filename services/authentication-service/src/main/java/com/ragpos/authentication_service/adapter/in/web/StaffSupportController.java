package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.StaffResetPasswordRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.StaffSupportResponse;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase.ResetStaffPasswordCommand;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase.StaffSupportResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(
        name = "Staff Account Support",
        description = "Hỗ trợ mở khóa, đặt lại mật khẩu tạm và đặt lại mã PIN nhân sự"
)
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

    @Operation(summary = "Mở khóa tài khoản nhân sự đang bị khóa")
    @PostMapping("/{userId}/unlock")
    public ResponseEntity<StaffSupportResponse> unlockStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffSupportResult result = staffSupportUseCase.unlockStaff(rawAccessToken, userId);
        return ResponseEntity.ok(StaffSupportResponse.from(result));
    }

    @Operation(summary = "Đặt lại mật khẩu tạm mới cho nhân sự và buộc đổi khi đăng nhập")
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

    @Operation(summary = "Xóa mã PIN hiện tại và yêu cầu nhân sự thiết lập lại PIN mới")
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
