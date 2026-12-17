package com.ragpos.inventory_service.adapter.out.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Internal Product Service catalog client (Plan 02 Task 2).
 * Only calls /internal/products/* with verified service credentials; fails with 503 on Product outages.
 */
@Component
public class HttpProductCatalogClient implements ProductCatalogClient {

	private final RestClient restClient;
	private final String serviceCredential;

	@Autowired
	public HttpProductCatalogClient(
			@Value("${inventory.product.base-url:http://localhost:8086}") String baseUrl,
			@Value("${inventory.product.service-credential:}") String serviceCredential) {
		this(baseUrl, serviceCredential, Duration.ofSeconds(2), Duration.ofSeconds(3));
	}

	public HttpProductCatalogClient(
			String baseUrl,
			String serviceCredential,
			Duration connectTimeout,
			Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
		this.serviceCredential = serviceCredential == null ? "" : serviceCredential;
	}

	@Override
	public Optional<ProductSummary> getById(UUID tenantId, UUID productId) {
		if (tenantId == null || productId == null) {
			return Optional.empty();
		}
		try {
			RestClient.RequestHeadersSpec<?> req = restClient.get()
					.uri("/internal/products/{productId}?tenantId={tenantId}", productId, tenantId);
			req = withCredential(req);
			ProductSnapshotPayload payload = req.retrieve().body(ProductSnapshotPayload.class);
			if (payload == null) {
				return Optional.empty();
			}
			return Optional.of(validateAndConvert(payload, tenantId, productId));
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 404) {
				return Optional.empty();
			}
			throw productUnavailable();
		} catch (InventoryException ex) {
			throw ex;
		} catch (RestClientException ex) {
			throw productUnavailable();
		}
	}

	@Override
	public Map<UUID, ProductSummary> findByIds(UUID tenantId, Collection<UUID> productIds) {
		if (tenantId == null || productIds == null || productIds.isEmpty()) {
			return Collections.emptyMap();
		}
		List<UUID> distinctIds = productIds.stream().distinct().toList();
		java.util.Set<UUID> requestedSet = java.util.Set.copyOf(distinctIds);
		try {
			RestClient.RequestBodySpec req = restClient.post()
					.uri("/internal/products/batch-lookup")
					.contentType(MediaType.APPLICATION_JSON);
			if (!serviceCredential.isBlank()) {
				req = req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
			}
			Map<UUID, ProductSnapshotPayload> payload = req.body(Map.of(
							"tenantId", tenantId,
							"productIds", distinctIds))
					.retrieve()
					.body(new ParameterizedTypeReference<>() {
					});
			if (payload == null || payload.isEmpty()) {
				return Collections.emptyMap();
			}
			Map<UUID, ProductSummary> result = new LinkedHashMap<>();
			for (Map.Entry<UUID, ProductSnapshotPayload> entry : payload.entrySet()) {
				UUID mapKey = entry.getKey();
				ProductSnapshotPayload value = entry.getValue();
				if (mapKey == null || !requestedSet.contains(mapKey) || value == null) {
					throw invalidProductResponse("Phản hồi batch Product Service chứa sản phẩm ngoài tập yêu cầu.");
				}
				result.put(mapKey, validateAndConvert(value, tenantId, mapKey));
			}
			return result;
		} catch (InventoryException ex) {
			throw ex;
		} catch (RestClientException ex) {
			throw productUnavailable();
		}
	}

	@Override
	public Optional<ProductSummary> findByBarcode(UUID tenantId, String barcode, boolean includeDiscontinued) {
		if (tenantId == null || barcode == null || barcode.trim().isEmpty()) {
			return Optional.empty();
		}
		String trimmedBarcode = barcode.trim();
		try {
			RestClient.RequestHeadersSpec<?> req = restClient.get()
					.uri("/internal/products/lookup?tenantId={tenantId}&barcode={barcode}&activeOnly={activeOnly}&limit=10",
							tenantId, trimmedBarcode, !includeDiscontinued);
			req = withCredential(req);
			List<ProductSnapshotPayload> list = req.retrieve().body(new ParameterizedTypeReference<>() {
			});
			if (list == null || list.isEmpty()) {
				return Optional.empty();
			}
			for (ProductSnapshotPayload item : list) {
				if (item != null && trimmedBarcode.equals(item.barcode())) {
					return Optional.of(validateAndConvert(item, tenantId, null));
				}
			}
			return Optional.empty();
		} catch (InventoryException ex) {
			throw ex;
		} catch (RestClientException ex) {
			throw productUnavailable();
		}
	}

	@Override
	public List<ProductSummary> searchForInventory(UUID tenantId, String query, boolean includeDiscontinued, int limit) {
		if (tenantId == null) {
			return List.of();
		}
		int boundedLimit = Math.max(1, Math.min(limit, 500));
		try {
			String uri = query != null && !query.trim().isEmpty()
					? "/internal/products/lookup?tenantId={tenantId}&q={q}&activeOnly={activeOnly}&limit={limit}"
					: "/internal/products/lookup?tenantId={tenantId}&activeOnly={activeOnly}&limit={limit}";
			RestClient.RequestHeadersSpec<?> req = query != null && !query.trim().isEmpty()
					? restClient.get().uri(uri, tenantId, query.trim(), !includeDiscontinued, boundedLimit)
					: restClient.get().uri(uri, tenantId, !includeDiscontinued, boundedLimit);
			req = withCredential(req);
			List<ProductSnapshotPayload> list = req.retrieve().body(new ParameterizedTypeReference<>() {
			});
			if (list == null || list.isEmpty()) {
				return List.of();
			}
			List<ProductSummary> result = new ArrayList<>(list.size());
			for (ProductSnapshotPayload item : list) {
				if (item != null) {
					result.add(validateAndConvert(item, tenantId, null));
				}
			}
			return result;
		} catch (InventoryException ex) {
			throw ex;
		} catch (RestClientException ex) {
			throw productUnavailable();
		}
	}

	@Override
	public List<ProductSummary> searchAllForInventory(UUID tenantId, String query, boolean includeDiscontinued) {
		if (tenantId == null) {
			return List.of();
		}
		List<ProductSummary> all = new ArrayList<>();
		java.util.Set<UUID> seenCursors = new java.util.HashSet<>();
		UUID afterProductId = null;
		boolean hasMore = true;
		String normalizedQuery = query == null || query.trim().isEmpty() ? null : query.trim();

		try {
			while (hasMore) {
				StringBuilder uri = new StringBuilder("/internal/products/catalog?tenantId={tenantId}&activeOnly={activeOnly}&size=200");
				List<Object> uriArgs = new ArrayList<>();
				uriArgs.add(tenantId);
				uriArgs.add(!includeDiscontinued);
				if (normalizedQuery != null) {
					uri.append("&q={q}");
					uriArgs.add(normalizedQuery);
				}
				if (afterProductId != null) {
					uri.append("&afterProductId={afterProductId}");
					uriArgs.add(afterProductId);
				}
				RestClient.RequestHeadersSpec<?> req = restClient.get().uri(uri.toString(), uriArgs.toArray());
				req = withCredential(req);
				CatalogPagePayload page = req.retrieve().body(CatalogPagePayload.class);
				if (page == null) {
					throw invalidProductResponse("Phản hồi phân trang Product Service rỗng.");
				}
				if (page.items() != null) {
					for (ProductSnapshotPayload item : page.items()) {
						if (item == null) {
							throw invalidProductResponse("Phần tử sản phẩm từ Product Service không hợp lệ.");
						}
						all.add(validateAndConvert(item, tenantId, null));
					}
				}
				hasMore = page.hasMore();
				if (hasMore) {
					if (page.nextAfterProductId() == null || !seenCursors.add(page.nextAfterProductId())) {
						throw invalidProductResponse("Con trỏ phân trang Product Service không hợp lệ.");
					}
					afterProductId = page.nextAfterProductId();
				}
			}
			return all;
		} catch (InventoryException ex) {
			throw ex;
		} catch (RestClientException ex) {
			throw productUnavailable();
		}
	}

	private RestClient.RequestHeadersSpec<?> withCredential(RestClient.RequestHeadersSpec<?> req) {
		return serviceCredential.isBlank()
				? req
				: req.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, serviceCredential);
	}

	private static final java.util.Set<String> INTEGER_UNITS = java.util.Set.of(
			"cai", "chai", "lon", "hop", "goi", "tui", "thung", "bo");
	private static final java.util.Set<String> DECIMAL_UNITS = java.util.Set.of("kg", "lit");

	private static ProductSummary validateAndConvert(
			ProductSnapshotPayload p,
			UUID expectedTenantId,
			UUID expectedProductId) {
		if (p.productId() == null || p.sku() == null || p.sku().isBlank()
				|| p.productName() == null || p.productName().isBlank()
				|| p.unitCode() == null || p.unitCode().isBlank()
				|| p.quantityScale() == null
				|| p.status() == null || p.status().isBlank()) {
			throw invalidProductResponse("Dữ liệu sản phẩm từ Product Service thiếu hoặc sai định dạng.");
		}
		String unitCode = p.unitCode().trim();
		int scale = p.quantityScale();
		boolean validUnitScale = (INTEGER_UNITS.contains(unitCode) && scale == 0)
				|| (DECIMAL_UNITS.contains(unitCode) && scale == 3);
		if (!validUnitScale) {
			throw invalidProductResponse("Đơn vị tính hoặc scale sản phẩm từ Product Service không hợp lệ.");
		}
		if (expectedProductId != null && !expectedProductId.equals(p.productId())) {
			throw invalidProductResponse("Product Service trả về sai mã sản phẩm.");
		}
		if (expectedTenantId != null && (p.tenantId() == null || !expectedTenantId.equals(p.tenantId()))) {
			throw invalidProductResponse("Product Service trả về sản phẩm thiếu hoặc khác hộ kinh doanh.");
		}
		String upperStatus = p.status().trim().toUpperCase();
		if (!java.util.Set.of("ACTIVE", "INACTIVE", "DISCONTINUED").contains(upperStatus)) {
			throw invalidProductResponse("Trạng thái sản phẩm từ Product Service không hợp lệ.");
		}
		return new ProductSummary(
				p.productId(),
				p.sku(),
				p.barcode(),
				p.productName(),
				unitCode,
				scale,
				p.sellingPrice(),
				p.currency(),
				upperStatus,
				p.version());
	}

	private static InventoryException invalidProductResponse(String message) {
		return InventoryException.serviceUnavailable("PRODUCT_SERVICE_INVALID_RESPONSE", message);
	}

	private static InventoryException productUnavailable() {
		return InventoryException.serviceUnavailable(
				"PRODUCT_SERVICE_UNAVAILABLE", "Không thể kết nối Product Service để xác minh thông tin sản phẩm.");
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record CatalogPagePayload(
			List<ProductSnapshotPayload> items,
			UUID nextAfterProductId,
			boolean hasMore) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ProductSnapshotPayload(
			UUID productId,
			UUID tenantId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			Integer quantityScale,
			BigDecimal sellingPrice,
			String currency,
			String status,
			Long version) {
	}
}
