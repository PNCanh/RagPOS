package com.ragpos.common.idempotency;

import com.ragpos.common.web.DomainException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Implements the SRS §5.3.10.1 operation_requests contract on the owning service's database.
 * <p>
 * Must be called inside the caller's transaction: the PROCESSING row, the business writes and the
 * SUCCEEDED update commit or roll back together, so a failed attempt leaves no row and a retry can run.
 * A concurrent duplicate blocks on the unique index until the first commits, then receives the stored result.
 */
public class IdempotencyService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public IdempotencyService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /**
     * @param work receives the operation id (to reference from ledgers such as stock_transactions) and returns the result.
     */
    public <T> T execute(IdempotentRequest request, Class<T> resultType, Function<UUID, T> work) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("IdempotencyService.execute must run inside a transaction");
        }
        UUID operationId = UUID.randomUUID();
        // ON CONFLICT DO NOTHING instead of catching the unique violation: PostgreSQL would otherwise abort the
        // surrounding transaction and the replay SELECT below could not run.
        int inserted = jdbc.update("""
                INSERT INTO operation_requests
                  (operation_id, tenant_id, operation_type, request_key, request_hash, actor_user_id, source_service, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PROCESSING')
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """,
                operationId, request.tenantId(), request.operationType(), request.requestKey(),
                request.requestHash(), request.actorUserId(), request.sourceService());
        if (inserted == 0) {
            return replay(request, resultType);
        }
        T result = work.apply(operationId);
        jdbc.update("""
                UPDATE operation_requests SET status = 'SUCCEEDED', result_data = ?::jsonb, updated_at = now()
                WHERE operation_id = ?
                """, toJson(result), operationId);
        return result;
    }

    private <T> T replay(IdempotentRequest request, Class<T> resultType) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT request_hash, status, result_data::text AS result_data
                FROM operation_requests WHERE tenant_id = ? AND operation_type = ? AND request_key = ?
                """, request.tenantId(), request.operationType(), request.requestKey());
        if (rows.isEmpty()) {
            throw DomainException.conflict("OPERATION_IN_PROGRESS", "Thao tác đang được xử lý. Vui lòng thử lại sau.");
        }
        Map<String, Object> row = rows.getFirst();
        if (!request.requestHash().equals(row.get("request_hash"))) {
            throw DomainException.conflict("IDEMPOTENCY_KEY_REUSED",
                    "Mã yêu cầu đã được dùng cho nội dung khác. Vui lòng tạo yêu cầu mới.");
        }
        String status = String.valueOf(row.get("status"));
        if ("SUCCEEDED".equals(status)) {
            return fromJson((String) row.get("result_data"), resultType);
        }
        throw DomainException.conflict("OPERATION_IN_PROGRESS", "Thao tác đang được xử lý hoặc chờ đối chiếu. Vui lòng thử lại sau.");
    }

    public String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    private <T> T fromJson(String json, Class<T> type) {
        if (json == null || type == Void.class) {
            return null;
        }
        return objectMapper.readValue(json, type);
    }

    /** SHA-256 over the authenticated actor and the canonical JSON of the business payload. */
    public String hash(UUID actorUserId, Object payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(String.valueOf(actorUserId).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '|');
            digest.update(toJson(payload).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
