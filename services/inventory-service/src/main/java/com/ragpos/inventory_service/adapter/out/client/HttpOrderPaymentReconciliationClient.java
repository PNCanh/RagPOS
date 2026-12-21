package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Verifies & closes unpaid orders against Order/Payment before releasing expired reservations (R07-R09).
 * Always keeps the same key when base URL is unconfigured or unreachable — never fabricates CLOSED_UNPAID or PAID.
 */
@Component
public class HttpOrderPaymentReconciliationClient implements OrderPaymentReconciliationClient {

	private static final Logger log = LoggerFactory.getLogger(HttpOrderPaymentReconciliationClient.class);

	private final RestClient restClient;
	private final String baseUrl;
	private final String serviceCredential;

	@Autowired
	public HttpOrderPaymentReconciliationClient(
			@Value("${inventory.order.base-url:}") String baseUrl,
			@Value("${inventory.order.service-credential:}") String serviceCredential,
			@Value("${inventory.order.idempotent-close-enabled:false}") boolean enabled) {
		this(enabled ? baseUrl : "", serviceCredential, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public HttpOrderPaymentReconciliationClient(
			String baseUrl,
			String serviceCredential,
			Duration connectTimeout,
			Duration readTimeout) {
		this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
		this.serviceCredential = serviceCredential == null ? "" : serviceCredential;
		if (this.baseUrl.isEmpty()) {
			this.restClient = null;
		} else {
			HttpClient http = HttpClient.newBuilder()
					.connectTimeout(connectTimeout)
					.followRedirects(HttpClient.Redirect.NEVER)
					.build();
			var factory = new JdkClientHttpRequestFactory(http);
			factory.setReadTimeout(readTimeout);
			this.restClient = RestClient.builder().baseUrl(this.baseUrl).requestFactory(factory).build();
		}
	}

	@Override
	public VerificationOutcome verifyAndCloseUnpaid(UUID tenantId, UUID orderId, UUID reservationId, String closeKey) {
		if (closeKey == null || closeKey.isBlank() || serviceCredential.isBlank() || restClient == null || tenantId == null || orderId == null || reservationId == null) {
			return VerificationOutcome.INDETERMINATE;
		}
		try {
			RestClient.RequestBodySpec req = restClient.post()
					.uri("/internal/orders/{orderId}/verify-and-close-unpaid", orderId)
					.header("X-Tenant-Id", tenantId.toString())
					.header("Idempotency-Key", closeKey)
					.contentType(MediaType.APPLICATION_JSON);
			req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
			ReconcileResponse body = req.body(Map.of(
					"tenantId", tenantId,
					"orderId", orderId,
					"reservationId", reservationId))
					.retrieve()
					.onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
						throw new RestClientException("Reconciliation response was not successful");
					})
					.body(ReconcileResponse.class);
			if (body == null || body.outcome() == null) {
				return VerificationOutcome.INDETERMINATE;
			}
			return switch (body.outcome().trim().toUpperCase(java.util.Locale.ROOT)) {
				case "CLOSED_UNPAID" -> VerificationOutcome.CLOSED_UNPAID;
				case "PAID" -> VerificationOutcome.PAID;
				case "UNKNOWN", "PROCESSING" -> VerificationOutcome.UNKNOWN;
				default -> VerificationOutcome.INDETERMINATE;
			};
		} catch (RestClientException | IllegalArgumentException ex) {
			log.debug("Order/Payment reconciliation returned error for order {} reservation {}: {}",
					orderId, reservationId, ex.getClass().getSimpleName());
			return VerificationOutcome.INDETERMINATE;
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ReconcileResponse(String outcome) {
	}
}
