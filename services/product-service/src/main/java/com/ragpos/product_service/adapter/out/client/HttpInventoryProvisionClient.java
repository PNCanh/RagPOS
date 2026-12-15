package com.ragpos.product_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.product_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * HTTP client for Inventory Service internal endpoints (Plan 01 Task 6, Plan 02 Task 3, V4-02, D3-04, D3-05).
 * Only calls /internal/inventory/balances/initialize, /internal/inventory/initial-stock,
 * and /internal/inventory/operations/{INIT_ZERO_BALANCE|INITIAL_STOCK}/{requestKey}.
 */
@Component
public class HttpInventoryProvisionClient implements InventoryProvisionClient {

	private final RestClient restClient;
	private final String serviceCredential;
	private final ObjectMapper objectMapper;

	@Autowired
	public HttpInventoryProvisionClient(
			@Value("${product.inventory.base-url:http://localhost:8082}") String baseUrl,
			@Value("${product.inventory.service-credential:}") String serviceCredential,
			ObjectMapper objectMapper) {
		this(baseUrl, serviceCredential, Duration.ofSeconds(2), Duration.ofSeconds(3), objectMapper);
	}

	public HttpInventoryProvisionClient(
			String baseUrl,
			String serviceCredential,
			Duration connectTimeout,
			Duration readTimeout,
			ObjectMapper objectMapper) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
		this.serviceCredential = serviceCredential == null ? "" : serviceCredential;
		this.objectMapper = objectMapper;
	}

	@Override
	public ProvisionOutcome initializeZeroBalance(UUID tenantId, UUID productId, String requestKey) {
		try {
			RestClient.RequestBodySpec req = restClient.post()
					.uri("/internal/inventory/balances/initialize")
					.contentType(MediaType.APPLICATION_JSON);
			if (!serviceCredential.isBlank()) {
				req = req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
			}
			ResponseEntity<String> entity = req.body(Map.of(
							"tenantId", tenantId,
							"productId", productId,
							"requestKey", requestKey))
					.retrieve()
					.toEntity(String.class);

			int status = entity.getStatusCode().value();
			if (status >= 300 && status < 400) {
				return new ProvisionOutcome.TransientFailure("UNEXPECTED_REDIRECT", "Inventory Service trả về redirect không hợp lệ.");
			}
			if (status != 200 && status != 201) {
				return new ProvisionOutcome.TransientFailure("UNEXPECTED_INVENTORY_STATUS", "Trạng thái phản hồi kho chưa hoàn tất.");
			}
			InitialStockResponse body = tryParseSuccess(entity.getBody());
			if (body == null
					|| !tenantId.equals(body.tenantId())
					|| !productId.equals(body.productId())
					|| !"INIT_ZERO_BALANCE".equals(body.operationType())
					|| !"SUCCEEDED".equals(body.status())) {
				return new ProvisionOutcome.TransientFailure(
						"INVALID_INVENTORY_RESPONSE", "Phản hồi khởi tạo tồn đầu không đủ bằng chứng xác minh.");
			}
			return new ProvisionOutcome.Succeeded(null);
		} catch (RestClientResponseException ex) {
			return mapProvisionError(ex.getStatusCode().value(), ex.getResponseBodyAsString());
		} catch (RestClientException ex) {
			return new ProvisionOutcome.TransientFailure("INVENTORY_UNAVAILABLE", "Không thể kết nối Inventory Service.");
		}
	}

	@Override
	public ProvisionOutcome recordPositiveInitialStock(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String requestKey) {
		try {
			RestClient.RequestBodySpec req = restClient.post()
					.uri("/internal/inventory/initial-stock")
					.contentType(MediaType.APPLICATION_JSON);
			if (!serviceCredential.isBlank()) {
				req = req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
			}
			ResponseEntity<String> entity = req.body(Map.of(
							"tenantId", tenantId,
							"productId", productId,
							"actorUserId", actorUserId,
							"quantity", quantity,
							"requestKey", requestKey))
					.retrieve()
					.toEntity(String.class);

			int status = entity.getStatusCode().value();
			if (status >= 300 && status < 400) {
				return new ProvisionOutcome.TransientFailure("UNEXPECTED_REDIRECT", "Inventory Service trả về redirect không hợp lệ.");
			}
			if (status != 200 && status != 201) {
				return new ProvisionOutcome.TransientFailure("UNEXPECTED_INVENTORY_STATUS", "Trạng thái phản hồi nhập kho chưa hoàn tất.");
			}
			InitialStockResponse body = tryParseSuccess(entity.getBody());
			if (body == null
					|| !tenantId.equals(body.tenantId())
					|| !productId.equals(body.productId())
					|| !"INITIAL_STOCK".equals(body.operationType())
					|| !"SUCCEEDED".equals(body.status())
					|| body.voucherId() == null) {
				return new ProvisionOutcome.TransientFailure(
						"INVALID_INVENTORY_RESPONSE", "Phản hồi nhập tồn đầu không đủ bằng chứng xác minh.");
			}
			return new ProvisionOutcome.Succeeded(body.voucherId());
		} catch (RestClientResponseException ex) {
			return mapProvisionError(ex.getStatusCode().value(), ex.getResponseBodyAsString());
		} catch (RestClientException ex) {
			return new ProvisionOutcome.TransientFailure("INVENTORY_UNAVAILABLE", "Không thể kết nối Inventory Service.");
		}
	}

	@Override
	public OperationReconcileOutcome lookupOperation(
			UUID tenantId,
			InitialStockIntentType intentType,
			String requestKey) {
		String expectedOpType = intentType == InitialStockIntentType.ZERO_BALANCE_INIT
				? "INIT_ZERO_BALANCE" : "INITIAL_STOCK";
		try {
			RestClient.RequestHeadersSpec<?> req = restClient.get()
					.uri("/internal/inventory/operations/{operationType}/{requestKey}?tenantId={tenantId}",
							expectedOpType, requestKey, tenantId);
			if (!serviceCredential.isBlank()) {
				req = req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
			}
			ResponseEntity<String> entity = req.retrieve().toEntity(String.class);
			if (entity.getStatusCode().value() != 200) {
				return new OperationReconcileOutcome.Unavailable("INVENTORY_LOOKUP_ERROR", "Trạng thái tra cứu kho không hợp lệ.");
			}
			InventoryOperationLookupResponse body = tryParseLookup(entity.getBody());
			if (body == null || body.status() == null) {
				return new OperationReconcileOutcome.Unavailable("INVALID_LOOKUP_RESPONSE", "Phản hồi tra cứu không hợp lệ.");
			}
			if ("NOT_FOUND".equals(body.status()) || "PROCESSING".equals(body.status())
					|| "NEEDS_RECONCILIATION".equals(body.status())) {
				return new OperationReconcileOutcome.NotFoundOrInProgress();
			}
			if ("SUCCEEDED".equals(body.status())) {
				if (!expectedOpType.equals(body.operationType())
						|| !tenantId.equals(body.tenantId())
						|| body.productId() == null) {
					return new OperationReconcileOutcome.Unavailable("INVALID_LOOKUP_RESPONSE", "Thông tin đối chiếu không đủ bằng chứng hợp lệ.");
				}
				if ("INITIAL_STOCK".equals(expectedOpType)) {
					if (body.voucherId() == null
							|| (body.resourceId() != null && !body.voucherId().equals(body.resourceId()))
							|| !Boolean.TRUE.equals(body.isInitialStock())) {
						return new OperationReconcileOutcome.Unavailable("INVALID_LOOKUP_RESPONSE", "Thiếu bằng chứng phiếu tồn ban đầu hợp lệ.");
					}
				} else {
					if (body.voucherId() != null || Boolean.TRUE.equals(body.isInitialStock())) {
						return new OperationReconcileOutcome.Unavailable("INVALID_LOOKUP_RESPONSE", "Bằng chứng khởi tạo tồn 0 không đồng nhất.");
					}
				}
				return new OperationReconcileOutcome.FoundSucceeded(
						body.voucherId(),
						body.tenantId(),
						body.productId(),
						body.operationType(),
						body.isInitialStock());
			}
			if ("FAILED".equals(body.status())) {
				String errCode = sanitizeCode(body.errorCode(), "INVENTORY_FAILED");
				return new OperationReconcileOutcome.FoundFailed(
						errCode,
						mapSafeInventoryMessage(errCode, "Thao tác kho đã thất bại."));
			}
			return new OperationReconcileOutcome.Unavailable("INVALID_LOOKUP_RESPONSE", "Trạng thái thao tác kho không xác định.");
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 404) {
				return new OperationReconcileOutcome.NotFoundOrInProgress();
			}
			return new OperationReconcileOutcome.Unavailable("INVENTORY_LOOKUP_ERROR", "Lỗi tra cứu trạng thái kho.");
		} catch (RestClientException ex) {
			return new OperationReconcileOutcome.Unavailable("INVENTORY_UNAVAILABLE", "Không thể kết nối Inventory Service.");
		}
	}

	private ProvisionOutcome mapProvisionError(int status, String responseBody) {
		if (status >= 300 && status < 400) {
			return new ProvisionOutcome.TransientFailure("UNEXPECTED_REDIRECT", "Inventory Service trả về redirect không hợp lệ.");
		}
		InventoryErrorBody parsed = tryParseError(responseBody);
		if (parsed == null) {
			// D3-04: Malformed/empty error body is NEVER treated as definitive rejection.
			return new ProvisionOutcome.TransientFailure("HTTP_" + status, "Phản hồi lỗi từ Inventory Service không hợp lệ.");
		}

		String code = sanitizeCode(parsed.code(), "HTTP_" + status);
		String safeMessage = mapSafeInventoryMessage(code, "Inventory Service chưa thể hoàn tất yêu cầu.");
		String rejectionClass = parsed.rejectionClass();

		if (status == 409 && "INITIAL_STOCK_ALREADY_RECORDED".equals(code)) {
			return new ProvisionOutcome.AlreadyRecorded(
					parsed.existingVoucherId(),
					parsed.tenantId(),
					parsed.productId(),
					parsed.operationType(),
					parsed.isInitialStock());
		}

		if (status == 409 && "PRODUCT_COUNT_IN_PROGRESS".equals(code)) {
			return new ProvisionOutcome.TransientFailure(code, safeMessage);
		}

		// D3-04: Honor explicit rejectionClass FIRST, and NEVER treat 5xx/401/403 as definitive rejection.
		boolean eligibleDefinitiveStatus = status == 400 || status == 404 || status == 409 || status == 422;
		if (eligibleDefinitiveStatus
				&& "DEFINITIVE_BUSINESS_REJECTION".equals(rejectionClass)
				&& parsed.code() != null && !parsed.code().isBlank()) {
			return new ProvisionOutcome.DefinitiveFailure(code, safeMessage);
		}
		return new ProvisionOutcome.TransientFailure(code, safeMessage);
	}

	private InitialStockResponse tryParseSuccess(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readValue(body, InitialStockResponse.class);
		} catch (Exception ignored) {
			return null;
		}
	}

	private InventoryOperationLookupResponse tryParseLookup(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readValue(body, InventoryOperationLookupResponse.class);
		} catch (Exception ignored) {
			return null;
		}
	}

	private InventoryErrorBody tryParseError(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readValue(body, InventoryErrorBody.class);
		} catch (Exception ignored) {
			return null;
		}
	}

	private static String sanitizeCode(String code, String fallback) {
		if (code == null || code.isBlank()) {
			return fallback;
		}
		String trimmed = code.trim();
		return trimmed.length() <= 60 ? trimmed : trimmed.substring(0, 60);
	}

	private static String mapSafeInventoryMessage(String code, String fallback) {
		return switch (code) {
			case "INVENTORY_UNAVAILABLE", "TIMEOUT" -> "Không thể kết nối Inventory Service.";
			case "INITIAL_STOCK_ALREADY_RECORDED" -> "Sản phẩm đã được ghi nhận tồn ban đầu trước đó.";
			case "INVALID_UNIT", "INVALID_QUANTITY_SCALE", "QUANTITY_OUT_OF_RANGE", "INVALID_DATA", "INVALID_SCALE" ->
				"Dữ liệu đơn vị hoặc số lượng không hợp lệ (" + code + ").";
			case "PRODUCT_NOT_FOUND" -> "Không tìm thấy sản phẩm khi đối chiếu tồn kho.";
			case "OPERATION_IN_PROGRESS" -> "Thao tác kho đang được xử lý.";
			case "PRODUCT_COUNT_IN_PROGRESS" -> "Sản phẩm đang được kiểm kê, vui lòng thử lại sau khi kiểm kê kết thúc.";
			case "IDEMPOTENCY_CONFLICT" -> "Xung đột khóa idempotency khi gọi Inventory Service.";
			case "INTERNAL_AUTH_REQUIRED", "FORBIDDEN", "UNAUTHORIZED" -> "Lỗi xác thực nội bộ với Inventory Service.";
			default -> fallback;
		};
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record InitialStockResponse(
			UUID tenantId,
			UUID productId,
			String operationType,
			String status,
			UUID voucherId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record InventoryOperationLookupResponse(
			String operationType,
			String status,
			UUID resourceId,
			UUID voucherId,
			UUID tenantId,
			UUID productId,
			Boolean isInitialStock,
			String errorCode,
			String errorMessage) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record InventoryErrorBody(
			String code,
			String rejectionClass,
			String message,
			UUID existingVoucherId,
			UUID tenantId,
			UUID productId,
			String operationType,
			Boolean isInitialStock) {
	}
}
