package com.ragpos.api_gateway.security;

import com.ragpos.api_gateway.configuration.GatewayProperties;
import com.ragpos.api_gateway.security.AuthSessionVerifyClient.VerifySessionResponse;
import com.ragpos.api_gateway.security.GatewayJwtValidator.ParsedTokenClaims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Central gateway authentication filter: strips client-spoofed identity headers, blocks {@code /internal/**},
 * enforces HS256 JWT + live session verification ({@code BR-FR01-06}), and bridges cookies to Bearer tokens.
 */
public class GatewayAuthFilter extends OncePerRequestFilter {

	public static final String ACCESS_TOKEN_COOKIE = "ragpos_access_token";
	public static final String HEADER_USER_ID = "X-User-Id";
	public static final String HEADER_TENANT_ID = "X-Tenant-Id";
	public static final String HEADER_USER_ROLE = "X-User-Role";
	public static final String HEADER_USER_PERMISSIONS = "X-User-Permissions";
	public static final String HEADER_SESSION_ID = "X-Session-Id";
	public static final String HEADER_GATEWAY_SECRET = "X-Gateway-Secret";
	public static final String HEADER_INTERNAL_SECRET = "X-Internal-Secret";

	private static final List<String> HEADERS_TO_STRIP = List.of(
			HEADER_USER_ID,
			HEADER_TENANT_ID,
			HEADER_USER_ROLE,
			HEADER_USER_PERMISSIONS,
			HEADER_SESSION_ID,
			HEADER_GATEWAY_SECRET,
			HEADER_INTERNAL_SECRET
	);

	private static final Set<String> PUBLIC_AUTH_POST_PATHS = Set.of(
			"/api/auth/register",
			"/api/auth/login",
			"/api/auth/refresh",
			"/api/auth/password/forgot",
			"/api/auth/password/reset"
	);

	private static final Set<String> PASSWORD_CHANGE_ALLOWED_PATHS = Set.of(
			"/api/auth/me",
			"/api/auth/logout",
			"/api/auth/password/change"
	);

	private static final Set<String> PIN_SETUP_ALLOWED_PATHS = Set.of(
			"/api/auth/me",
			"/api/auth/logout",
			"/api/auth/pin/setup",
			"/api/auth/password/change"
	);

	private static final List<String> PUBLIC_OPENAPI_GET_PATTERNS = List.of(
			"/swagger-ui.html",
			"/swagger-ui/**",
			"/v3/api-docs",
			"/v3/api-docs/**",
			"/api-docs/**"
	);

	private final GatewayProperties properties;
	private final GatewayJwtValidator jwtValidator;
	private final AuthSessionVerifyClient sessionVerifyClient;
	private final ObjectMapper objectMapper;
	private final boolean openApiEnabled;
	private final AntPathMatcher pathMatcher = new AntPathMatcher();

	public GatewayAuthFilter(
			GatewayProperties properties,
			GatewayJwtValidator jwtValidator,
			AuthSessionVerifyClient sessionVerifyClient,
			ObjectMapper objectMapper,
			boolean openApiEnabled
	) {
		this.properties = properties;
		this.jwtValidator = jwtValidator;
		this.sessionVerifyClient = sessionVerifyClient;
		this.objectMapper = objectMapper;
		this.openApiEnabled = openApiEnabled;
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		HeaderMutatingRequestWrapper wrappedRequest = new HeaderMutatingRequestWrapper(request, HEADERS_TO_STRIP);
		String path = resolvePath(request);
		String method = request.getMethod() == null ? "" : request.getMethod();

		if ("/internal".equals(path) || path.startsWith("/internal/")) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_NOT_FOUND,
					"NOT_FOUND",
					"Đường dẫn nội bộ không khả dụng qua cổng API."
			);
			return;
		}

		if (isPublicWhitelisted(method, path) || !properties.getAuth().isEnabled()) {
			filterChain.doFilter(wrappedRequest, response);
			return;
		}

		ExtractedToken extracted = extractToken(request);
		if (extracted == null) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_UNAUTHORIZED,
					"MISSING_ACCESS_TOKEN",
					"Thiếu mã xác thực phiên đăng nhập."
			);
			return;
		}

		ParsedTokenClaims claims;
		try {
			claims = jwtValidator.parseAndValidate(extracted.token());
		} catch (InvalidGatewayTokenException ex) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_UNAUTHORIZED,
					"INVALID_TOKEN",
					"Phiên đăng nhập không hợp lệ hoặc đã hết hạn."
			);
			return;
		}

		VerifySessionResponse verified;
		try {
			verified = sessionVerifyClient.verify(claims);
		} catch (AuthServiceUnavailableException ex) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_SERVICE_UNAVAILABLE,
					"AUTH_SERVICE_UNAVAILABLE",
					"Dịch vụ xác thực hiện không khả dụng."
			);
			return;
		}

		if (!verified.valid()) {
			String reasonCode = (verified.reason() != null && !verified.reason().isBlank())
					? verified.reason()
					: "SESSION_REVOKED";
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_UNAUTHORIZED,
					reasonCode,
					"Phiên đăng nhập đã bị thu hồi hoặc hết hiệu lực."
			);
			return;
		}

		if (verified.userId() == null || verified.sessionId() == null
				|| verified.roleCode() == null || verified.roleCode().isBlank()) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_SERVICE_UNAVAILABLE,
					"AUTH_SERVICE_UNAVAILABLE",
					"Phản hồi xác thực phiên không đầy đủ."
			);
			return;
		}

		if (verified.mustChangePassword() && !PASSWORD_CHANGE_ALLOWED_PATHS.contains(path)) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_FORBIDDEN,
					"PASSWORD_CHANGE_REQUIRED",
					"Tài khoản cần đổi mật khẩu trước khi tiếp tục."
			);
			return;
		}

		if (verified.mustSetupPin() && !PIN_SETUP_ALLOWED_PATHS.contains(path)) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_FORBIDDEN,
					"PIN_SETUP_REQUIRED",
					"Tài khoản cần thiết lập mã PIN trước khi tiếp tục."
			);
			return;
		}

		wrappedRequest.setHeader(HEADER_USER_ID, verified.userId().toString());
		if (verified.tenantId() != null) {
			wrappedRequest.setHeader(HEADER_TENANT_ID, verified.tenantId().toString());
		}
		wrappedRequest.setHeader(HEADER_USER_ROLE, verified.roleCode());
		List<String> permissions = verified.permissions() == null ? List.of() : verified.permissions();
		wrappedRequest.setHeader(HEADER_USER_PERMISSIONS, String.join(",", permissions));
		wrappedRequest.setHeader(HEADER_SESSION_ID, verified.sessionId().toString());
		wrappedRequest.setHeader(HEADER_GATEWAY_SECRET, properties.getInternal().getSecret());

		if (extracted.fromCookie()) {
			wrappedRequest.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + extracted.token());
		}

		filterChain.doFilter(wrappedRequest, response);
	}

	private boolean isPublicWhitelisted(String method, String path) {
		if ("OPTIONS".equalsIgnoreCase(method)) {
			return true;
		}
		if ("GET".equalsIgnoreCase(method)) {
			if ("/actuator/health".equals(path) || path.startsWith("/actuator/health/") || "/actuator/info".equals(path)) {
				return true;
			}
			if (openApiEnabled) {
				for (String pattern : PUBLIC_OPENAPI_GET_PATTERNS) {
					if (pathMatcher.match(pattern, path)) {
						return true;
					}
				}
			}
		}
		if ("POST".equalsIgnoreCase(method) && PUBLIC_AUTH_POST_PATHS.contains(path)) {
			return true;
		}
		return false;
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

	private static ExtractedToken extractToken(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies != null) {
			for (Cookie cookie : cookies) {
				if (ACCESS_TOKEN_COOKIE.equals(cookie.getName())
						&& cookie.getValue() != null
						&& !cookie.getValue().isBlank()) {
					return new ExtractedToken(cookie.getValue().trim(), true);
				}
			}
		}
		String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authHeader != null && authHeader.length() > 7 && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
			String bearerToken = authHeader.substring(7).trim();
			if (!bearerToken.isBlank()) {
				return new ExtractedToken(bearerToken, false);
			}
		}
		return null;
	}

	private record ExtractedToken(String token, boolean fromCookie) {
	}
}
