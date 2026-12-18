package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.inventory_service.application.port.out.OrderNotificationClient;
import com.ragpos.inventory_service.application.port.out.OutboxEventPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/**
 * Publishes RESERVATION_EXPIRED outbox events to Order Service when configured (F03, D4-07).
 * Returns supports(...) == false while inventory.order.base-url is unset so events remain durable PENDING.
 */
@Component
public class ReservationExpiredOutboxPublisher implements OutboxEventPublisher, OrderNotificationClient {

	public static final String EVENT_TYPE = "RESERVATION_EXPIRED";

	private final RestClient restClient;
	private final String serviceCredential;
	private final ObjectMapper objectMapper;

	@Autowired
	public ReservationExpiredOutboxPublisher(
			@Value("${inventory.order.base-url:}") String orderBaseUrl,
			@Value("${inventory.order.service-credential:}") String serviceCredential,
			@Value("${inventory.order.expiry-callback-enabled:false}") boolean enabled,
			ObjectMapper objectMapper) {
		this(enabled ? orderBaseUrl : "", serviceCredential, objectMapper, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public ReservationExpiredOutboxPublisher(
			String orderBaseUrl,
			String serviceCredential,
			ObjectMapper objectMapper,
			Duration connectTimeout,
			Duration readTimeout) {
		this.serviceCredential = serviceCredential == null ? "" : serviceCredential;
		this.objectMapper = objectMapper;
		String normalized = orderBaseUrl == null ? "" : orderBaseUrl.trim();
		if (normalized.isEmpty()) {
			this.restClient = null;
		} else {
			HttpClient http = HttpClient.newBuilder()
					.connectTimeout(connectTimeout)
					.followRedirects(HttpClient.Redirect.NEVER)
					.build();
			var factory = new JdkClientHttpRequestFactory(http);
			factory.setReadTimeout(readTimeout);
			this.restClient = RestClient.builder().baseUrl(normalized).requestFactory(factory).build();
		}
	}

	@Override
	public boolean isConfigured() {
		return restClient != null && !serviceCredential.isBlank();
	}

	@Override
	public boolean supports(String eventType) {
		return EVENT_TYPE.equals(eventType) && isConfigured();
	}

	@Override
	public void publish(OutboxEventRecord event) {
		if (!isConfigured()) {
			throw new IllegalStateException("Order service base URL is not configured for RESERVATION_EXPIRED.");
		}
		ExpiredPayload payload = objectMapper.readValue(event.payloadJson(), ExpiredPayload.class);
		notifyReservationExpired(
				event.eventId(),
				event.tenantId(),
				payload.reservationId() != null ? payload.reservationId() : event.aggregateId(),
				payload.orderId(),
				payload.expiredAt());
	}

	@Override
	public void notifyReservationExpired(
			UUID eventId,
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			Instant expiredAt) {
		if (!isConfigured()) {
			throw new IllegalStateException("Order service base URL is not configured.");
		}
		RestClient.RequestBodySpec req = restClient.post()
				.uri("/internal/orders/{orderId}/reservation-expired", orderId)
				.header("X-Tenant-Id", tenantId.toString())
				.header("Idempotency-Key", eventId.toString())
				.contentType(MediaType.APPLICATION_JSON);
		if (!serviceCredential.isBlank()) {
			req = req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
		}
		req.body(Map.of(
				"eventId", eventId,
				"eventType", EVENT_TYPE,
				"schemaVersion", 1,
				"tenantId", tenantId,
				"reservationId", reservationId,
				"orderId", orderId,
				"expiredAt", expiredAt == null ? "" : expiredAt.toString()))
				.retrieve()
				.toBodilessEntity();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ExpiredPayload(UUID reservationId, UUID orderId, Instant expiredAt) {
	}
}
