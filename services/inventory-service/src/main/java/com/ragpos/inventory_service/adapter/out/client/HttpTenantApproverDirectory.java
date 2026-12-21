package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Queries Authentication Service internal approver availability endpoint (XN-AUTH-05, SC05).
 * Never hardcodes that another OWNER exists; degrades safely to Unavailable if Auth has not exposed the contract yet.
 */
@Component
public class HttpTenantApproverDirectory implements TenantApproverDirectory {

	private static final String APPROVE_PERMISSION = "inventory.adjust.approve";
	/** Auth guards every /internal/** route with this header and the shared INTERNAL_AUTH_SECRET. */
	static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

	private final RestClient restClient;
	private final String internalSecret;

	@Autowired
	public HttpTenantApproverDirectory(
			@Value("${inventory.auth.base-url:http://localhost:8081}") String authBaseUrl,
			@Value("${ragpos.security.internal-secret:}") String internalSecret) {
		this(authBaseUrl, internalSecret, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public HttpTenantApproverDirectory(
			String authBaseUrl,
			String internalSecret,
			Duration connectTimeout,
			Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		this.restClient = RestClient.builder().baseUrl(authBaseUrl).requestFactory(factory).build();
		this.internalSecret = internalSecret == null ? "" : internalSecret;
	}

	@Override
	public ApproverAvailability checkOtherOwnerApprover(UUID tenantId, UUID excludeUserId) {
		if (tenantId == null || excludeUserId == null) {
			return new ApproverAvailability.Unavailable(
					"APPROVER_VERIFICATION_UNAVAILABLE", "Thiếu thông tin xác minh Chủ hộ duyệt.");
		}
		try {
			RestClient.RequestHeadersSpec<?> req = restClient.get()
					.uri("/internal/auth/tenants/{tenantId}/has-other-approver?permission={perm}&excludeUserId={uid}",
							tenantId, APPROVE_PERMISSION, excludeUserId);
			if (!internalSecret.isBlank()) {
				req = req.header(INTERNAL_SECRET_HEADER, internalSecret);
			}
			OtherApproverResponse body = req.retrieve().body(OtherApproverResponse.class);
			if (body == null || body.hasOtherApprover() == null) {
				return new ApproverAvailability.Unavailable(
						"APPROVER_VERIFICATION_UNAVAILABLE",
						"Phản hồi xác minh Chủ hộ khác từ Auth Service không hợp lệ.");
			}
			return Boolean.TRUE.equals(body.hasOtherApprover())
					? new ApproverAvailability.Available()
					: new ApproverAvailability.NoneFound();
		} catch (RestClientResponseException ex) {
			return new ApproverAvailability.Unavailable(
					"APPROVER_VERIFICATION_UNAVAILABLE",
					"Chưa thể xác minh có Chủ hộ khác đủ quyền duyệt từ Auth Service (HTTP " + ex.getStatusCode().value() + ").");
		} catch (RestClientException ex) {
			return new ApproverAvailability.Unavailable(
					"APPROVER_VERIFICATION_UNAVAILABLE",
					"Không thể kết nối Auth Service để xác minh Chủ hộ khác.");
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record OtherApproverResponse(Boolean hasOtherApprover) {
	}
}
