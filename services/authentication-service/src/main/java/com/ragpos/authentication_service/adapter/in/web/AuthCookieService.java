package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.configuration.AuthProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Manages HttpOnly authentication cookies and token extraction from incoming requests.
 */
@Component
public class AuthCookieService {

    public static final String ACCESS_TOKEN_COOKIE = "ragpos_access_token";
    public static final String REFRESH_TOKEN_COOKIE = "ragpos_refresh_token";
    private static final String BEARER_PREFIX = "Bearer ";

    private final AuthProperties authProperties;

    public AuthCookieService(AuthProperties authProperties) {
        this.authProperties = authProperties;
    }

    public void addAuthCookies(HttpServletResponse response, AuthenticatedSessionResult session) {
        ResponseCookie accessCookie = buildCookie(
                ACCESS_TOKEN_COOKIE,
                session.accessToken(),
                "/",
                session.accessTokenMaxAgeSeconds()
        );
        ResponseCookie refreshCookie = buildCookie(
                REFRESH_TOKEN_COOKIE,
                session.refreshToken(),
                "/api/auth",
                session.refreshTokenMaxAgeSeconds()
        );
        response.addHeader(HttpHeaders.SET_COOKIE, accessCookie.toString());
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie.toString());
    }

    public void clearAuthCookies(HttpServletResponse response) {
        ResponseCookie clearedAccess = buildCookie(ACCESS_TOKEN_COOKIE, "", "/", 0L);
        ResponseCookie clearedRefresh = buildCookie(REFRESH_TOKEN_COOKIE, "", "/api/auth", 0L);
        response.addHeader(HttpHeaders.SET_COOKIE, clearedAccess.toString());
        response.addHeader(HttpHeaders.SET_COOKIE, clearedRefresh.toString());
    }

    public Optional<String> extractAccessToken(HttpServletRequest request) {
        Optional<String> fromCookie = readCookie(request, ACCESS_TOKEN_COOKIE);
        if (fromCookie.isPresent()) {
            return fromCookie;
        }
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            String token = authorization.substring(BEARER_PREFIX.length()).trim();
            if (!token.isEmpty()) {
                return Optional.of(token);
            }
        }
        return Optional.empty();
    }

    public Optional<String> extractRefreshToken(HttpServletRequest request) {
        return readCookie(request, REFRESH_TOKEN_COOKIE);
    }

    private Optional<String> readCookie(HttpServletRequest request, String cookieName) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank()) {
                    return Optional.of(value.trim());
                }
            }
        }
        return Optional.empty();
    }

    private ResponseCookie buildCookie(String name, String value, String path, long maxAgeSeconds) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(authProperties.getCookie().isSecure())
                .sameSite(authProperties.getCookie().getSameSite())
                .path(path)
                .maxAge(maxAgeSeconds)
                .build();
    }
}
