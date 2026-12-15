package com.ragpos.product_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.product_service.adapter.out.client.AuthProfileClient;
import com.ragpos.product_service.application.command.ManageCategory;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CategoryControllerTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID userId = UUID.randomUUID();
	private final UUID categoryId = UUID.randomUUID();

	private final AuthProfileClient auth = mock(AuthProfileClient.class);
	private final ManageCategory manageCategory = mock(ManageCategory.class);
	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new CategoryController(auth, manageCategory))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	@Test
	void listsCategoriesWithProductReadAndRejectsMissingPermission() throws Exception {
		authenticate("product.read");
		when(manageCategory.list(tenantId, null)).thenReturn(List.of(
				new CategoryRecord(categoryId, tenantId, "Đồ uống", CategoryStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH)));

		mvc.perform(get("/api/categories").header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].categoryId").value(categoryId.toString()))
				.andExpect(jsonPath("$[0].categoryName").value("Đồ uống"))
				.andExpect(jsonPath("$[0].status").value("ACTIVE"));

		authenticate("inventory.read");
		mvc.perform(get("/api/categories").header("Authorization", "Bearer tok"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));
	}

	@Test
	void createsUpdatesDeactivatesAndActivatesCategoriesWithVerifiedTenantAndIdempotencyKey() throws Exception {
		authenticate("product.manage");
		CategoryRecord created = new CategoryRecord(
				categoryId, tenantId, "Đồ uống", CategoryStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH);
		when(manageCategory.create(tenantId, userId, "key-create", "Đồ uống")).thenReturn(created);

		mvc.perform(post("/api/categories")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-create")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"categoryName\":\"Đồ uống\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.categoryId").value(categoryId.toString()))
				.andExpect(jsonPath("$.status").value("ACTIVE"));

		CategoryRecord renamed = new CategoryRecord(
				categoryId, tenantId, "Nước giải khát", CategoryStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH);
		when(manageCategory.rename(tenantId, userId, "key-rename", categoryId, "Nước giải khát")).thenReturn(renamed);

		mvc.perform(patch("/api/categories/{id}", categoryId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-rename")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"categoryName\":\"Nước giải khát\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.categoryName").value("Nước giải khát"));

		CategoryRecord inactive = new CategoryRecord(
				categoryId, tenantId, "Nước giải khát", CategoryStatus.INACTIVE, Instant.EPOCH, Instant.EPOCH);
		when(manageCategory.deactivate(tenantId, userId, "key-deact", categoryId)).thenReturn(inactive);

		mvc.perform(post("/api/categories/{id}/deactivate", categoryId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-deact"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("INACTIVE"));

		CategoryRecord active = new CategoryRecord(
				categoryId, tenantId, "Nước giải khát", CategoryStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH);
		when(manageCategory.activate(tenantId, userId, "key-act", categoryId)).thenReturn(active);

		mvc.perform(post("/api/categories/{id}/activate", categoryId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-act"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ACTIVE"));

		verify(manageCategory).deactivate(eq(tenantId), eq(userId), eq("key-deact"), eq(categoryId));
		verify(manageCategory).activate(eq(tenantId), eq(userId), eq("key-act"), eq(categoryId));
	}

	@Test
	void mapsDuplicateCategoryNameAndMissingManagePermissionProperly() throws Exception {
		authenticate("product.read");
		mvc.perform(post("/api/categories")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"categoryName\":\"Đồ uống\"}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));
		verifyNoInteractions(manageCategory);

		authenticate("product.manage");
		when(manageCategory.create(tenantId, userId, "key-dup", "Đồ uống"))
				.thenThrow(ProductException.conflict("CATEGORY_NAME_DUPLICATE", "Tên danh mục đã tồn tại trong hộ kinh doanh."));

		mvc.perform(post("/api/categories")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-dup")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"categoryName\":\"Đồ uống\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CATEGORY_NAME_DUPLICATE"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"));
	}

	@Test
	void allows150CharCategoryNameWithOuterWhitespaceForDomainTrimming() throws Exception {
		authenticate("product.manage");
		String name150 = "Đ".repeat(150);
		String padded = "   " + name150 + "   ";
		when(manageCategory.create(tenantId, userId, "key-150", padded))
				.thenReturn(new CategoryRecord(categoryId, tenantId, name150, CategoryStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH));

		mvc.perform(post("/api/categories")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "key-150")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"categoryName\":\"" + padded + "\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.categoryName").value(name150));
	}

	private void authenticate(String... permissions) {
		when(auth.authenticate("Bearer tok", null))
				.thenReturn(new AuthProfileClient.Profile(userId, tenantId, "MANAGER", Set.of(permissions), false, false));
	}
}
