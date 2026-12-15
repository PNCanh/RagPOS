package com.ragpos.product_service.application.command;

import com.ragpos.product_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.application.port.out.CategoryStore;
import com.ragpos.product_service.application.port.out.CategoryStore.CategoryRecord;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.service.ProductValidator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Flat category management use case (FR-PROD05, P11-P12, G3, V4-01).
 */
@Service
public class ManageCategory {

	private final CategoryStore store;

	public ManageCategory(CategoryStore store) {
		this.store = store;
	}

	public List<CategoryRecord> list(UUID tenantId, CategoryStatus statusFilter) {
		return store.listByTenant(tenantId, statusFilter);
	}

	public CategoryRecord create(UUID tenantId, UUID actorUserId, String rawRequestKey, String rawCategoryName) {
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String categoryName = ProductValidator.normalizeCategoryName(rawCategoryName);
		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.CREATE_CATEGORY,
				null,
				"create",
				Map.of("categoryName", categoryName));
		return store.create(tenantId, actorUserId, requestKey, requestHash, categoryName);
	}

	public CategoryRecord rename(
			UUID tenantId,
			UUID actorUserId,
			String rawRequestKey,
			UUID categoryId,
			String rawNewName) {
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String categoryName = ProductValidator.normalizeCategoryName(rawNewName);
		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY,
				categoryId,
				"update",
				Map.of("categoryName", categoryName));
		return store.rename(tenantId, actorUserId, requestKey, requestHash, categoryId, categoryName);
	}

	public CategoryRecord deactivate(UUID tenantId, UUID actorUserId, String rawRequestKey, UUID categoryId) {
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY,
				categoryId,
				"deactivate",
				Map.of());
		return store.changeStatus(tenantId, actorUserId, requestKey, requestHash, categoryId, CategoryStatus.INACTIVE);
	}

	public CategoryRecord activate(UUID tenantId, UUID actorUserId, String rawRequestKey, UUID categoryId) {
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY,
				categoryId,
				"activate",
				Map.of());
		return store.changeStatus(tenantId, actorUserId, requestKey, requestHash, categoryId, CategoryStatus.ACTIVE);
	}
}
