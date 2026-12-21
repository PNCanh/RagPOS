package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.common.outbox.EventEnvelope;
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
public class ReservationExpiredOutboxPublisher implements OutboxEventPublisher {

	public static final String EVENT_TYPE = "RESERVATION_EXPIRED";

	private boolean expiryEnabled = true;
    private final RestClient restClient;
	private final String serviceCredential;
	private final ObjectMapper objectMapper;

	@Autowired
	public ReservationExpiredOutboxPublisher(
			@Value("${inventory.order.base-url:}") String orderBaseUrl,
			@Value("${inventory.order.service-credential:}") String serviceCredential,
			@Value("${inventory.order.expiry-callback-enabled:false}") boolean enabled,
			ObjectMapper objectMapper) {
		this(orderBaseUrl, serviceCredential, objectMapper, Duration.ofSeconds(2), Duration.ofSeconds(3));
        this.expiryEnabled = enabled;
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

	private boolean isConfigured() {
		return restClient != null && !serviceCredential.isBlank();
	}

	@Override
	public boolean supports(String eventType) {
		return isConfigured() && ((expiryEnabled && EVENT_TYPE.equals(eventType))
                || "RETURN_DISCREPANCY_REPORTED".equals(eventType));
	}

	@Override
	public void publish(OutboxEventRecord event) {
		if (!isConfigured()) {
			throw new IllegalStateException("Order service base URL is not configured for RESERVATION_EXPIRED.");
		}
		if ("RETURN_DISCREPANCY_REPORTED".equals(event.eventType())) {
            var data = objectMapper.readTree(event.payloadJson());
            var incident = data.get("incident");
            if (!event.aggregateId().toString().equals(incident.path("incidentId").asString())
                    || event.schemaVersion()!=1 || !"RETURN_INCIDENT".equals(event.aggregateType()))
                throw new IllegalArgumentException("Invalid return incident");
            var payload = objectMapper.createObjectNode();
            for (String field : java.util.List.of("incidentId","receiptId","receiptItemId","productId","description"))
                payload.set(field,incident.get(field));
            payload.set("discrepancyType",incident.get("type"));
            payload.set("returnId",data.get("returnId"));
            payload.set("reportedBy",data.get("actorId"));
            payload.put("reportedAt",event.occurredAt().toString());
            payload.set("orderId",data.get("orderId"));
            send(event,new EventEnvelope(event.eventId(),event.tenantId(),"inventory-service",event.eventType(),
                    event.schemaVersion(),event.aggregateType(),event.aggregateId(),event.occurredAt(),payload));
            return;
        }
        ExpiredPayload payload = objectMapper.readValue(event.payloadJson(), ExpiredPayload.class);
		if (!supports(event.eventType()) || event.schemaVersion() != 1 || !"RESERVATION".equals(event.aggregateType())
				|| !event.aggregateId().equals(payload.reservationId()) || payload.orderId() == null
				|| payload.expiredAt() == null || !"EXPIRED".equals(payload.reasonCode())
				|| (payload.tenantId() != null && !event.tenantId().equals(payload.tenantId()))) {
			throw new IllegalArgumentException("Invalid RESERVATION_EXPIRED event");
		}
		var envelope = new EventEnvelope(event.eventId(), event.tenantId(), "inventory-service", event.eventType(),
				event.schemaVersion(), event.aggregateType(), event.aggregateId(), event.occurredAt(),
				objectMapper.valueToTree(Map.of(
						"reservationId", payload.reservationId(),
						"orderId", payload.orderId(),
						"expiredAt", payload.expiredAt().toString(),
						"reasonCode", payload.reasonCode())));
		send(event,envelope);
    }

    void send(OutboxEventRecord event, EventEnvelope envelope) {
        var response = restClient.post()
				.uri("/internal/orders/events")
				.header("X-Tenant-Id", event.tenantId().toString())
				.header("Idempotency-Key", event.eventId().toString())
				.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential)
				.contentType(MediaType.APPLICATION_JSON)
				.body(envelope)
				.retrieve()
				.toEntity(byte[].class);
		// The common relay expects no ACK schema. Never accept redirects or a broken response body.
		byte[] body = response.getBody();
		if (("RETURN_DISCREPANCY_REPORTED".equals(event.eventType()) && response.getStatusCode().value()!=204)
                || !response.getStatusCode().is2xxSuccessful()
				|| (body != null && body.length > 0 && !objectMapper.readTree(body).isObject())) {
			throw new IllegalStateException("Invalid Order event response");
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ExpiredPayload(UUID tenantId, UUID reservationId, UUID orderId, Instant expiredAt, String reasonCode) {
	}
}
