package com.ragpos.api_gateway.security;

import com.ragpos.api_gateway.configuration.GatewayProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Guards cookie-authenticated mutating requests against cross-site request forgery via Origin/Referer/Sec-Fetch-Site.
 */
public class CsrfOriginGuardFilter extends OncePerRequestFilter {

    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> AUTH_COOKIE_NAMES = Set.of("ragpos_access_token", "ragpos_refresh_token");

    private final GatewayProperties properties;
    private final ObjectMapper objectMapper;

    public CsrfOriginGuardFilter(GatewayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!shouldCheck(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        String secFetchSite = request.getHeader("Sec-Fetch-Site");
        if (secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim())) {
            reject(response);
            return;
        }

        Set<String> allowedOrigins = resolveAllowedOrigins(request);

        String originHeader = request.getHeader("Origin");
        if (originHeader != null && !originHeader.isBlank()) {
            String normalizedOrigin = normalizeOrigin(originHeader);
            if (normalizedOrigin == null || !allowedOrigins.contains(normalizedOrigin)) {
                reject(response);
                return;
            }
        } else {
            String refererHeader = request.getHeader("Referer");
            if (refererHeader != null && !refererHeader.isBlank()) {
                String normalizedRefererOrigin = normalizeOrigin(refererHeader);
                if (normalizedRefererOrigin == null || !allowedOrigins.contains(normalizedRefererOrigin)) {
                    reject(response);
                    return;
                }
            }
        }

        filterChain.doFilter(request, response);
    }

    private boolean shouldCheck(HttpServletRequest request) {
        String method = request.getMethod();
        if (method == null || !MUTATING_METHODS.contains(method.toUpperCase(Locale.ROOT))) {
            return false;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
            return false;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return false;
        }
        for (Cookie cookie : cookies) {
            if (AUTH_COOKIE_NAMES.contains(cookie.getName())) {
                return true;
            }
        }
        return false;
    }

    private Set<String> resolveAllowedOrigins(HttpServletRequest request) {
        Set<String> allowed = new HashSet<>();
        for (String configured : properties.resolvedAllowedOrigins()) {
            String normalized = normalizeOrigin(configured);
            if (normalized != null) {
                allowed.add(normalized);
            }
        }
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        String selfOrigin = formatOrigin(scheme, host, port);
        if (selfOrigin != null) {
            allowed.add(selfOrigin);
        }
        return allowed;
    }

    private static String normalizeOrigin(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            return formatOrigin(uri.getScheme(), uri.getHost(), uri.getPort());
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private static String formatOrigin(String scheme, String host, int port) {
        if (scheme == null || host == null || host.isBlank()) {
            return null;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            return null;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        boolean defaultPort = port == -1
                || ("http".equals(lowerScheme) && port == 80)
                || ("https".equals(lowerScheme) && port == 443);
        return defaultPort ? lowerScheme + "://" + lowerHost : lowerScheme + "://" + lowerHost + ":" + port;
    }

    private void reject(HttpServletResponse response) throws IOException {
        ApiErrorResponse.writeError(
                response,
                objectMapper,
                HttpServletResponse.SC_FORBIDDEN,
                "CSRF_ORIGIN_REJECTED",
                "Yêu cầu bị từ chối do nguồn gốc (Origin/Referer) không hợp lệ."
        );
    }
}
