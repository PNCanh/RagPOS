package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.domain.model.ProductException;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Inspects PostgreSQL SQLSTATE 23505 unique violation constraint names to distinguish
 * SKU, barcode, category name, and idempotency conflicts accurately (V2-03, V3-04).
 */
public final class PostgresConstraintClassifier {

	private static final String UNIQUE_VIOLATION_SQLSTATE = "23505";

	private PostgresConstraintClassifier() {
	}

	public static Optional<ProductException> classifyUniqueViolation(DataIntegrityViolationException ex) {
		return extractConstraintName(ex).flatMap(constraint -> switch (constraint) {
			case "products_tenant_id_sku_key" ->
					Optional.of(ProductException.conflict("SKU_ALREADY_EXISTS", "Mã SKU đã tồn tại trong hộ kinh doanh."));
			case "product_barcode_history_tenant_id_barcode_key", "products_tenant_id_barcode_key" ->
					Optional.of(ProductException.conflict("BARCODE_RESERVED", "Mã vạch đã được sử dụng hoặc bảo lưu trong hộ kinh doanh."));
			case "categories_tenant_id_category_name_key" ->
					Optional.of(ProductException.conflict("CATEGORY_NAME_DUPLICATE", "Tên danh mục đã tồn tại trong hộ kinh doanh."));
			case "operation_requests_tenant_id_operation_type_request_key_key" ->
					Optional.of(ProductException.idempotencyConflict("Khóa chống lặp đã được sử dụng cho yêu cầu khác."));
			default -> Optional.empty();
		});
	}

	public static Optional<String> extractConstraintName(Throwable throwable) {
		Throwable current = throwable;
		while (current != null) {
			if (current instanceof SQLException sqlEx && UNIQUE_VIOLATION_SQLSTATE.equals(sqlEx.getSQLState())) {
				String constraint = readPostgresConstraint(sqlEx);
				if (constraint != null && !constraint.isBlank()) {
					return Optional.of(constraint);
				}
			}
			current = current.getCause();
		}
		return Optional.empty();
	}

	private static String readPostgresConstraint(SQLException sqlEx) {
		try {
			Method getServerErrorMessage = sqlEx.getClass().getMethod("getServerErrorMessage");
			Object serverError = getServerErrorMessage.invoke(sqlEx);
			if (serverError == null) {
				return null;
			}
			Method getConstraint = serverError.getClass().getMethod("getConstraint");
			Object constraint = getConstraint.invoke(serverError);
			return constraint == null ? null : constraint.toString();
		} catch (ReflectiveOperationException ignored) {
			return null;
		}
	}
}
