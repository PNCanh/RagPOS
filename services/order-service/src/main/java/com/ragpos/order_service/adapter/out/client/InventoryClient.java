package com.ragpos.order_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.port.out.InventoryPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class InventoryClient implements InventoryPort {

    private final RestClient inventoryRestClient;

    public InventoryClient(RestClient inventoryRestClient) {
        this.inventoryRestClient = inventoryRestClient;
    }

    private record ReservationResponse(UUID reservationId, String status, Instant expiresAt) {
    }

    private record CommitResponse(UUID reservationId, UUID orderId, UUID stockOperationId) {
    }

    @Override
    public ReservationResult reserve(UUID tenantId, UUID actorUserId, UUID orderId, List<ReservationLine> lines) {
        try {
            ReservationResponse response = inventoryRestClient.post()
                    .uri("/internal/reservations")
                    .headers(h -> {
                        tenantHeaders(h, tenantId, actorUserId);
                        h.set("Idempotency-Key", orderId.toString());
                    })
                    .body(Map.of("orderId", orderId, "lines", lines))
                    .retrieve()
                    .body(ReservationResponse.class);
            if (response == null || response.reservationId() == null) {
                throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Dịch vụ kho trả về kết quả không hợp lệ.");
            }
            return new ReservationResult(response.reservationId(), response.expiresAt());
        } catch (HttpStatusCodeException ex) {
            throw translate(ex, "INVENTORY_REJECTED", "Kho từ chối giữ hàng");
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE",
                    "Dịch vụ kho không phản hồi; đơn chưa được xác nhận. Vui lòng thử lại.");
        }
    }

    @Override
    public Optional<ReservationSnapshot> find(UUID tenantId, UUID actorUserId, UUID reservationId) {
        try {
            ReservationResponse response = inventoryRestClient.get()
                    .uri("/internal/reservations/{id}", reservationId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .retrieve()
                    .body(ReservationResponse.class);
            return response == null ? Optional.empty()
                    : Optional.of(new ReservationSnapshot(response.reservationId(), response.status(), response.expiresAt()));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw translate(ex, "INVENTORY_REJECTED", "Kho trả lỗi khi tra phiếu giữ hàng");
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Dịch vụ kho không phản hồi. Vui lòng thử lại.");
        }
    }

    @Override
    public void release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason) {
        try {
            inventoryRestClient.post()
                    .uri("/internal/reservations/{id}/release", reservationId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .body(Map.of("reason", reason))
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.CONFLICT || ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return; // already released, expired or committed elsewhere: nothing left to free
            }
            throw translate(ex, "INVENTORY_REJECTED", "Kho từ chối giải phóng hàng");
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE",
                    "Dịch vụ kho không phản hồi; chưa giải phóng được hàng giữ. Vui lòng thử lại.");
        }
    }

    @Override
    public CommitOutcome commit(UUID tenantId, UUID actorUserId, UUID reservationId, UUID orderId) {
        try {
            CommitResponse response = inventoryRestClient.post()
                    .uri("/internal/reservations/{id}/commit", reservationId)
                    .headers(h -> {
                        tenantHeaders(h, tenantId, actorUserId);
                        h.set("Idempotency-Key", orderId.toString());
                    })
                    .body(Map.of("orderId", orderId))
                    .retrieve()
                    .body(CommitResponse.class);
            if (response == null || response.stockOperationId() == null) {
                throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Dịch vụ kho trả về kết quả không hợp lệ.");
            }
            return new CommitOutcome(response.stockOperationId());
        } catch (HttpStatusCodeException ex) {
            throw translate(ex, "INVENTORY_REJECTED", "Kho từ chối trừ hàng");
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Dịch vụ kho không phản hồi khi trừ hàng.");
        }
    }

    private static DomainException translate(HttpStatusCodeException ex, String fallbackCode, String fallbackMessage) {
        ApiErrorResponse body = null;
        try {
            body = ex.getResponseBodyAs(ApiErrorResponse.class);
        } catch (RuntimeException ignored) {
            // non-JSON body
        }
        HttpStatus status = ex.getStatusCode().is4xxClientError() ? HttpStatus.CONFLICT : HttpStatus.SERVICE_UNAVAILABLE;
        if (body != null && body.errorCode() != null) {
            return new DomainException(status, body.errorCode(), body.message(), body.fieldErrors() == null ? Map.of() : body.fieldErrors());
        }
        return new DomainException(status, fallbackCode, fallbackMessage + " (" + ex.getStatusCode().value() + ").");
    }

    private static void tenantHeaders(HttpHeaders headers, UUID tenantId, UUID actorUserId) {
        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
        for (int i = 0; i < pairs.length; i += 2) {
            if (!pairs[i + 1].isEmpty()) {
                headers.set(pairs[i], pairs[i + 1]);
            }
        }
    }
}
