package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.application.port.out.ProductStore.CatalogPage;
import com.ragpos.product_service.application.port.out.ProductStore.ProductSnapshot;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.ProductException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal read-only Product API protected by InternalServiceAuthInterceptor.
 * Must NEVER be exposed publicly via api-gateway.
 */
@Hidden
@RestController
@RequestMapping("/internal/products")
public class InternalProductController {

	private final QueryProducts queryProducts;

	public InternalProductController(QueryProducts queryProducts) {
		this.queryProducts = queryProducts;
	}

	@GetMapping("/{productId}")
	public ResponseEntity<ProductSnapshot> getById(
			@PathVariable UUID productId,
			@RequestParam("tenantId") UUID tenantId) {
		return ResponseEntity.ok(queryProducts.getInternalById(tenantId, productId));
	}

	@PostMapping("/batch-lookup")
	public ResponseEntity<Map<UUID, ProductSnapshot>> batchLookup(@RequestBody BatchLookupRequest request) {
		if (request == null || request.tenantId() == null) {
			throw ProductException.badRequest("INVALID_REQUEST", "Thiếu tenantId cho tra cứu nội bộ.");
		}
		return ResponseEntity.ok(queryProducts.batchLookup(request.tenantId(), request.productIds()));
	}

	@GetMapping("/lookup")
	public ResponseEntity<List<ProductSnapshot>> lookup(
			HttpServletRequest httpRequest,
			@RequestParam("tenantId") UUID tenantId,
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "barcode", required = false) String barcode,
			@RequestParam(value = "activeOnly", defaultValue = "false") boolean activeOnly,
			@RequestParam(value = "limit", defaultValue = "50") int limit) {
		ServiceCallerIdentity caller = (ServiceCallerIdentity) httpRequest.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE);
		boolean effectiveActiveOnly = activeOnly
				|| (caller != null && InternalServiceAuthInterceptor.CALLER_ORDER.equals(caller.serviceId()));
		return ResponseEntity.ok(queryProducts.internalLookup(tenantId, query, barcode, effectiveActiveOnly, limit));
	}

	@GetMapping("/catalog")
	public ResponseEntity<CatalogPage> catalogPage(
			HttpServletRequest httpRequest,
			@RequestParam("tenantId") UUID tenantId,
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "activeOnly", defaultValue = "false") boolean activeOnly,
			@RequestParam(value = "afterProductId", required = false) UUID afterProductId,
			@RequestParam(value = "size", defaultValue = "200") int size) {
		ServiceCallerIdentity caller = (ServiceCallerIdentity) httpRequest.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE);
		boolean effectiveActiveOnly = activeOnly
				|| (caller != null && InternalServiceAuthInterceptor.CALLER_ORDER.equals(caller.serviceId()));
		return ResponseEntity.ok(queryProducts.internalCatalogPage(tenantId, query, effectiveActiveOnly, afterProductId, size));
	}

	public record BatchLookupRequest(UUID tenantId, List<UUID> productIds) {
	}
}
