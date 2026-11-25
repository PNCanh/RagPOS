package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.AuthSessionResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.LoginRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.MessageResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.RegisterRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.RegisterResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.UserProfileResponse;
import com.ragpos.authentication_service.application.port.in.AuthenticatePasswordUseCase;
import com.ragpos.authentication_service.application.port.in.AuthenticatePasswordUseCase.LoginPasswordCommand;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerCommand;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerResult;
import com.ragpos.authentication_service.application.port.in.SessionManagementUseCase;
import com.ragpos.authentication_service.domain.model.AuthException;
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

/**
 * Exposes public registration, password authentication, refresh rotation, logout, and session profile endpoints.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final RegisterOwnerUseCase registerOwnerUseCase;
    private final AuthenticatePasswordUseCase authenticatePasswordUseCase;
    private final SessionManagementUseCase sessionManagementUseCase;
    private final AuthCookieService authCookieService;

    public AuthController(
            RegisterOwnerUseCase registerOwnerUseCase,
            AuthenticatePasswordUseCase authenticatePasswordUseCase,
            SessionManagementUseCase sessionManagementUseCase,
            AuthCookieService authCookieService
    ) {
        this.registerOwnerUseCase = registerOwnerUseCase;
        this.authenticatePasswordUseCase = authenticatePasswordUseCase;
        this.sessionManagementUseCase = sessionManagementUseCase;
        this.authCookieService = authCookieService;
    }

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

    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> me(HttpServletRequest request) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        AuthenticatedUserView currentUser = sessionManagementUseCase.getCurrentUser(rawAccessToken);
        return ResponseEntity.ok(UserProfileResponse.from(currentUser));
    }
}
