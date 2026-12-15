package com.ragpos.product_service.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.product_service.application.port.out.CategoryStore;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcCategoryStore implements CategoryStore {

	private static final String SOURCE_SERVICE = "product-service";

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final ObjectMapper objectMapper;

	public JdbcCategoryStore(JdbcClient jdbc, OperationRequestSupport operations, ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.objectMapper = objectMapper;
	}

	@Override
	public List<CategoryRecord> listByTenant(UUID tenantId, CategoryStatus statusFilter) {
		if (statusFilter == null) {
			return jdbc.sql("""
					SELECT category_id, tenant_id, category_name, status, created_at, updated_at
					FROM categories
					WHERE tenant_id = :tenantId
					ORDER BY category_name ASC
					""")
					.param("tenantId", tenantId)
					.query(JdbcCategoryStore::mapRow)
					.list();
		}
		return jdbc.sql("""
				SELECT category_id, tenant_id, category_name, status, created_at, updated_at
				FROM categories
				WHERE tenant_id = :tenantId AND status = :status
				ORDER BY category_name ASC
				""")
				.param("tenantId", tenantId)
				.param("status", statusFilter.name())
				.query(JdbcCategoryStore::mapRow)
				.list();
	}

	@Override
	public Optional<CategoryRecord> findById(UUID tenantId, UUID categoryId) {
		return jdbc.sql("""
				SELECT category_id, tenant_id, category_name, status, created_at, updated_at
				FROM categories
				WHERE tenant_id = :tenantId AND category_id = :categoryId
				""")
				.param("tenantId", tenantId)
				.param("categoryId", categoryId)
				.query(JdbcCategoryStore::mapRow)
				.optional();
	}

	@Override
	@Transactional
	public CategoryRecord create(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			String categoryName) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				tenantId, ProductOperationType.CREATE_CATEGORY, requestKey, requestHash, actorUserId, SOURCE_SERVICE);
		if (!claim.claimed()) {
			return deserializeSnapshot(claim.existingResultJson());
		}

		CategoryRecord created;
		try {
			created = jdbc.sql("""
					INSERT INTO categories (tenant_id, category_name, status)
					VALUES (:tenantId, :categoryName, 'ACTIVE')
					RETURNING category_id, tenant_id, category_name, status, created_at, updated_at
					""")
					.param("tenantId", tenantId)
					.param("categoryName", categoryName)
					.query(JdbcCategoryStore::mapRow)
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
		}

		CategoryAuditEntry audit = new CategoryAuditEntry(
				"CREATE", actorUserId, created.createdAt(), null, CategoryStateSnapshot.from(created));
		operations.markSucceeded(tenantId, claim.operationId(), serializeSnapshot(created, audit));
		return created;
	}

	@Override
	@Transactional
	public CategoryRecord rename(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			UUID categoryId,
			String newCategoryName) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				tenantId, ProductOperationType.UPDATE_CATEGORY, requestKey, requestHash, actorUserId, SOURCE_SERVICE, categoryId);
		if (!claim.claimed()) {
			return deserializeSnapshot(claim.existingResultJson());
		}

		CategoryRecord before = lockByIdForUpdate(tenantId, categoryId)
				.orElseThrow(() -> ProductException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục."));

		CategoryRecord updated;
		try {
			updated = jdbc.sql("""
					UPDATE categories
					SET category_name = :categoryName, updated_at = now()
					WHERE tenant_id = :tenantId AND category_id = :categoryId
					RETURNING category_id, tenant_id, category_name, status, created_at, updated_at
					""")
					.param("tenantId", tenantId)
					.param("categoryId", categoryId)
					.param("categoryName", newCategoryName)
					.query(JdbcCategoryStore::mapRow)
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw PostgresConstraintClassifier.classifyUniqueViolation(ex).orElseThrow(() -> ex);
		}

		CategoryAuditEntry audit = new CategoryAuditEntry(
				"RENAME", actorUserId, updated.updatedAt(), CategoryStateSnapshot.from(before), CategoryStateSnapshot.from(updated));
		operations.markSucceeded(tenantId, claim.operationId(), serializeSnapshot(updated, audit));
		return updated;
	}

	@Override
	@Transactional
	public CategoryRecord changeStatus(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			UUID categoryId,
			CategoryStatus targetStatus) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplay(
				tenantId, ProductOperationType.UPDATE_CATEGORY, requestKey, requestHash, actorUserId, SOURCE_SERVICE, categoryId);
		if (!claim.claimed()) {
			return deserializeSnapshot(claim.existingResultJson());
		}

		CategoryRecord before = lockByIdForUpdate(tenantId, categoryId)
				.orElseThrow(() -> ProductException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục."));

		CategoryRecord updated = jdbc.sql("""
				UPDATE categories
				SET status = :status, updated_at = now()
				WHERE tenant_id = :tenantId AND category_id = :categoryId
				RETURNING category_id, tenant_id, category_name, status, created_at, updated_at
				""")
				.param("tenantId", tenantId)
				.param("categoryId", categoryId)
				.param("status", targetStatus.name())
				.query(JdbcCategoryStore::mapRow)
				.single();

		String action = targetStatus == CategoryStatus.INACTIVE ? "DEACTIVATE" : "ACTIVATE";
		CategoryAuditEntry audit = new CategoryAuditEntry(
				action, actorUserId, updated.updatedAt(), CategoryStateSnapshot.from(before), CategoryStateSnapshot.from(updated));
		operations.markSucceeded(tenantId, claim.operationId(), serializeSnapshot(updated, audit));
		return updated;
	}

	private Optional<CategoryRecord> lockByIdForUpdate(UUID tenantId, UUID categoryId) {
		return jdbc.sql("""
				SELECT category_id, tenant_id, category_name, status, created_at, updated_at
				FROM categories
				WHERE tenant_id = :tenantId AND category_id = :categoryId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("categoryId", categoryId)
				.query(JdbcCategoryStore::mapRow)
				.optional();
	}

	private String serializeSnapshot(CategoryRecord record, CategoryAuditEntry audit) {
		StoredCategoryResult stored = new StoredCategoryResult(
				record.categoryId(),
				record.categoryId(),
				record.tenantId(),
				record.categoryName(),
				record.status(),
				record.createdAt(),
				record.updatedAt(),
				audit);
		return objectMapper.writeValueAsString(stored);
	}

	private CategoryRecord deserializeSnapshot(String json) {
		if (json == null || json.isBlank()) {
			throw ProductException.serviceUnavailable("OPERATION_RESULT_MISSING", "Không thể đọc kết quả thao tác đã lưu.");
		}
		StoredCategoryResult stored = objectMapper.readValue(json, StoredCategoryResult.class);
		return new CategoryRecord(
				stored.categoryId(),
				stored.tenantId(),
				stored.categoryName(),
				stored.status(),
				stored.createdAt(),
				stored.updatedAt());
	}

	private static CategoryRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
		return new CategoryRecord(
				rs.getObject("category_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				rs.getString("category_name"),
				CategoryStatus.valueOf(rs.getString("status")),
				toInstant(rs.getTimestamp("created_at")),
				toInstant(rs.getTimestamp("updated_at")));
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredCategoryResult(
			UUID resourceId,
			UUID categoryId,
			UUID tenantId,
			String categoryName,
			CategoryStatus status,
			Instant createdAt,
			Instant updatedAt,
			CategoryAuditEntry audit) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record CategoryAuditEntry(
			String action,
			UUID actorUserId,
			Instant occurredAt,
			CategoryStateSnapshot before,
			CategoryStateSnapshot after) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record CategoryStateSnapshot(String categoryName, CategoryStatus status) {
		static CategoryStateSnapshot from(CategoryRecord record) {
			return new CategoryStateSnapshot(record.categoryName(), record.status());
		}
	}
}
