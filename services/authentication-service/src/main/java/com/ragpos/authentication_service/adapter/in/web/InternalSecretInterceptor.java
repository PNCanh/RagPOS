package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.AuthException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Enforces {@code X-Internal-Secret} authentication on {@code /internal/**} routes
 * before Spring MVC deserializes or validates request bodies.
 */
@Component
public class InternalSecretInterceptor implements HandlerInterceptor {

    public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

    private final AuthProperties authProperties;

    public InternalSecretInterceptor(AuthProperties authProperties) {
        this.authProperties = authProperties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String expected = authProperties.getInternal().getSecret();
        String providedSecret = request.getHeader(INTERNAL_SECRET_HEADER);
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
        return true;
    }
}
