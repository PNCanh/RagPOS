package com.ragpos.api_gateway.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Set;

/**
 * Strips spoofed internal/identity headers and blocks direct external access to /internal/** paths.
 */
public class GatewayEdgeSecurityFilter extends OncePerRequestFilter {

    static final Set<String> STRIPPED_HEADERS = Set.of(
            "X-User-Id",
            "X-Tenant-Id",
            "X-User-Role",
            "X-User-Permissions",
            "X-Session-Id",
            "X-Gateway-Secret",
            "X-Internal-Secret",
            "X-Internal-Token",
            "X-Internal-Service-Credential",
            "X-Actor-User-Id",
            "X-Source-Service"
    );

    private final ObjectMapper objectMapper;

    public GatewayEdgeSecurityFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (path != null) {
            String normalized = path.replaceAll("/+", "/");
            if ("/internal".equals(normalized) || normalized.startsWith("/internal/")) {
                ApiErrorResponse.writeError(
                        response,
                        objectMapper,
                        HttpServletResponse.SC_NOT_FOUND,
                        "NOT_FOUND",
                        "Không tìm thấy tài nguyên yêu cầu."
                );
                return;
            }
        }
        filterChain.doFilter(new HeaderMutatingRequestWrapper(request, STRIPPED_HEADERS), response);
    }
}
