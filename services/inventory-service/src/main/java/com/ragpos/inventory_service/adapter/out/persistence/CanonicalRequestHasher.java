package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

/**
 * Produces stable SHA-256 hashes distinguishing operationType, targetResourceId, action,
 * and normalized canonical payload (V4-01, D2-07).
 */
public final class CanonicalRequestHasher {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private CanonicalRequestHasher() {
	}

	public static String hash(
			InventoryOperationType operationType,
			UUID targetResourceId,
			String action,
			Object canonicalPayload) {
		Map<String, Object> envelope = new LinkedHashMap<>();
		envelope.put("operationType", operationType.name());
		envelope.put("targetResourceId", targetResourceId == null ? null : targetResourceId.toString());
		envelope.put("action", action);
		envelope.put("payload", canonicalizeValue(canonicalPayload));

		String canonicalJson = MAPPER.writeValueAsString(envelope);
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
		}
	}

	private static Object canonicalizeValue(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof BigDecimal bd) {
			BigDecimal normalized = bd.stripTrailingZeros();
			if (normalized.scale() < 0) {
				normalized = normalized.setScale(0);
			}
			return normalized.toPlainString();
		}
		if (value instanceof Enum<?> e) {
			return e.name();
		}
		if (value instanceof UUID u) {
			return u.toString();
		}
		if (value instanceof Map<?, ?> map) {
			TreeMap<String, Object> sorted = new TreeMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (entry.getKey() == null) {
					continue;
				}
				sorted.put(String.valueOf(entry.getKey()), canonicalizeValue(entry.getValue()));
			}
			return sorted;
		}
		if (value instanceof Collection<?> col) {
			List<Object> list = new java.util.ArrayList<>(col.size());
			for (Object item : col) {
				list.add(canonicalizeValue(item));
			}
			return list;
		}
		return value;
	}
}
