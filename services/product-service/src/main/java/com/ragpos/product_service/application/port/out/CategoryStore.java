package com.ragpos.product_service.application.port.out;

import com.ragpos.product_service.domain.model.CategoryStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CategoryStore {

	List<CategoryRecord> listByTenant(UUID tenantId, CategoryStatus statusFilter);

	Optional<CategoryRecord> findById(UUID tenantId, UUID categoryId);

	CategoryRecord create(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			String categoryName);

	CategoryRecord rename(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			UUID categoryId,
			String newCategoryName);

	CategoryRecord changeStatus(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			UUID categoryId,
			CategoryStatus targetStatus);

	record CategoryRecord(
			UUID categoryId,
			UUID tenantId,
			String categoryName,
			CategoryStatus status,
			Instant createdAt,
			Instant updatedAt) {
	}
}
