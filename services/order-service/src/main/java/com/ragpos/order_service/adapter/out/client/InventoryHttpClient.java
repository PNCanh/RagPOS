package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Inventory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.StockItem;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Inventory reservations over /internal/inventory/reservations (shared secret via ragpos-common).
 * Idempotency-Key of a reserve is the order operation id; order_item_id is resolved from order_items (D9).
 */
@Component
@ConditionalOnExpression("!'${order.clients.inventory-url:}'.isBlank()")
public class InventoryHttpClient implements Inventory {

    private static final Set<String> DEFINITIVE_REFUSALS = Set.of("INSUFFICIENT_STOCK", "COUNT_LOCKED");
    private static final String BASE = "/internal/inventory/reservations";

    private final RestClient client;
    private final ItemIds itemIds;

    @Autowired
    public InventoryHttpClient(InternalRestClientFactory factory, JdbcClient jdbc,
                               @Value("${order.clients.inventory-url}") String url) {
        this(factory.forBaseUrl(url), (tenantId, orderId) -> orderItemIds(jdbc, tenantId, orderId));
    }

    InventoryHttpClient(RestClient client, ItemIds itemIds) {
        this.client = client;
        this.itemIds = itemIds;
    }

    /** productId to order_item_id for one order (D9). */
    interface ItemIds {
        Map<UUID, UUID> find(UUID tenantId, UUID orderId);
    }

    @Override
    public Optional<UUID> reserve(UUID tenantId, UUID orderId, UUID operationId, List<StockItem> items) {
        Map<UUID, UUID> itemIds = this.itemIds.find(tenantId, orderId);
        List<Line> lines = items.stream().map(item -> {
            UUID itemId = itemIds.get(item.productId());
            if (itemId == null) {
                throw new Unavailable("Order item for product " + item.productId() + " not found");
            }
            return new Line(itemId, item.productId(), item.quantity());
        }).toList();
        try {
            Reservation reservation = client.post().uri(BASE)
                    .headers(h -> tenant(h, tenantId))
                    .header("Idempotency-Key", operationId.toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Reserve(orderId, lines))
                    .retrieve().body(Reservation.class);
            if (reservation == null || reservation.reservationId() == null) {
                throw unavailable("Inventory returned no reservation");
            }
            return Optional.of(reservation.reservationId());
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 409 && DEFINITIVE_REFUSALS.contains(errorCode(exception))) {
                return Optional.empty();
            }
            throw unavailable("Inventory reservation result is unavailable");
        } catch (RestClientException exception) {
            throw unavailable("Inventory reservation result is unavailable");
        }
    }

    @Override
    public void release(UUID tenantId, UUID orderId, UUID reservationId) {
        try {
            client.post().uri(BASE + "/{id}/release", reservationId)
                    .headers(h -> tenant(h, tenantId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("reason", "Order cancelled"))
                    .retrieve().toBodilessEntity();
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 409 && "RESERVATION_COMMITTED".equals(errorCode(exception))) {
                throw new Conflict("Reservation is already committed");
            }
            throw unavailable("Inventory release could not be confirmed");
        } catch (RestClientException exception) {
            throw unavailable("Inventory release could not be confirmed");
        }
    }

    @Override
    public UUID issue(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId) {
        try {
            Commit commit = client.post().uri(BASE + "/{id}/commit", reservationId)
                    .headers(h -> tenant(h, tenantId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("orderId", orderId))
                    .retrieve().body(Commit.class);
            if (commit == null || commit.stockOperationId() == null) {
                throw unavailable("Inventory returned no stock operation");
            }
            return commit.stockOperationId();
        } catch (RestClientResponseException exception) {
            String code = exception.getStatusCode().value() == 409 ? errorCode(exception) : null;
            if ("ORDER_MISMATCH".equals(code) || "RESERVATION_NOT_ACTIVE".equals(code)) {
                throw new Conflict("Inventory reported " + code + " and needs reconciliation");
            }
            throw unavailable("Stock issue could not be confirmed");
        } catch (RestClientException exception) {
            throw unavailable("Stock issue could not be confirmed");
        }
    }

    private static Map<UUID, UUID> orderItemIds(JdbcClient jdbc, UUID tenantId, UUID orderId) {
        Map<UUID, UUID> ids = new HashMap<>();
        jdbc.sql("""
                SELECT product_id, order_item_id FROM order_items
                WHERE tenant_id = :tenant AND order_id = :order
                """).param("tenant", tenantId).param("order", orderId)
                .query((row, index) -> ids.put(row.getObject("product_id", UUID.class),
                        row.getObject("order_item_id", UUID.class))).list();
        return ids;
    }

    private static void tenant(org.springframework.http.HttpHeaders headers, UUID tenantId) {
        String[] pair = InternalRestClientFactory.tenantHeaders(tenantId, null);
        headers.set(pair[0], pair[1]);
    }

    private static String errorCode(RestClientResponseException exception) {
        try {
            Failure failure = exception.getResponseBodyAs(Failure.class);
            return failure == null ? null : failure.errorCode();
        } catch (RuntimeException invalidResponse) {
            return null;
        }
    }

    private static Unavailable unavailable(String message) {
        return new Unavailable(message);
    }

    record Reserve(UUID orderId, List<Line> lines) {
    }

    record Line(UUID orderItemId, UUID productId, BigDecimal quantity) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Reservation(UUID reservationId, Instant expiresAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Commit(UUID stockOperationId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failure(String errorCode) {
    }
}
