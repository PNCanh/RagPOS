package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcOperationLookupBackend implements AuthorizingOperationLookupStore.Backend {

	private final JdbcClient jdbc;

	public JdbcOperationLookupBackend(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<RawOperationRow> findOperation(UUID tenantId, ProductOperationType type, String requestKey) {
		return jdbc.sql("""
				SELECT actor_user_id,
				       status,
				       COALESCE(result_data ->> 'resourceId', result_data ->> 'productId', result_data ->> 'categoryId') AS resource_id,
				       COALESCE(result_data ->> 'resourceCode', result_data ->> 'sku', result_data ->> 'status') AS resource_code,
				       result_data ->> 'errorCode' AS error_code,
				       result_data ->> 'rejectionClass' AS rejection_class,
				       error_message,
				       updated_at
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND operation_type = :operationType
				  AND request_key = :requestKey
				""")
				.param("tenantId", tenantId)
				.param("operationType", type.name())
				.param("requestKey", requestKey)
				.query((rs, rowNum) -> {
					String rawResourceId = rs.getString("resource_id");
					UUID resourceId = rawResourceId == null || rawResourceId.isBlank() ? null : UUID.fromString(rawResourceId);
					Timestamp updatedTs = rs.getTimestamp("updated_at");
					Instant updatedAt = updatedTs == null ? null : updatedTs.toInstant();
					return new RawOperationRow(
							rs.getObject("actor_user_id", UUID.class),
							rs.getString("status"),
							resourceId,
							rs.getString("resource_code"),
							rs.getString("error_code"),
							rs.getString("rejection_class"),
							rs.getString("error_message"),
							updatedAt);
				})
				.optional();
	}

	@Override
	public Optional<IntentSnapshot> findInitialStockIntent(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT intent_type, status
				FROM product_initial_stock_intents
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new IntentSnapshot(
						InitialStockIntentType.valueOf(rs.getString("intent_type")),
						InitialStockStatus.valueOf(rs.getString("status"))))
				.optional();
	}
}
