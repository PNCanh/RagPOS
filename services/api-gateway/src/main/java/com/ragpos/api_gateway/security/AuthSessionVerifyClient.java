package com.ragpos.api_gateway.security;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.api_gateway.configuration.GatewayProperties;
import com.ragpos.api_gateway.security.GatewayJwtValidator.ParsedTokenClaims;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls {@code authentication-service} internal session verification endpoint for instant revocation.
 */
@Component
public class AuthSessionVerifyClient {

	public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

	private final RestClient restClient;
	private final String internalSecret;

	public AuthSessionVerifyClient(GatewayProperties properties) {
		String secret = properties.getInternal().getSecret();
		if (properties.getAuth().isEnabled() && (secret == null || secret.isBlank())) {
			throw new IllegalStateException("ragpos.gateway.internal.secret must be configured when gateway auth is enabled");
		}
		this.internalSecret = secret == null ? "" : secret;
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(2))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(Duration.ofSeconds(3));
		this.restClient = RestClient.builder()
				.baseUrl(properties.getAuthServiceUrl())
				.requestFactory(requestFactory)
				.build();
	}

	public VerifySessionResponse verify(ParsedTokenClaims claims) {
		VerifySessionRequest requestBody = new VerifySessionRequest(
				claims.sessionId(),
				claims.userId(),
				claims.tenantId(),
				claims.userAuthVersion(),
				claims.tenantAuthVersion()
		);
		try {
			VerifySessionResponse response = restClient.post()
					.uri("/internal/auth/verify-session")
					.header(INTERNAL_SECRET_HEADER, internalSecret)
					.contentType(MediaType.APPLICATION_JSON)
					.body(requestBody)
					.retrieve()
					.body(VerifySessionResponse.class);
			if (response == null) {
				throw new AuthServiceUnavailableException("Empty response from authentication service.");
			}
			return response;
		} catch (RestClientException ex) {
			throw new AuthServiceUnavailableException("Authentication service verification failed.", ex);
		}
	}

	public record VerifySessionRequest(
			UUID sessionId,
			UUID userId,
			UUID tenantId,
			Long userAuthVersion,
			Long tenantAuthVersion
	) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record VerifySessionResponse(
			boolean valid,
			String reason,
			UUID sessionId,
			UUID userId,
			UUID tenantId,
			String roleCode,
			List<String> permissions,
			boolean mustChangePassword,
			boolean mustSetupPin
	) {
	}
}
