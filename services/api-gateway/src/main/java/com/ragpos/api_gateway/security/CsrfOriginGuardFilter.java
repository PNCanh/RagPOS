package com.ragpos.api_gateway.security;

import com.ragpos.api_gateway.configuration.GatewayProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Protects cookie-authenticated mutating requests from cross-site request forgery by checking
 * {@code Sec-Fetch-Site}, {@code Origin}, and {@code Referer} against configured CORS origins.
 */
public class CsrfOriginGuardFilter extends OncePerRequestFilter {

	private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
	private static final Set<String> AUTH_COOKIE_NAMES = Set.of("ragpos_access_token", "ragpos_refresh_token");

	private final List<String> normalizedAllowedOrigins;
	private final ObjectMapper objectMapper;

	public CsrfOriginGuardFilter(GatewayProperties properties, ObjectMapper objectMapper) {
		this.normalizedAllowedOrigins = properties.resolvedAllowedOrigins().stream()
				.map(CsrfOriginGuardFilter::normalizeOrigin)
				.filter(origin -> origin != null && !origin.isBlank())
				.toList();
		this.objectMapper = objectMapper;
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
		if (!MUTATING_METHODS.contains(method) || hasBearerAuthorization(request) || !hasAuthCookie(request)) {
			filterChain.doFilter(request, response);
			return;
		}

		String secFetchSite = request.getHeader("Sec-Fetch-Site");
		if (secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim())) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_FORBIDDEN,
					"CSRF_ORIGIN_REJECTED",
					"Yêu cầu cross-site không được phép."
			);
			return;
		}

		String originHeader = request.getHeader(HttpHeaders.ORIGIN);
		String refererHeader = request.getHeader(HttpHeaders.REFERER);

		String candidateOrigin = null;
		boolean hasOriginOrReferer = false;

		if (originHeader != null && !originHeader.isBlank()) {
			hasOriginOrReferer = true;
			candidateOrigin = normalizeOrigin(originHeader);
		} else if (refererHeader != null && !refererHeader.isBlank()) {
			hasOriginOrReferer = true;
			candidateOrigin = normalizeOrigin(refererHeader);
		}

		if (hasOriginOrReferer && (candidateOrigin == null || !isOriginAllowed(candidateOrigin, request))) {
			ApiErrorResponse.writeError(
					response,
					objectMapper,
					HttpServletResponse.SC_FORBIDDEN,
					"CSRF_ORIGIN_REJECTED",
					"Origin hoặc Referer không nằm trong danh sách được phép."
			);
			return;
		}

		filterChain.doFilter(request, response);
	}

	private boolean isOriginAllowed(String normalizedOrigin, HttpServletRequest request) {
		if (normalizedAllowedOrigins.contains(normalizedOrigin)) {
			return true;
		}
		String selfOrigin = buildSelfOrigin(request);
		return selfOrigin != null && selfOrigin.equals(normalizedOrigin);
	}

	private static String buildSelfOrigin(HttpServletRequest request) {
		String scheme = request.getScheme();
		String host = request.getServerName();
		if (scheme == null || host == null) {
			return null;
		}
		int port = request.getServerPort();
		return formatOrigin(scheme, host, port);
	}

	private static String normalizeOrigin(String rawValue) {
		if (rawValue == null || rawValue.isBlank() || "null".equalsIgnoreCase(rawValue.trim())) {
			return null;
		}
		try {
			URI uri = URI.create(rawValue.trim());
			if (uri.getScheme() == null || uri.getHost() == null) {
				return null;
			}
			return formatOrigin(uri.getScheme(), uri.getHost(), uri.getPort());
		} catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private static String formatOrigin(String scheme, String host, int port) {
		String lowerScheme = scheme.toLowerCase(Locale.ROOT);
		String lowerHost = host.toLowerCase(Locale.ROOT);
		boolean omitPort = port <= 0
				|| ("http".equals(lowerScheme) && port == 80)
				|| ("https".equals(lowerScheme) && port == 443);
		return omitPort ? lowerScheme + "://" + lowerHost : lowerScheme + "://" + lowerHost + ":" + port;
	}

	private static boolean hasBearerAuthorization(HttpServletRequest request) {
		String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
		return auth != null && auth.length() > 7 && auth.regionMatches(true, 0, "Bearer ", 0, 7)
				&& !auth.substring(7).isBlank();
	}

	private static boolean hasAuthCookie(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return false;
		}
		for (Cookie cookie : cookies) {
			if (AUTH_COOKIE_NAMES.contains(cookie.getName())
					&& cookie.getValue() != null
					&& !cookie.getValue().isBlank()) {
				return true;
			}
		}
		return false;
	}
}
