package com.ragpos.product_service.adapter.out.persistence;

import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Per-tenant sequential SKU generator (SP000001, SP000002, ...) with row-level FOR UPDATE locking.
 * Skips any SKU already present in products (including DISCONTINUED) and never decreases last_number.
 */
@Component
public class SkuSequenceGenerator {

	private static final Pattern FORMATTED_SKU_PATTERN = Pattern.compile("^SP[0-9]{1,18}$");

	private final JdbcClient jdbc;

	public SkuSequenceGenerator(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Must be called inside an active database transaction.
	 */
	public String nextAvailableSku(UUID tenantId) {
		ensureSequenceRow(tenantId);
		long lastNumber = lockAndReadLastNumber(tenantId);

		long candidate = lastNumber + 1;
		String sku = formatSku(candidate);
		while (skuExists(tenantId, sku)) {
			candidate++;
			sku = formatSku(candidate);
		}

		jdbc.sql("""
				UPDATE product_sku_sequences
				SET last_number = GREATEST(last_number, :nextNumber)
				WHERE tenant_id = :tenantId
				""")
				.param("tenantId", tenantId)
				.param("nextNumber", candidate)
				.update();

		return sku;
	}

	/**
	 * Serializes manual ^SP[0-9]{1,18}$ SKU inserts against concurrent auto-generation
	 * on the same tenant sequence row (V2-03, V3-04). Must be called inside an active transaction.
	 */
	public void lockSequenceForManualSkuIfFormatted(UUID tenantId, String normalizedSku) {
		if (normalizedSku != null && FORMATTED_SKU_PATTERN.matcher(normalizedSku).matches()) {
			ensureSequenceRow(tenantId);
			lockAndReadLastNumber(tenantId);
		}
	}

	public static String formatSku(long number) {
		return String.format("SP%06d", number);
	}

	private void ensureSequenceRow(UUID tenantId) {
		jdbc.sql("""
				INSERT INTO product_sku_sequences (tenant_id, last_number)
				VALUES (:tenantId, 0)
				ON CONFLICT (tenant_id) DO NOTHING
				""")
				.param("tenantId", tenantId)
				.update();
	}

	private long lockAndReadLastNumber(UUID tenantId) {
		return jdbc.sql("""
				SELECT last_number
				FROM product_sku_sequences
				WHERE tenant_id = :tenantId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.query(Long.class)
				.single();
	}

	private boolean skuExists(UUID tenantId, String sku) {
		Boolean exists = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM products
				    WHERE tenant_id = :tenantId AND sku = :sku
				)
				""")
				.param("tenantId", tenantId)
				.param("sku", sku)
				.query(Boolean.class)
				.single();
		return Boolean.TRUE.equals(exists);
	}
}
