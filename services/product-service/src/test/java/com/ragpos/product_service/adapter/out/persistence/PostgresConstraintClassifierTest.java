package com.ragpos.product_service.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

class PostgresConstraintClassifierTest {

	@Test
	void mapsOnlyExactUniqueConstraintsToCorrespondingBusinessErrors() {
		ProductException skuEx = PostgresConstraintClassifier.classifyUniqueViolation(
				uniqueViolation("products_tenant_id_sku_key")).orElseThrow();
		assertEquals(HttpStatus.CONFLICT, skuEx.status());
		assertEquals("SKU_ALREADY_EXISTS", skuEx.code());
		assertEquals(RejectionClass.DEFINITIVE_BUSINESS_REJECTION, skuEx.rejectionClass());

		ProductException barcodeEx = PostgresConstraintClassifier.classifyUniqueViolation(
				uniqueViolation("product_barcode_history_tenant_id_barcode_key")).orElseThrow();
		assertEquals("BARCODE_RESERVED", barcodeEx.code());
		assertEquals(RejectionClass.DEFINITIVE_BUSINESS_REJECTION, barcodeEx.rejectionClass());

		ProductException categoryEx = PostgresConstraintClassifier.classifyUniqueViolation(
				uniqueViolation("categories_tenant_id_category_name_key")).orElseThrow();
		assertEquals("CATEGORY_NAME_DUPLICATE", categoryEx.code());
		assertEquals(RejectionClass.DEFINITIVE_BUSINESS_REJECTION, categoryEx.rejectionClass());

		ProductException opEx = PostgresConstraintClassifier.classifyUniqueViolation(
				uniqueViolation("operation_requests_tenant_id_operation_type_request_key_key")).orElseThrow();
		assertEquals("IDEMPOTENCY_CONFLICT", opEx.code());
		assertEquals(RejectionClass.IDEMPOTENCY_CONFLICT, opEx.rejectionClass());

		assertTrue(PostgresConstraintClassifier.classifyUniqueViolation(
				uniqueViolation("some_unknown_constraint")).isEmpty());
	}

	private static DataIntegrityViolationException uniqueViolation(String constraintName) {
		ServerErrorMessage msg = new ServerErrorMessage("C23505\0n" + constraintName + "\0");
		PSQLException psqlEx = new PSQLException(msg);
		return new DataIntegrityViolationException("duplicate key", psqlEx);
	}
}
