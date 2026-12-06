package com.ragpos.inventory_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.SalesPort;
import com.ragpos.inventory_service.application.port.out.SalesPort.ReceivedLine;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory stand-in for order-service's payment-state and returns endpoints. */
@TestConfiguration
public class StubSalesConfig {

    public record StockReceived(UUID returnId, List<ReceivedLine> lines, UUID stockOperationId) {
    }

    public static class InMemorySalesPort implements SalesPort {
        public final Map<UUID, OrderPaymentState> states = new ConcurrentHashMap<>();
        public final Map<UUID, ReturnSnapshot> returns = new ConcurrentHashMap<>();
        public final List<StockReceived> received = new ArrayList<>();
        /** When true, stock-received answers 503 like a Sales outage. */
        public boolean stockReceivedUnavailable;

        public void reset() {
            states.clear();
            returns.clear();
            received.clear();
            stockReceivedUnavailable = false;
        }

        public void set(UUID orderId, String paymentState) {
            states.put(orderId, new OrderPaymentState(orderId, "AWAITING_PAYMENT", null, paymentState));
        }

        @Override
        public Optional<OrderPaymentState> paymentState(UUID tenantId, UUID orderId) {
            return Optional.ofNullable(states.get(orderId));
        }

        @Override
        public Optional<ReturnSnapshot> findReturn(UUID tenantId, UUID returnId) {
            return Optional.ofNullable(returns.get(returnId));
        }

        /** Mimics Sales: cumulative per line, never above approved, the return completes once every line is back. */
        @Override
        public void reportStockReceived(UUID tenantId, UUID actorUserId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId) {
            if (stockReceivedUnavailable) {
                throw DomainException.serviceUnavailable("SALES_UNAVAILABLE", "Dich vu ban hang khong phan hoi.");
            }
            ReturnSnapshot snapshot = returns.get(returnId);
            if (snapshot == null) {
                throw DomainException.notFound("RETURN_NOT_FOUND", "Khong tim thay yeu cau tra hang.");
            }
            List<ReturnLine> updated = new ArrayList<>();
            boolean all = true;
            for (ReturnLine line : snapshot.items()) {
                BigDecimal quantity = lines.stream().filter(l -> l.returnItemId().equals(line.returnItemId()))
                        .map(ReceivedLine::receivedQuantity).findFirst().orElse(line.receivedQuantity());
                if (quantity.compareTo(line.approvedQuantity()) > 0) {
                    throw DomainException.conflict("RECEIVED_EXCEEDS_APPROVED", "So luong nhan ve vuot so luong duoc duyet tra.");
                }
                if (quantity.compareTo(line.approvedQuantity()) < 0) {
                    all = false;
                }
                updated.add(new ReturnLine(line.returnItemId(), line.orderItemId(), line.productId(), line.sku(), line.productName(),
                        line.unitCode(), line.quantityScale(), line.approvedQuantity(), quantity));
            }
            returns.put(returnId, new ReturnSnapshot(snapshot.returnId(), snapshot.orderId(), snapshot.orderNumber(),
                    all ? "COMPLETED" : snapshot.status(), all ? "RECEIVED" : "PARTIAL", snapshot.stockOperationId(), updated));
            received.add(new StockReceived(returnId, List.copyOf(lines), stockOperationId));
        }
    }

    @Bean
    @Primary
    InMemorySalesPort inMemorySalesPort() {
        return new InMemorySalesPort();
    }
}
