package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.adapter.out.client.AuthProfileClient;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.application.command.CreateProduct;
import com.ragpos.product_service.application.command.RetryInitialStock;
import com.ragpos.product_service.application.command.RetryInitialStock.InitialStockStatusView;
import com.ragpos.product_service.application.command.UpdateProduct;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.product_service.application.port.out.ProductStore.PagedResult;
import com.ragpos.product_service.application.port.out.ProductStore.ProductDetailView;
import com.ragpos.product_service.application.port.out.ProductStore.ProductExportRow;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.ProductStatus;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@Tag(name = "Products", description = "Quản lý sản phẩm, SKU và khởi tạo tồn kho ban đầu")
@RestController
@RequestMapping("/api/products")
public class ProductController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
	private static final String PERMISSION_PRODUCT_READ = "product.read";
	private static final String PERMISSION_PRODUCT_MANAGE = "product.manage";
	private static final String PERMISSION_PRODUCT_EXPORT = "product.export";

	private final AuthProfileClient auth;
	private final CreateProduct createProduct;
	private final UpdateProduct updateProduct;
	private final QueryProducts queryProducts;
	private final RetryInitialStock retryInitialStock;
	private final OperationLookupStore operationLookupStore;

	public ProductController(
			AuthProfileClient auth,
			CreateProduct createProduct,
			UpdateProduct updateProduct,
			QueryProducts queryProducts,
			RetryInitialStock retryInitialStock,
			OperationLookupStore operationLookupStore) {
		this.auth = auth;
		this.createProduct = createProduct;
		this.updateProduct = updateProduct;
		this.queryProducts = queryProducts;
		this.retryInitialStock = retryInitialStock;
		this.operationLookupStore = operationLookupStore;
	}

	@GetMapping
	public ResponseEntity<PagedResult<ProductView>> search(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "categoryId", required = false) UUID categoryId,
			@RequestParam(value = "status", required = false) ProductStatus status,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_READ);
		return ResponseEntity.ok(queryProducts.search(profile.tenantId(), query, categoryId, status, page, size));
	}

	@GetMapping("/export")
	public ResponseEntity<List<ProductExportRow>> export(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "categoryId", required = false) UUID categoryId,
			@RequestParam(value = "status", required = false) ProductStatus status) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(PERMISSION_PRODUCT_READ) || !profile.allows(PERMISSION_PRODUCT_EXPORT)) {
			throw ProductException.forbidden("FORBIDDEN", "Cần đồng thời quyền product.read và product.export để xuất danh sách.");
		}
		return ResponseEntity.ok(queryProducts.export(profile.tenantId(), query, categoryId, status));
	}

	@GetMapping("/operations/{operationType}/{requestKey}")
	public ResponseEntity<OperationStatusView> lookupOperation(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable String operationType,
			@PathVariable String requestKey) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		OperationStatusView view = operationLookupStore.findByKey(
						profile.tenantId(),
						operationType,
						requestKey,
						profile.userId(),
						profile.isOwner(),
						profile.permissions())
				.orElseGet(() -> OperationStatusView.notFound(
						ProductOperationType.fromCode(operationType).name(),
						OperationRequestSupport.normalizeRequestKey(requestKey)));
		return ResponseEntity.ok(view);
	}

	@GetMapping("/{productId}")
	public ResponseEntity<ProductDetailView> getDetail(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID productId) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_READ);
		return ResponseEntity.ok(queryProducts.getDetail(profile.tenantId(), productId));
	}

	@PostMapping
	public ResponseEntity<ProductView> create(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@RequestBody CreateProductRequest request) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		ProductView created = createProduct.execute(new CreateProduct.Command(
				profile.tenantId(),
				profile.userId(),
				profile.permissions(),
				idempotencyKey,
				request.productName(),
				request.sku(),
				request.barcode(),
				request.unitCode(),
				request.sellingPrice(),
				request.categoryId(),
				request.initialQuantity()));
		return ResponseEntity.status(HttpStatus.CREATED).body(created);
	}

	/**
	 * PUT /api/products/{productId} parses JsonNode directly to distinguish omitted fields (keep)
	 * from explicit null fields (clear) per D2-07.
	 */
	@PutMapping("/{productId}")
	public ResponseEntity<ProductView> update(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID productId,
			@RequestBody JsonNode body) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		if (body == null || !body.isObject()) {
			throw ProductException.badRequest("INVALID_REQUEST", "Nội dung cập nhật không hợp lệ.");
		}
		Long expectedVersion = parseOptionalExpectedVersion(body);
		String productName = readOptionalStringField(body, "productName", "Tên sản phẩm không hợp lệ.");
		BigDecimal sellingPrice = body.has("sellingPrice") && !body.get("sellingPrice").isNull()
				? parseDecimal(body.get("sellingPrice"), "sellingPrice") : null;

		boolean updateBarcode = body.has("barcode");
		String barcode = updateBarcode ? readOptionalStringField(body, "barcode", "Mã vạch phải là chuỗi ký tự.") : null;

		boolean updateCategory = body.has("categoryId");
		UUID categoryId = null;
		if (updateCategory && !body.get("categoryId").isNull()) {
			String rawCat = readOptionalStringField(body, "categoryId", "Mã danh mục không hợp lệ.").trim();
			if (rawCat.isEmpty()) {
				throw ProductException.badRequest(
						"INVALID_CATEGORY_ID", "Mã danh mục không hợp lệ.", Map.of("categoryId", "UUID không được rỗng."));
			}
			try {
				categoryId = UUID.fromString(rawCat);
			} catch (IllegalArgumentException ex) {
				throw ProductException.badRequest(
						"INVALID_CATEGORY_ID", "Mã danh mục không hợp lệ.", Map.of("categoryId", "UUID không hợp lệ."));
			}
		}

		ProductView updated = updateProduct.update(new UpdateProduct.UpdateCommand(
				profile.tenantId(),
				profile.userId(),
				productId,
				expectedVersion,
				idempotencyKey,
				productName,
				updateBarcode,
				barcode,
				updateCategory,
				categoryId,
				sellingPrice));
		return ResponseEntity.ok(updated);
	}

	@PostMapping("/{productId}/discontinue")
	public ResponseEntity<ProductView> discontinue(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID productId,
			@RequestBody(required = false) JsonNode body) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		if (body != null && !body.isObject()) {
			throw ProductException.badRequest("INVALID_REQUEST", "Nội dung yêu cầu không hợp lệ.");
		}
		Long expectedVersion = body == null ? null : parseOptionalExpectedVersion(body);
		return ResponseEntity.ok(updateProduct.changeStatus(
				profile.tenantId(), profile.userId(), productId,
				ProductStatus.DISCONTINUED, expectedVersion, idempotencyKey));
	}

	@PostMapping("/{productId}/reactivate")
	public ResponseEntity<ProductView> reactivate(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID productId,
			@RequestBody(required = false) JsonNode body) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		if (body != null && !body.isObject()) {
			throw ProductException.badRequest("INVALID_REQUEST", "Nội dung yêu cầu không hợp lệ.");
		}
		Long expectedVersion = body == null ? null : parseOptionalExpectedVersion(body);
		return ResponseEntity.ok(updateProduct.changeStatus(
				profile.tenantId(), profile.userId(), productId,
				ProductStatus.ACTIVE, expectedVersion, idempotencyKey));
	}

	@PostMapping("/{productId}/initial-stock/retry")
	public ResponseEntity<InitialStockStatusView> retryInitialStock(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID productId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(retryInitialStock.retryForProduct(
				profile.tenantId(), profile.userId(), profile.permissions(), productId, idempotencyKey));
	}

	private AuthProfileClient.Profile requirePermission(String authorization, String cookie, String permission) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(permission)) {
			throw ProductException.forbidden("FORBIDDEN", "Không có quyền thực hiện thao tác này.");
		}
		return profile;
	}

	private static Long parseOptionalExpectedVersion(JsonNode body) {
		if (!body.has("expectedVersion") || body.get("expectedVersion").isNull()) {
			return null;
		}
		JsonNode node = body.get("expectedVersion");
		if (!node.isIntegralNumber() || !node.canConvertToLong()) {
			throw ProductException.badRequest(
					"INVALID_VERSION",
					"Phiên bản sản phẩm không hợp lệ.",
					Map.of("expectedVersion", "expectedVersion phải là số nguyên không âm trong phạm vi long."));
		}
		long version = node.longValue();
		if (version < 0) {
			throw ProductException.badRequest(
					"INVALID_VERSION",
					"Phiên bản sản phẩm không hợp lệ.",
					Map.of("expectedVersion", "expectedVersion không được âm."));
		}
		return version;
	}

	private static String readOptionalStringField(JsonNode body, String fieldName, String errorMessage) {
		if (!body.has(fieldName) || body.get(fieldName).isNull()) {
			return null;
		}
		JsonNode node = body.get(fieldName);
		if (!node.isString()) {
			throw ProductException.badRequest(
					"VALIDATION_ERROR",
					"Dữ liệu đầu vào không hợp lệ.",
					Map.of(fieldName, errorMessage));
		}
		return node.asString();
	}

	private static BigDecimal parseDecimal(JsonNode node, String fieldName) {
		if (node.isBoolean() || node.isObject() || node.isArray() || (!node.isNumber() && !node.isString())) {
			throw ProductException.badRequest(
					"INVALID_NUMBER", "Giá trị số không hợp lệ.", Map.of(fieldName, "Không phải số hợp lệ."));
		}
		try {
			return node.isNumber() ? node.decimalValue() : new BigDecimal(node.asString().trim());
		} catch (Exception ex) {
			throw ProductException.badRequest(
					"INVALID_NUMBER", "Giá trị số không hợp lệ.", Map.of(fieldName, "Không phải số hợp lệ."));
		}
	}

	public record CreateProductRequest(
			String productName,
			String sku,
			String barcode,
			String unitCode,
			BigDecimal sellingPrice,
			UUID categoryId,
			BigDecimal initialQuantity) {
	}

	public record StatusChangeRequest(Long expectedVersion) {
	}
}
