package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * order-service return endpoints with the shared internal token (ragpos-common):
 * GET /internal/returns/{id} and POST /internal/returns/{id}/stock-received.
 */
@Component
public class ReturnSalesClient implements ReturnSalesPort {

	private final RestClient restClient;

	public ReturnSalesClient(
			InternalRestClientFactory clientFactory,
			@Value("${inventory.order.base-url:http://localhost:8083}") String orderBaseUrl) {
		this.restClient = clientFactory.forBaseUrl(orderBaseUrl);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record ItemDto(UUID returnItemId, UUID orderItemId, UUID productId, String productName, String unitCode,
				   BigDecimal approvedQuantity,
				   @JsonAlias("alreadyReceivedQuantity") BigDecimal receivedQuantity) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record SnapshotDto(UUID returnId, UUID orderId, String orderNumber, String status,
					   @JsonAlias("lines") List<ItemDto> items, String stockReturnStatus, String refundStatus, Boolean canReceiveStock) {
	}

	@Override
	public Optional<ReturnSnapshot> findReturn(UUID tenantId, UUID returnId) {
		try {
			SnapshotDto body = restClient.get()
					.uri("/internal/returns/{returnId}", returnId)
					.headers(h -> tenantHeaders(h, tenantId, null))
					.retrieve()
					.body(SnapshotDto.class);
			if (body == null || !returnId.equals(body.returnId()) || body.orderId() == null || body.status() == null) {
				throw new DomainException(HttpStatus.BAD_GATEWAY, "ORDER_BAD_RESPONSE",
						"Dịch vụ đơn hàng trả dữ liệu trả hàng không đầy đủ.");
			}
			List<ReturnLine> items = body.items() == null ? List.of() : body.items().stream()
					.map(i -> new ReturnLine(i.returnItemId(), i.orderItemId(), i.productId(), i.productName(), i.unitCode(),
							i.approvedQuantity() == null ? BigDecimal.ZERO : i.approvedQuantity(),
							i.receivedQuantity() == null ? BigDecimal.ZERO : i.receivedQuantity()))
					.toList();
			return Optional.of(new ReturnSnapshot(body.returnId(), body.orderId(), body.orderNumber(), body.status(), items,
                    body.stockReturnStatus(), body.refundStatus(), body.canReceiveStock()));
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
				return Optional.empty();
			}
			throw translate(ex);
		} catch (RestClientException ex) {
			throw unreachable();
		}
	}

	@Override
	public void reportStockReceived(UUID tenantId, UUID actorUserId, UUID returnId, List<ReceivedLine> lines,
									UUID stockOperationId) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("items", lines);
		body.put("lines", lines); // alias, so either spelling of the order-side contract is accepted
		body.put("stockOperationId", stockOperationId);
		try {
			restClient.post()
					.uri("/internal/returns/{returnId}/stock-received", returnId)
					.headers(h -> tenantHeaders(h, tenantId, actorUserId))
					.body(body)
					.retrieve()
					.toBodilessEntity();
		} catch (RestClientResponseException ex) {
			throw translate(ex);
		} catch (RestClientException ex) {
			throw unreachable();
		}
	}

	/** 4xx answers keep their code so the warehouse sees why the receipt was refused; everything else is 502. */
	private static DomainException translate(RestClientResponseException ex) {
		int status = ex.getStatusCode().value();
		if (ex.getStatusCode().is4xxClientError()) {
			ApiErrorResponse body = null;
			try {
				body = ex.getResponseBodyAs(ApiErrorResponse.class);
			} catch (RuntimeException ignored) {
				// non-JSON body
			}
			if (body != null && body.errorCode() != null) {
				HttpStatus resolved = HttpStatus.resolve(status);
				return new DomainException(resolved == null ? HttpStatus.CONFLICT : resolved, body.errorCode(),
						body.message(), body.fieldErrors() == null ? Map.of() : body.fieldErrors());
			}
		}
		return new DomainException(HttpStatus.BAD_GATEWAY, "ORDER_SERVICE_ERROR",
				"Dịch vụ đơn hàng trả lỗi " + status + ".");
	}

	private static DomainException unreachable() {
		return DomainException.serviceUnavailable("ORDER_SERVICE_UNAVAILABLE", "Dịch vụ đơn hàng không phản hồi.");
	}

	private static void tenantHeaders(HttpHeaders headers, UUID tenantId, UUID actorUserId) {
		String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
		for (int i = 0; i < pairs.length; i += 2) {
			if (!pairs[i + 1].isEmpty()) {
				headers.set(pairs[i], pairs[i + 1]);
			}
		}
	}
}
