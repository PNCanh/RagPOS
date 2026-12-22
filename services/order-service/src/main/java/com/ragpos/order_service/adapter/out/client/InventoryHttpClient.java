package com.ragpos.order_service.adapter.out.client;

import com.ragpos.order_service.application.command.ManageOrderLifecycle.CountLocked;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.LockedLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Inventory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PriceChange;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PriceChanged;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.ReservationExpired;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.StockItem;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnExpression("!'${order.clients.inventory-url:}'.isBlank()")
public class InventoryHttpClient implements Inventory {

    private static final String BASE = "/internal/inventory/reservations";
    private static final String TENANT = "X-Tenant-Id";
    private static final Set<String> STOCK_REFUSALS = Set.of("INSUFFICIENT_STOCK", "COUNT_LOCKED",
            "RESERVATION_REJECTED", "PRODUCT_NOT_FOUND", "PRODUCT_NOT_ACTIVE", "PRODUCT_METADATA_MISMATCH");
    private static final Set<String> RELEASE_CONFLICTS = Set.of("PAYMENT_NOT_CLOSED", "PAYMENT_UNRESOLVED",
            "RESERVATION_PAID", "RESERVATION_ALREADY_COMMITTED");

    private final InternalServiceClient service;
    private final IssueEvidence evidence;

    @Autowired
    public InventoryHttpClient(JdbcClient jdbc, @Value("${order.clients.inventory-url}") String url,
                               @Value("${ORDER_INVENTORY_CREDENTIAL:}") String credential) {
        this(new InternalServiceClient(url, credential),
                (tenant, order, reservation, operation) -> issueEvidence(jdbc, tenant, order, reservation, operation));
    }

    InventoryHttpClient(InternalServiceClient service, IssueEvidence evidence) {
        this.service = service;
        this.evidence = evidence;
    }

    @Override
    public Optional<UUID> reserve(UUID tenantId, UUID orderId, UUID operationId, List<StockItem> items) {
        try {
            Reservation reservation = service.http().post().uri(BASE).header(TENANT, tenantId.toString())
                    .body(new Reserve(tenantId, orderId, operationId, items)).retrieve().body(Reservation.class);
            if (reservation == null || !orderId.equals(reservation.orderId()) || reservation.reservationId() == null) {
                throw new Unavailable("Inventory returned an invalid reservation");
            }
            if ("EXPIRED".equals(reservation.status()) || "RELEASED".equals(reservation.status())) {
                throw new ReservationExpired();
            }
            if (!"ACTIVE".equals(reservation.status()) || !"VERIFIED".equals(reservation.priceVerificationStatus())
                    || reservation.expiresAt() == null) {
                throw new Unavailable("Inventory has not verified this reservation");
            }
            // Persist the reservation ID even after a delayed reply. The atomic payment guarantee enforces expiry.
            return Optional.of(reservation.reservationId());
        } catch (RestClientResponseException exception) {
            Failure failure = failure(exception);
            if (exception.getStatusCode().value() == 409 && failure != null && failure.code() != null) {
                if ("PRICE_CHANGED_BEFORE_RESERVE".equals(failure.code())) {
                    List<PriceChange> lines = failure.lineErrors() == null ? List.of()
                            : failure.lineErrors().stream()
                                    .map(line -> new PriceChange(line.orderItemId(), line.productId(),
                                            line.currentSellingPrice(), line.currentProductStatus(), null)).toList();
                    throw new PriceChanged(lines);
                }
                if ("RESERVATION_EXPIRED_DURING_VERIFICATION".equals(failure.code())) {
                    throw new ReservationExpired();
                }
                if ("COUNT_LOCKED".equals(failure.code()) || "RESERVATION_REJECTED".equals(failure.code())) {
                    List<LockedLine> locked = failure.lineErrors() == null ? List.of() : failure.lineErrors().stream()
                            .filter(line -> "PRODUCT_COUNT_IN_PROGRESS".equals(line.code()))
                            .map(line -> new LockedLine(line.productId(), line.orderItemId(), line.code())).toList();
                    if (!locked.isEmpty() || "COUNT_LOCKED".equals(failure.code())) throw new CountLocked(locked);
                }
                if (STOCK_REFUSALS.contains(failure.code())) {
                    return Optional.empty();
                }
            }
            throw new Unavailable("Inventory reservation result is unavailable");
        } catch (RestClientException exception) {
            throw new Unavailable("Inventory reservation result is unavailable");
        }
    }

    @Override
    public void release(UUID tenantId, UUID orderId, UUID reservationId) {
        try {
            var released = service.http().post().uri(BASE + "/{id}/release", reservationId)
                    .header(TENANT, tenantId.toString())
                    .body(new Release(tenantId, orderId, "close-unpaid:" + reservationId, true, "OTHER",
                            "Order cancelled after payment was closed"))
                    .retrieve().body(Reservation.class);
            if (released != null && reservationId.equals(released.reservationId())
                    && "RELEASED".equals(released.status())) return;
        } catch (RestClientResponseException exception) {
            Failure refusal = failure(exception);
            if (exception.getStatusCode().value() == 409 && refusal != null && refusal.code() != null
                    && RELEASE_CONFLICTS.contains(refusal.code())) {
                throw new Conflict("Inventory rejected release: " + refusal.code());
            }
        } catch (RestClientException exception) {
            // A lost response may hide a committed release. Verify the exact hold below.
        }
        byOrder(tenantId, orderId)
                .filter(row -> reservationId.equals(row.reservationId()) && "RELEASED".equals(row.status())
                        && !Boolean.TRUE.equals(row.requiresReconciliation()))
                .orElseThrow(() -> new Unavailable("Chưa xác nhận nhả giữ. Vui lòng thử lại cùng thao tác."));
    }

    @Override
    public UUID issue(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId) {
        Issue request = evidence.read(tenantId, orderId, reservationId, operationId);
        try {
            Commit result = service.http().post().uri(BASE + "/{id}/issue", reservationId)
                    .header(TENANT, tenantId.toString()).body(request).retrieve().body(Commit.class);
            if (result != null && reservationId.equals(result.reservationId()) && result.stockOperationId() != null
                    && completeLedger(request.items(), result.lineTransactions(), result.stockOperationId())) {
                return result.stockOperationId();
            }
        } catch (RestClientResponseException exception) {
            Failure failure = failure(exception);
            String code = failure == null ? null : failure.code();
            if ("IDEMPOTENCY_CONFLICT".equals(code) || "RESERVATION_LINE_MISMATCH".equals(code)) {
                throw new Conflict("Inventory rejected stock issue: " + code);
            }
            if (exception.getStatusCode().value() == 400 || exception.getStatusCode().value() == 401
                    || exception.getStatusCode().value() == 403) {
                throw new Unavailable("Inventory rejected stock issue");
            }
            // The response can be lost after Inventory commits. Recover from the same reservation's ledger.
        } catch (RestClientException exception) {
            // The response can be lost after Inventory commits. Recover from the same reservation's ledger.
        }
        Optional<Reservation> matching = byOrder(tenantId, orderId)
                .filter(result -> reservationId.equals(result.reservationId()));
        if (matching.isPresent()) {
            Reservation result = matching.get();
            if ("COMMITTED".equals(result.status()) && !Boolean.TRUE.equals(result.requiresReconciliation())
                    && result.stockOperationId() != null
                    && sameQuantities(request.items(), result.items())
                    && completeLedger(request.items(), result.lineTransactions(), result.stockOperationId())) {
                return result.stockOperationId();
            }
            if ("RELEASED".equals(result.status()) || "EXPIRED".equals(result.status())) {
                latePaymentAlert(tenantId, orderId, reservationId, request.paymentId(), request.paidAt());
                throw new Conflict("Payment succeeded after release. Order requires reconciliation.");
            }
        }
        throw new Unavailable("Stock issue could not be confirmed");
    }

    private Optional<Reservation> byOrder(UUID tenantId, UUID orderId) {
        try {
            Reservation reservation = service.http().get()
                    .uri(BASE + "/by-order/{orderId}?tenantId={tenantId}", orderId, tenantId)
                    .header(TENANT, tenantId.toString()).retrieve().body(Reservation.class);
            return Optional.ofNullable(reservation).filter(result -> orderId.equals(result.orderId()));
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new Unavailable("Inventory lookup could not be confirmed");
        } catch (RestClientException exception) {
            throw new Unavailable("Inventory lookup could not be confirmed");
        }
    }

    @Override
    public void requirePayable(UUID tenantId, UUID orderId, UUID reservationId) {
        Reservation reservation = byOrder(tenantId, orderId)
                .orElseThrow(() -> new Unavailable("Inventory has no reservation for this order"));
        if (!reservationId.equals(reservation.reservationId()) || !"ACTIVE".equals(reservation.status())
                || !"VERIFIED".equals(reservation.priceVerificationStatus()) || Boolean.TRUE.equals(reservation.requiresReconciliation())
                || reservation.expiresAt() == null
                || !Instant.now().isBefore(reservation.expiresAt())) {
            throw new Conflict("Giữ hàng đã hết hạn hoặc chưa đủ điều kiện thanh toán.");
        }
    }

    @Override
    public void alertLatePaymentIfReleased(UUID tenantId, UUID orderId, UUID reservationId, UUID paymentId, Instant paidAt) {
        if (reservationId != null) {
            latePaymentAlert(tenantId, orderId, reservationId, paymentId, paidAt);
        }
    }

    private void latePaymentAlert(UUID tenantId, UUID orderId, UUID reservationId, UUID paymentId, Instant paidAt) {
        try {
            service.http().post().uri(BASE + "/{id}/late-payment-alert", reservationId)
                    .header(TENANT, tenantId.toString())
                    .body(new LatePayment(tenantId, orderId, paymentId, paidAt, "Order payment requires reconciliation"))
                    .retrieve().toBodilessEntity();
        } catch (RestClientResponseException exception) {
            Failure rejection = failure(exception);
            if (exception.getStatusCode().value() == 409 && rejection != null
                    && "RESERVATION_NOT_RELEASED".equals(rejection.code())) {
                return;
            }
            throw new Unavailable("Late payment alert could not be confirmed");
        } catch (RestClientException exception) {
            throw new Unavailable("Late payment alert could not be confirmed");
        }
    }

    private static boolean completeLedger(List<IssueLine> items, List<LineTransaction> transactions, UUID operation) {
        if (transactions == null || transactions.size() != items.size()) {
            return false;
        }
        var remaining = new HashSet<>(items.stream().map(item -> new ItemIdentity(item.orderItemId(), item.productId())).toList());
        return transactions.stream().allMatch(line -> line != null && line.saleTransactionId() != null
                && (line.stockOperationId() == null || operation.equals(line.stockOperationId()))
                && remaining.remove(new ItemIdentity(line.orderItemId(), line.productId())));
    }

    private static boolean sameQuantities(List<IssueLine> ordered, List<IssueLine> reserved) {
        return reserved != null && reserved.size() == ordered.size() && ordered.stream().allMatch(item ->
                reserved.stream().anyMatch(line -> line != null && item.orderItemId().equals(line.orderItemId())
                        && item.productId().equals(line.productId()) && line.quantity() != null
                        && item.quantity().compareTo(line.quantity()) == 0));
    }

    private static Issue issueEvidence(JdbcClient jdbc, UUID tenant, UUID order, UUID reservation, UUID operation) {
        PaymentProof payment = jdbc.sql("""
                SELECT payment_id, paid_at FROM orders
                WHERE tenant_id = :tenant AND order_id = :order AND reservation_id = :reservation
                  AND payment_id IS NOT NULL AND paid_at IS NOT NULL
                """).param("tenant", tenant).param("order", order).param("reservation", reservation)
                .query((row, index) -> new PaymentProof(row.getObject("payment_id", UUID.class),
                        row.getObject("paid_at", OffsetDateTime.class).toInstant()))
                .optional().orElseThrow(() -> new Unavailable("Order has no recorded payment proof"));
        List<IssueLine> items = jdbc.sql("""
                SELECT order_item_id, product_id, quantity FROM order_items
                WHERE tenant_id = :tenant AND order_id = :order ORDER BY product_id
                """).param("tenant", tenant).param("order", order)
                .query((row, index) -> new IssueLine(row.getObject("order_item_id", UUID.class),
                        row.getObject("product_id", UUID.class), row.getBigDecimal("quantity"))).list();
        if (items.isEmpty()) {
            throw new Unavailable("Order has no items for stock issue");
        }
        return new Issue(tenant, order, operation, payment.id(), payment.paidAt(), items);
    }

    private static Failure failure(RestClientResponseException exception) {
        try {
            return exception.getResponseBodyAs(Failure.class);
        } catch (RuntimeException invalidResponse) {
            return null;
        }
    }

    interface IssueEvidence {
        Issue read(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId);
    }

    record Reserve(UUID tenantId, UUID orderId, UUID operationId, List<StockItem> items) {}
    record Release(UUID tenantId, UUID orderId, String requestKey, boolean paymentClosedVerified, String reasonCode,
                   String reasonDetail) {}
    record Issue(UUID tenantId, UUID orderId, UUID operationId, UUID paymentId, Instant paidAt, List<IssueLine> items) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record IssueLine(UUID orderItemId, UUID productId, BigDecimal quantity) {}
    record PaymentProof(UUID id, Instant paidAt) {}
    record ItemIdentity(UUID orderItemId, UUID productId) {}
    record LatePayment(UUID tenantId, UUID orderId, UUID paymentId, Instant paidAt, String note) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Reservation(UUID reservationId, UUID orderId, String status, String priceVerificationStatus,
                       Instant expiresAt, Boolean requiresReconciliation, UUID stockOperationId,
                       List<IssueLine> items, List<LineTransaction> lineTransactions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Commit(UUID reservationId, UUID stockOperationId, List<LineTransaction> lineTransactions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LineTransaction(UUID orderItemId, UUID productId, UUID saleTransactionId, UUID stockOperationId) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failure(String code, String errorCode, List<PriceError> lineErrors) {
        @Override
        public String code() {
            return code != null ? code : errorCode;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PriceError(String code, UUID orderItemId, UUID productId, BigDecimal currentSellingPrice, String currentProductStatus) {}
}
