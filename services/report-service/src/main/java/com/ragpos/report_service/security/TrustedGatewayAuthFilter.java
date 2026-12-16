package com.ragpos.report_service.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Enforces {@code X-Gateway-Secret} and populates {@link SecurityContextHolder}
 * from trusted identity headers injected by {@code api-gateway}.
 */
public class TrustedGatewayAuthFilter extends OncePerRequestFilter {

	public static final String HEADER_GATEWAY_SECRET = "X-Gateway-Secret";
	public static final String HEADER_USER_ID = "X-User-Id";
	public static final String HEADER_TENANT_ID = "X-Tenant-Id";
	public static final String HEADER_USER_ROLE = "X-User-Role";
	public static final String HEADER_USER_PERMISSIONS = "X-User-Permissions";
	public static final String HEADER_SESSION_ID = "X-Session-Id";

	private static final List<String> PUBLIC_PATTERNS = List.of(
			"/actuator/health",
			"/actuator/health/**",
			"/actuator/info"
	);

	private static final List<String> OPENAPI_PATTERNS = List.of(
			"/v3/api-docs",
			"/v3/api-docs/**",
			"/swagger-ui/**",
			"/swagger-ui.html"
	);

	private final String expectedSecret;
	private final boolean openApiEnabled;
	private final ObjectMapper objectMapper;
	private final AntPathMatcher pathMatcher = new AntPathMatcher();

	public TrustedGatewayAuthFilter(String expectedSecret, boolean openApiEnabled, ObjectMapper objectMapper) {
		this.expectedSecret = expectedSecret == null ? "" : expectedSecret;
		this.openApiEnabled = openApiEnabled;
		this.objectMapper = objectMapper;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String path = resolvePath(request);
		for (String pattern : PUBLIC_PATTERNS) {
			if (pathMatcher.match(pattern, path)) {
				return true;
			}
		}
		if (openApiEnabled) {
			for (String pattern : OPENAPI_PATTERNS) {
				if (pathMatcher.match(pattern, path)) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		String providedSecret = request.getHeader(HEADER_GATEWAY_SECRET);
		if (expectedSecret.isBlank() || providedSecret == null || providedSecret.isBlank()
				|| !MessageDigest.isEqual(
						expectedSecret.getBytes(StandardCharsets.UTF_8),
						providedSecret.getBytes(StandardCharsets.UTF_8))) {
			writeUnauthorized(response, "Thiếu hoặc sai mã xác thực cổng API.");
			return;
		}

		String rawUserId = request.getHeader(HEADER_USER_ID);
		String rawRole = request.getHeader(HEADER_USER_ROLE);
		if (rawUserId == null || rawUserId.isBlank() || rawRole == null || rawRole.isBlank()) {
			writeUnauthorized(response, "Thiếu thông tin người dùng từ cổng API.");
			return;
		}

		UUID userId;
		UUID tenantId;
		UUID sessionId;
		try {
			userId = UUID.fromString(rawUserId.trim());
			String rawTenantId = request.getHeader(HEADER_TENANT_ID);
			tenantId = (rawTenantId == null || rawTenantId.isBlank()) ? null : UUID.fromString(rawTenantId.trim());
			String rawSessionId = request.getHeader(HEADER_SESSION_ID);
			sessionId = (rawSessionId == null || rawSessionId.isBlank()) ? null : UUID.fromString(rawSessionId.trim());
		} catch (IllegalArgumentException ex) {
			writeUnauthorized(response, "Định danh người dùng hoặc phiên không hợp lệ.");
			return;
		}

		String role = rawRole.trim();
		String rawPermissions = request.getHeader(HEADER_USER_PERMISSIONS);
		Set<String> permissions = rawPermissions == null || rawPermissions.isBlank()
				? Set.of()
				: Arrays.stream(rawPermissions.split(","))
						.map(String::trim)
						.filter(p -> !p.isBlank())
						.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));

		List<GrantedAuthority> authorities = new ArrayList<>();
		authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
		for (String permission : permissions) {
			authorities.add(new SimpleGrantedAuthority(permission));
		}

		GatewayAuthenticatedUser principal = new GatewayAuthenticatedUser(
				userId,
				tenantId,
				role,
				sessionId,
				Set.copyOf(permissions)
		);
		UsernamePasswordAuthenticationToken authentication =
				new UsernamePasswordAuthenticationToken(principal, null, authorities);
		SecurityContextHolder.getContext().setAuthentication(authentication);

		filterChain.doFilter(request, response);
	}

	private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
		SecurityContextHolder.clearContext();
		response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setContentType("application/json;charset=UTF-8");
		ApiErrorResponse payload = new ApiErrorResponse(Instant.now(), 401, "UNAUTHORIZED", message, Map.of());
		response.getWriter().write(objectMapper.writeValueAsString(payload));
	}

	private static String resolvePath(HttpServletRequest request) {
		String requestUri = request.getRequestURI();
		String contextPath = request.getContextPath();
		if (requestUri == null) {
			return "";
		}
		if (contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
			return requestUri.substring(contextPath.length());
		}
		return requestUri;
	}
}
