package com.ragpos.product_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.product_service.domain.model.ProductException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class AuthProfileClient {

	public static final String ACCESS_TOKEN_COOKIE = "ragpos_access_token";
	private static final String BEARER_PREFIX = "Bearer ";

	private final RestClient auth;

	@Autowired
	public AuthProfileClient(@Value("${product.auth.base-url:http://localhost:8081}") String baseUrl) {
		this(baseUrl, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public AuthProfileClient(String baseUrl, Duration connectTimeout, Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(http);
		requests.setReadTimeout(readTimeout);
		this.auth = RestClient.builder()
				.baseUrl(baseUrl)
				.requestFactory(requests)
				.build();
	}

	public Profile authenticate(String authorizationHeader, String cookieHeader) {
		String accessCookie = extractAccessTokenCookie(cookieHeader);
		String bearerHeader = extractValidBearerHeader(authorizationHeader);

		if (accessCookie == null && bearerHeader == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin phiên đăng nhập.");
		}

		Profile profile;
		try {
			RestClient.RequestHeadersSpec<?> spec = auth.get().uri("/api/auth/me");
			if (accessCookie != null) {
				spec = spec.header(HttpHeaders.COOKIE, ACCESS_TOKEN_COOKIE + "=" + accessCookie);
			}
			if (bearerHeader != null) {
				spec = spec.header(HttpHeaders.AUTHORIZATION, bearerHeader);
			}
			profile = spec.retrieve()
					.onStatus(status -> status.is3xxRedirection(), (request, response) -> {
						throw ProductException.serviceUnavailable(
								"AUTH_SERVICE_UNAVAILABLE", "Dịch vụ xác thực tạm thời không khả dụng.");
					})
					.body(Profile.class);
		} catch (ProductException ex) {
			throw ex;
		} catch (RestClientResponseException ex) {
			int code = ex.getStatusCode().value();
			if (code == 401) {
				throw ProductException.unauthorized("UNAUTHORIZED", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.");
			}
			if (code == 403) {
				throw ProductException.forbidden("FORBIDDEN", "Phiên đăng nhập không được phép truy cập.");
			}
			throw ProductException.serviceUnavailable(
					"AUTH_SERVICE_UNAVAILABLE", "Dịch vụ xác thực tạm thời không khả dụng.");
		} catch (RestClientException ex) {
			throw ProductException.serviceUnavailable(
					"AUTH_SERVICE_UNAVAILABLE", "Dịch vụ xác thực tạm thời không khả dụng.");
		}

		if (profile == null || profile.userId() == null) {
			throw ProductException.serviceUnavailable(
					"AUTH_SERVICE_UNAVAILABLE", "Phản hồi xác thực không hợp lệ.");
		}
		if (profile.tenantId() == null || profile.mustChangePassword() || profile.mustSetupPin()) {
			throw ProductException.forbidden(
					"FORBIDDEN", "Yêu cầu phiên hoạt động hợp lệ thuộc hộ kinh doanh.");
		}
		return profile;
	}

	private static String extractValidBearerHeader(String authorizationHeader) {
		if (authorizationHeader == null) {
			return null;
		}
		if (!authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
			return null;
		}
		String token = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
		return token.isEmpty() ? null : BEARER_PREFIX + token;
	}

	private static String extractAccessTokenCookie(String cookieHeader) {
		if (cookieHeader == null || cookieHeader.isBlank()) {
			return null;
		}
		String[] parts = cookieHeader.split(";");
		for (String part : parts) {
			int idx = part.indexOf('=');
			if (idx <= 0) {
				continue;
			}
			String name = part.substring(0, idx).trim();
			if (ACCESS_TOKEN_COOKIE.equals(name)) {
				String value = part.substring(idx + 1).trim();
				if (!value.isEmpty()) {
					return value;
				}
			}
		}
		return null;
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Profile(
			UUID userId,
			UUID tenantId,
			String role,
			Set<String> permissions,
			boolean mustChangePassword,
			boolean mustSetupPin) {

		public Profile {
			permissions = permissions == null ? Collections.emptySet() : Set.copyOf(permissions);
		}

		public boolean allows(String permission) {
			return permission != null && permissions.contains(permission);
		}

		public boolean isOwner() {
			return "OWNER".equals(role);
		}
	}
}
