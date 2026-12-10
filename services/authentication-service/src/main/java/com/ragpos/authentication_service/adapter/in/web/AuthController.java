package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.AuthSessionResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.ChangePasswordRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.ForgotPasswordRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.LoginRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.MessageResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.PinLoginRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.PinSetupResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.PosStaffResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.RegisterRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.RegisterResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.ResetPasswordRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.SetupPinRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UserProfileResponse;
import com.ragpos.authentication_service.application.port.in.AuthenticatePasswordUseCase;
import com.ragpos.authentication_service.application.port.in.AuthenticatePasswordUseCase.LoginPasswordCommand;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.ChangePasswordUseCase;
import com.ragpos.authentication_service.application.port.in.ChangePasswordUseCase.ChangePasswordCommand;
import com.ragpos.authentication_service.application.port.in.PasswordRecoveryUseCase;
import com.ragpos.authentication_service.application.port.in.PasswordRecoveryUseCase.ForgotPasswordCommand;
import com.ragpos.authentication_service.application.port.in.PasswordRecoveryUseCase.ResetPasswordCommand;
import com.ragpos.authentication_service.application.port.in.PinAuthenticationUseCase;
import com.ragpos.authentication_service.application.port.in.PinAuthenticationUseCase.LoginPinCommand;
import com.ragpos.authentication_service.application.port.in.PinAuthenticationUseCase.SetupPinCommand;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerCommand;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerResult;
import com.ragpos.authentication_service.application.port.in.SessionManagementUseCase;
import com.ragpos.authentication_service.domain.model.AuthException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Exposes registration, password and Quick PIN authentication, password recovery/change, refresh rotation, logout, and profile endpoints.
 */
@Tag(
        name = "Authentication",
        description = "Đăng ký chủ hộ, đăng nhập mật khẩu/PIN, đổi và khôi phục mật khẩu, làm mới phiên và hồ sơ cá nhân"
)
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final RegisterOwnerUseCase registerOwnerUseCase;
    private final AuthenticatePasswordUseCase authenticatePasswordUseCase;
    private final PinAuthenticationUseCase pinAuthenticationUseCase;
    private final ChangePasswordUseCase changePasswordUseCase;
    private final PasswordRecoveryUseCase passwordRecoveryUseCase;
    private final SessionManagementUseCase sessionManagementUseCase;
    private final AuthCookieService authCookieService;

    public AuthController(
            RegisterOwnerUseCase registerOwnerUseCase,
            AuthenticatePasswordUseCase authenticatePasswordUseCase,
            PinAuthenticationUseCase pinAuthenticationUseCase,
            ChangePasswordUseCase changePasswordUseCase,
            PasswordRecoveryUseCase passwordRecoveryUseCase,
            SessionManagementUseCase sessionManagementUseCase,
            AuthCookieService authCookieService
    ) {
        this.registerOwnerUseCase = registerOwnerUseCase;
        this.authenticatePasswordUseCase = authenticatePasswordUseCase;
        this.pinAuthenticationUseCase = pinAuthenticationUseCase;
        this.changePasswordUseCase = changePasswordUseCase;
        this.passwordRecoveryUseCase = passwordRecoveryUseCase;
        this.sessionManagementUseCase = sessionManagementUseCase;
        this.authCookieService = authCookieService;
    }

    @Operation(summary = "Đăng ký tài khoản chủ hộ kinh doanh mới (trạng thái chờ duyệt)")
    @SecurityRequirements
    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request) {
        RegisterOwnerResult result = registerOwnerUseCase.registerOwner(new RegisterOwnerCommand(
                request.businessName(),
                request.fullName(),
                request.phone(),
                request.email(),
                request.taxCode(),
                request.address(),
                request.password(),
                request.confirmPassword()
        ));
        return ResponseEntity.status(HttpStatus.CREATED).body(RegisterResponse.from(result));
    }

    @Operation(summary = "Đăng nhập bằng mật khẩu (email hoặc số điện thoại)")
    @SecurityRequirements
    @PostMapping("/login")
    public ResponseEntity<AuthSessionResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletResponse response
    ) {
        AuthenticatedSessionResult result = authenticatePasswordUseCase.loginWithPassword(new LoginPasswordCommand(
                request.tenantCode(),
                request.identifier(),
                request.password()
        ));
        authCookieService.addAuthCookies(response, result);
        return ResponseEntity.ok(AuthSessionResponse.from(result));
    }

    @Operation(summary = "Làm mới phiên đăng nhập bằng HttpOnly refresh token")
    @SecurityRequirements
    @PostMapping("/refresh")
    public ResponseEntity<AuthSessionResponse> refresh(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String rawRefreshToken = authCookieService.extractRefreshToken(request).orElse(null);
        try {
            AuthenticatedSessionResult result = sessionManagementUseCase.refreshSession(rawRefreshToken);
            authCookieService.addAuthCookies(response, result);
            return ResponseEntity.ok(AuthSessionResponse.from(result));
        } catch (AuthException ex) {
            authCookieService.clearAuthCookies(response);
            throw ex;
        }
    }

    @Operation(summary = "Đăng xuất phiên hiện tại và xóa auth cookies")
    @PostMapping("/logout")
    public ResponseEntity<MessageResponse> logout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String rawRefreshToken = authCookieService.extractRefreshToken(request).orElse(null);
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        sessionManagementUseCase.logout(rawRefreshToken, rawAccessToken);
        authCookieService.clearAuthCookies(response);
        return ResponseEntity.ok(new MessageResponse("Đăng xuất thành công."));
    }

    @Operation(summary = "Lấy hồ sơ người dùng đang đăng nhập và danh sách quyền hiệu lực")
    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> me(HttpServletRequest request) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        AuthenticatedUserView currentUser = sessionManagementUseCase.getCurrentUser(rawAccessToken);
        return ResponseEntity.ok(UserProfileResponse.from(currentUser));
    }

    @Operation(summary = "Liệt kê nhân sự POS trong hộ kinh doanh để chọn đăng nhập nhanh bằng PIN")
    @GetMapping("/pos/staff")
    public ResponseEntity<List<PosStaffResponse>> posStaff(HttpServletRequest request) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        List<PosStaffResponse> staff = pinAuthenticationUseCase.listPosStaff(rawAccessToken)
                .stream()
                .map(PosStaffResponse::from)
                .toList();
        return ResponseEntity.ok(staff);
    }

    @Operation(summary = "Thiết lập mã PIN cá nhân 4-6 chữ số cho tài khoản đang đăng nhập")
    @PostMapping("/pin/setup")
    public ResponseEntity<PinSetupResponse> setupPin(
            @Valid @RequestBody SetupPinRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        AuthenticatedUserView updatedUser = pinAuthenticationUseCase.setupPin(new SetupPinCommand(
                rawAccessToken,
                body.pin(),
                body.confirmPin()
        ));
        return ResponseEntity.ok(new PinSetupResponse(
                "Thiết lập mã PIN cá nhân thành công.",
                UserProfileResponse.from(updatedUser)
        ));
    }

    @Operation(summary = "Đăng nhập nhanh (Quick PIN) chuyển ca POS bằng mã PIN cá nhân")
    @PostMapping("/login/pin")
    public ResponseEntity<AuthSessionResponse> loginWithPin(
            @Valid @RequestBody PinLoginRequest body,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        AuthenticatedSessionResult result = pinAuthenticationUseCase.loginWithPin(new LoginPinCommand(
                rawAccessToken,
                body.tenantId(),
                body.userId(),
                body.pin()
        ));
        authCookieService.addAuthCookies(response, result);
        return ResponseEntity.ok(AuthSessionResponse.from(result));
    }

    @Operation(summary = "Đổi mật khẩu cá nhân và thu hồi toàn bộ phiên cũ")
    @PostMapping("/password/change")
    public ResponseEntity<MessageResponse> changePassword(
            @Valid @RequestBody ChangePasswordRequest body,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        changePasswordUseCase.changePassword(new ChangePasswordCommand(
                rawAccessToken,
                body.currentPassword(),
                body.newPassword(),
                body.confirmNewPassword()
        ));
        authCookieService.clearAuthCookies(response);
        return ResponseEntity.ok(new MessageResponse(
                "Đổi mật khẩu thành công. Vui lòng đăng nhập lại bằng mật khẩu mới."
        ));
    }

    @Operation(summary = "Yêu cầu gửi mã OTP khôi phục mật khẩu cho tài khoản chủ hộ")
    @SecurityRequirements
    @PostMapping("/password/forgot")
    public ResponseEntity<MessageResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest body) {
        passwordRecoveryUseCase.requestPasswordRecovery(new ForgotPasswordCommand(body.identifier()));
        return ResponseEntity.ok(new MessageResponse(
                "Nếu thông tin hợp lệ và thuộc tài khoản chủ hộ, mã OTP khôi phục đã được tạo. Vui lòng kiểm tra log OTP trên hệ thống."
        ));
    }

    @Operation(summary = "Đặt lại mật khẩu chủ hộ bằng mã OTP khôi phục")
    @SecurityRequirements
    @PostMapping("/password/reset")
    public ResponseEntity<MessageResponse> resetPassword(
            @Valid @RequestBody ResetPasswordRequest body,
            HttpServletResponse response
    ) {
        passwordRecoveryUseCase.resetPasswordWithOtp(new ResetPasswordCommand(
                body.identifier(),
                body.otp(),
                body.newPassword(),
                body.confirmNewPassword()
        ));
        authCookieService.clearAuthCookies(response);
        return ResponseEntity.ok(new MessageResponse(
                "Đặt lại mật khẩu thành công. Vui lòng đăng nhập lại bằng mật khẩu mới."
        ));
    }
}
