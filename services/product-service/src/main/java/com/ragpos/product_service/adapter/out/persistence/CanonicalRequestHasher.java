package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.domain.model.ProductOperationType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Deterministic SHA-256 request hasher for G3 idempotency (addresses V4-01 & D2-07).
 * Includes operationType, targetResourceId, action, and canonicalized payload.
 * Preserves explicit null map entries so clearing a field (key -> null) hashes differently from omitting the key.
 */
public final class CanonicalRequestHasher {

	private CanonicalRequestHasher() {
	}

	public static String hash(
			ProductOperationType operationType,
			UUID targetResourceId,
			String action,
			Map<String, Object> canonicalPayload) {
		StringBuilder sb = new StringBuilder(128);
		sb.append("{\"action\":");
		appendJsonString(sb, action == null ? "" : action.trim().toLowerCase(Locale.ROOT));
		sb.append(",\"operationType\":");
		appendJsonString(sb, operationType.name());
		sb.append(",\"payload\":");
		appendCanonicalValue(sb, canonicalPayload == null ? Map.of() : canonicalPayload);
		sb.append(",\"targetResourceId\":");
		appendJsonString(sb, targetResourceId == null ? "" : targetResourceId.toString());
		sb.append('}');

		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] bytes = digest.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(bytes);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
		}
	}

	private static void appendCanonicalValue(StringBuilder sb, Object value) {
		if (value == null) {
			sb.append("null");
		} else if (value instanceof String s) {
			appendJsonString(sb, s);
		} else if (value instanceof BigDecimal bd) {
			BigDecimal normalized = bd.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO : bd.stripTrailingZeros();
			appendJsonString(sb, normalized.toPlainString());
		} else if (value instanceof Number || value instanceof Boolean) {
			sb.append(value);
		} else if (value instanceof Enum<?> e) {
			appendJsonString(sb, e.name());
		} else if (value instanceof UUID u) {
			appendJsonString(sb, u.toString());
		} else if (value instanceof Map<?, ?> map) {
			TreeMap<String, Object> sorted = new TreeMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (entry.getKey() != null) {
					sorted.put(entry.getKey().toString(), entry.getValue());
				}
			}
			sb.append('{');
			boolean first = true;
			for (Map.Entry<String, Object> entry : sorted.entrySet()) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				appendJsonString(sb, entry.getKey());
				sb.append(':');
				appendCanonicalValue(sb, entry.getValue());
			}
			sb.append('}');
		} else if (value instanceof Collection<?> col) {
			sb.append('[');
			boolean first = true;
			for (Object item : col) {
				if (!first) {
					sb.append(',');
				}
				first = false;
				appendCanonicalValue(sb, item);
			}
			sb.append(']');
		} else {
			appendJsonString(sb, value.toString());
		}
	}

	private static void appendJsonString(StringBuilder sb, String value) {
		sb.append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format("\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
	}
}
