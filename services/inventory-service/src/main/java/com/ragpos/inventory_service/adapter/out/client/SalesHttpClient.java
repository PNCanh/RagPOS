package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * GET {order}/internal/orders/{orderId}/payment-state with the shared internal token (ragpos-common).
 * Any failure other than 404 is reported as {@link Unreachable} so the caller keeps the hold.
 */
@Component
public class SalesHttpClient implements OrderPaymentStateClient {

	private final RestClient restClient;

	public SalesHttpClient(
			InternalRestClientFactory clientFactory,
			@Value("${inventory.order.base-url:http://localhost:8083}") String orderBaseUrl) {
		this.restClient = clientFactory.forBaseUrl(orderBaseUrl);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record PaymentStateResponse(UUID orderId, String orderStatus, UUID paymentId, String paymentState) {
	}

	@Override
	public PaymentStateResult paymentState(UUID tenantId, UUID orderId) {
		try {
			PaymentStateResponse body = restClient.get()
					.uri("/internal/orders/{orderId}/payment-state", orderId)
					.headers(h -> {
						String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, null);
						for (int i = 0; i < pairs.length; i += 2) {
							if (!pairs[i + 1].isEmpty()) {
								h.set(pairs[i], pairs[i + 1]);
							}
						}
					})
					.retrieve()
					.body(PaymentStateResponse.class);
			if (body == null || body.paymentState() == null || body.orderStatus() == null) {
				return new Unreachable("empty or incomplete payment-state response");
			}
			return new Found(body.orderStatus(), body.paymentState());
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
				return new NotFound();
			}
			return new Unreachable("order-service answered " + ex.getStatusCode().value());
		} catch (RestClientException ex) {
			return new Unreachable(ex.getClass().getSimpleName());
		}
	}
}
