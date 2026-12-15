package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.net.http.HttpClient;
import java.time.Duration;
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

/**
 * Verifies user sessions against Authentication Service GET /api/auth/me (G1).
 * Never extracts tenantId or permissions from client-supplied headers; never logs tokens/cookies.
 */
@Component
public class AuthProfileClient {

	private final RestClient restClient;

	@Autowired
	public AuthProfileClient(@Value("${inventory.auth.base-url:http://localhost:8081}") String authBaseUrl) {
		this(authBaseUrl, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public AuthProfileClient(String authBaseUrl, Duration connectTimeout, Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		this.restClient = RestClient.builder()
				.baseUrl(authBaseUrl)
				.requestFactory(factory)
				.build();
	}

	public Profile authenticate(String authorizationHeader, String cookieHeader) {
		boolean hasBearer = authorizationHeader != null && !authorizationHeader.isBlank();
		boolean hasCookie = cookieHeader != null && !cookieHeader.isBlank();
		if (!hasBearer && !hasCookie) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin xác thực phiên đăng nhập.");
		}

		try {
			RestClient.RequestHeadersSpec<?> request = restClient.get().uri("/api/auth/me");
			if (hasBearer) {
				request = request.header(HttpHeaders.AUTHORIZATION, authorizationHeader);
			}
			if (hasCookie) {
				request = request.header(HttpHeaders.COOKIE, cookieHeader);
			}

			AuthMePayload payload = request.retrieve().body(AuthMePayload.class);
			if (payload == null || payload.userId() == null || payload.tenantId() == null
					|| payload.role() == null || payload.role().isBlank()) {
				throw InventoryException.unauthorized("INVALID_SESSION", "Phiên đăng nhập không hợp lệ hoặc thiếu hộ kinh doanh.");
			}
			if (Boolean.TRUE.equals(payload.mustChangePassword()) || Boolean.TRUE.equals(payload.mustSetupPin())) {
				throw InventoryException.forbidden("ACCOUNT_SETUP_REQUIRED", "Tài khoản cần hoàn tất đổi mật khẩu hoặc thiết lập PIN.");
			}

			return new Profile(
					payload.userId(),
					payload.tenantId(),
					payload.role().trim(),
					payload.permissions() == null ? Set.of() : Set.copyOf(payload.permissions()),
					Boolean.TRUE.equals(payload.mustChangePassword()),
					Boolean.TRUE.equals(payload.mustSetupPin()));
		} catch (RestClientResponseException ex) {
			int code = ex.getStatusCode().value();
			if (code == 401) {
				throw InventoryException.unauthorized("UNAUTHORIZED", "Phiên đăng nhập đã hết hạn hoặc không hợp lệ.");
			}
			if (code == 403) {
				throw InventoryException.forbidden("FORBIDDEN", "Tài khoản không được phép truy cập.");
			}
			throw InventoryException.serviceUnavailable("AUTH_SERVICE_ERROR", "Không thể xác minh phiên đăng nhập lúc này.");
		} catch (RestClientException ex) {
			throw InventoryException.serviceUnavailable("AUTH_SERVICE_UNAVAILABLE", "Dịch vụ xác thực tạm thời không khả dụng.");
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record AuthMePayload(
			UUID userId,
			UUID tenantId,
			String role,
			Set<String> permissions,
			Boolean mustChangePassword,
			Boolean mustSetupPin) {
	}

	public record Profile(
			UUID userId,
			UUID tenantId,
			String role,
			Set<String> permissions,
			boolean mustChangePassword,
			boolean mustSetupPin) {

		public boolean isOwner() {
			return "OWNER".equalsIgnoreCase(role);
		}

		public boolean allows(String permission) {
			return permissions != null && permissions.contains(permission);
		}
	}
}
