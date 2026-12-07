package com.ragpos.order_service.application.command;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class CreateDraftOrder {

    private final Store store;

    public CreateDraftOrder(Store store) {
        this.store = store;
    }

    public Result execute(UUID tenantId, UUID actorUserId, String requestKey) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(actorUserId, "actorUserId");
        if (requestKey == null || requestKey.isBlank()
                || requestKey.codePointCount(0, requestKey.length()) > 128
                || requestKey.indexOf(0) >= 0) {
            throw new IllegalArgumentException("requestKey must contain 1 to 128 characters without a NUL");
        }
        // Creation has no body. Within a tenant, the actor is the only varying request input.
        return store.create(tenantId, actorUserId, requestKey, fingerprint(actorUserId));
    }

    private String fingerprint(UUID actorUserId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(actorUserId.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Expected SHA-256 to be available", exception);
        }
    }

    public interface Store {
        Result create(UUID tenantId, UUID actorUserId, String requestKey, String requestHash);
    }

    public record Result(UUID orderId, String orderNumber, UUID createdBy, Instant createdAt) {
    }

    public static final class RequestConflict extends RuntimeException {
        public RequestConflict() {
            super("The request key was already used for a different draft order request");
        }
    }
}
