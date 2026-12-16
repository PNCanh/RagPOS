package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.adapter.out.client.AuthProfileClient;
import com.ragpos.product_service.application.command.ManageCategory;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Categories", description = "Quản lý danh mục sản phẩm")
@RestController
@RequestMapping("/api/categories")
public class CategoryController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
	private static final String PERMISSION_PRODUCT_READ = "product.read";
	private static final String PERMISSION_PRODUCT_MANAGE = "product.manage";

	private final AuthProfileClient auth;
	private final ManageCategory manageCategory;

	public CategoryController(AuthProfileClient auth, ManageCategory manageCategory) {
		this.auth = auth;
		this.manageCategory = manageCategory;
	}

	@GetMapping
	public ResponseEntity<List<CategoryResponse>> list(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "status", required = false) CategoryStatus status) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_READ);
		List<CategoryResponse> items = manageCategory.list(profile.tenantId(), status)
				.stream()
				.map(CategoryResponse::from)
				.toList();
		return ResponseEntity.ok(items);
	}

	@PostMapping
	public ResponseEntity<CategoryResponse> create(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@Valid @RequestBody CategoryWriteRequest request) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		CategoryRecord created = manageCategory.create(
				profile.tenantId(), profile.userId(), idempotencyKey, request.categoryName());
		return ResponseEntity.status(HttpStatus.CREATED).body(CategoryResponse.from(created));
	}

	@PatchMapping("/{categoryId}")
	public ResponseEntity<CategoryResponse> rename(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID categoryId,
			@Valid @RequestBody CategoryWriteRequest request) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		CategoryRecord updated = manageCategory.rename(
				profile.tenantId(), profile.userId(), idempotencyKey, categoryId, request.categoryName());
		return ResponseEntity.ok(CategoryResponse.from(updated));
	}

	@PostMapping("/{categoryId}/deactivate")
	public ResponseEntity<CategoryResponse> deactivate(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID categoryId) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		CategoryRecord updated = manageCategory.deactivate(
				profile.tenantId(), profile.userId(), idempotencyKey, categoryId);
		return ResponseEntity.ok(CategoryResponse.from(updated));
	}

	@PostMapping("/{categoryId}/activate")
	public ResponseEntity<CategoryResponse> activate(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID categoryId) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_PRODUCT_MANAGE);
		CategoryRecord updated = manageCategory.activate(
				profile.tenantId(), profile.userId(), idempotencyKey, categoryId);
		return ResponseEntity.ok(CategoryResponse.from(updated));
	}

	private AuthProfileClient.Profile requirePermission(String authorization, String cookie, String permission) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(permission)) {
			throw ProductException.forbidden("FORBIDDEN", "Không có quyền thực hiện thao tác này.");
		}
		return profile;
	}

	public record CategoryWriteRequest(
			@NotBlank(message = "Tên danh mục là bắt buộc.")
			String categoryName) {
	}

	public record CategoryResponse(
			UUID categoryId,
			String categoryName,
			CategoryStatus status,
			Instant createdAt,
			Instant updatedAt) {

		public static CategoryResponse from(CategoryRecord record) {
			return new CategoryResponse(
					record.categoryId(),
					record.categoryName(),
					record.status(),
					record.createdAt(),
					record.updatedAt());
		}
	}
}
