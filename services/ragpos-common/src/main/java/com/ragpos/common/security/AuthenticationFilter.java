package com.ragpos.common.security;

import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.common.web.DomainException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Authenticates every request that is not public and, when {@code ragpos.security.include-paths} is set,
 * matches one of those patterns (other paths pass through untouched for the service's own security):
 * <ul>
 *   <li>{@code /internal/**}: requires header {@code X-Internal-Token}; tenant and actor come from
 *       {@code X-Tenant-Id} / {@code X-Actor-User-Id}, caller name from {@code X-Source-Service}.</li>
 *   <li>everything else: requires a valid access token in the {@code ragpos_access_token} cookie or a Bearer header;
 *       when a {@link RemoteSessionVerifier} is present the session is also confirmed with authentication-service.</li>
 * </ul>
 * The resulting {@link AuthenticatedPrincipal} is stored as a request attribute.
 */
public class AuthenticationFilter extends OncePerRequestFilter {

    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    public static final String TENANT_HEADER = "X-Tenant-Id";
    public static final String ACTOR_HEADER = "X-Actor-User-Id";
    public static final String SOURCE_SERVICE_HEADER = "X-Source-Service";

    private final SecurityProperties properties;
    private final JwtVerifier jwtVerifier;
    private final ObjectMapper objectMapper;
    private final RemoteSessionVerifier remoteSessionVerifier;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public AuthenticationFilter(SecurityProperties properties, JwtVerifier jwtVerifier, ObjectMapper objectMapper) {
        this(properties, jwtVerifier, objectMapper, null);
    }

    /** @param remoteSessionVerifier null means local JWT verification only. */
    public AuthenticationFilter(SecurityProperties properties, JwtVerifier jwtVerifier, ObjectMapper objectMapper,
                                RemoteSessionVerifier remoteSessionVerifier) {
        this.properties = properties;
        this.jwtVerifier = jwtVerifier;
        this.objectMapper = objectMapper;
        this.remoteSessionVerifier = remoteSessionVerifier;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Match the application path after decoding and stripping matrix parameters, as MVC does.
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (!isIncluded(path) || isPublic(path) || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        try {
            AuthenticatedPrincipal principal = path.startsWith("/internal/")
                    ? authenticateInternal(request)
                    : authenticateUser(request);
            request.setAttribute(AuthenticatedPrincipal.REQUEST_ATTRIBUTE, principal);
            chain.doFilter(request, response);
        } catch (DomainException ex) {
            writeError(response, ex);
        }
    }

    private boolean isIncluded(String path) {
        List<String> include = properties.getIncludePaths();
        return include == null || include.isEmpty() || include.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private AuthenticatedPrincipal authenticateUser(HttpServletRequest request) {
        JwtVerifier.VerifiedToken token = jwtVerifier.verifyToken(extractAccessToken(request));
        if (remoteSessionVerifier != null) {
            remoteSessionVerifier.verify(token);
        }
        return token.principal();
    }

    private boolean isPublic(String path) {
        return properties.getPublicPaths().stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private AuthenticatedPrincipal authenticateInternal(HttpServletRequest request) {
        String expected = properties.getInternalSecret();
        String provided = request.getHeader(INTERNAL_TOKEN_HEADER);
        if (expected == null || expected.isBlank() || provided == null || !constantTimeEquals(expected, provided)) {
            throw DomainException.unauthorized("INVALID_INTERNAL_TOKEN", "Yêu cầu nội bộ không được xác thực.");
        }
        UUID tenantId = parseUuid(request.getHeader(TENANT_HEADER));
        UUID actorId = parseUuid(request.getHeader(ACTOR_HEADER));
        String source = request.getHeader(SOURCE_SERVICE_HEADER);
        return new AuthenticatedPrincipal(actorId, tenantId, "SERVICE", Collections.emptyList(), null, true,
                source == null ? "unknown" : source);
    }

    private String extractAccessToken(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring(7).trim();
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (properties.getAccessTokenCookie().equals(cookie.getName())) {
                    return cookie.getValue();
                }
            }
        }
        return null;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw DomainException.badRequest("INVALID_HEADER", "Header định danh không hợp lệ.");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private void writeError(HttpServletResponse response, DomainException ex) throws IOException {
        response.setStatus(ex.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiErrorResponse.of(ex));
    }
}
