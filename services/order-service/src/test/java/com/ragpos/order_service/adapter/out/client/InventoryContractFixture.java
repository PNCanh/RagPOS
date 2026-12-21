package com.ragpos.order_service.adapter.out.client;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import tools.jackson.databind.json.JsonMapper;

public final class InventoryContractFixture {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private InventoryContractFixture() {}

    public static StubServer.Reply reserve(StubServer.Call call, UUID reservation) {
        var request = JSON.readTree(call.body());
        return active(reservation, request.path("orderId").asText());
    }

    public static StubServer.Reply active(UUID reservation, String order) {
        return new StubServer.Reply(200, """
                {"reservationId":"%s","orderId":"%s","status":"ACTIVE","priceVerificationStatus":"VERIFIED","expiresAt":"%s"}
                """.formatted(reservation, order, Instant.now().plusSeconds(600)));
    }

    public static StubServer.Reply issue(StubServer.Call call, UUID reservation, UUID stockOperation) {
        var request = JSON.readTree(call.body());
        if (!request.hasNonNull("paymentId") || !request.hasNonNull("paidAt") || !request.hasNonNull("operationId")
                || !request.path("items").isArray() || request.path("items").isEmpty()) {
            return new StubServer.Reply(400, "{\"code\":\"PAYMENT_PROOF_REQUIRED\"}");
        }
        var transactions = StreamSupport.stream(request.path("items").spliterator(), false)
                .map(item -> Map.of("orderItemId", item.path("orderItemId").asText(),
                        "productId", item.path("productId").asText(), "saleTransactionId", UUID.randomUUID())).toList();
        return new StubServer.Reply(200, JSON.writeValueAsString(Map.of("reservationId", reservation,
                "stockOperationId", stockOperation, "lineTransactions", transactions)));
    }
}
