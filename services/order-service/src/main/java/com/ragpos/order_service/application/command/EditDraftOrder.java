package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.domain.model.OrderLine;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class EditDraftOrder {

    private final Store store;
    private final ObjectProvider<ProductCatalog> catalog;

    public EditDraftOrder(Store store, ObjectProvider<ProductCatalog> catalog) {
        this.store = store;
        this.catalog = catalog;
    }

    public void add(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity) {
        requireQuantity(quantity);
        ProductCatalog products = catalog.getIfAvailable();
        if (products == null) {
            throw new CatalogUnavailable();
        }
        Product product = products.findActive(tenantId, productId)
                .orElseThrow(() -> new NotFound("Active product not found"));
        store.add(tenantId, actorId, orderId, productId, product, quantity);
    }

    public void changeQuantity(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity) {
        requireQuantity(quantity);
        store.changeQuantity(tenantId, actorId, orderId, productId, quantity);
    }

    public void remove(UUID tenantId, UUID actorId, UUID orderId, UUID productId) {
        store.remove(tenantId, actorId, orderId, productId);
    }

    private static void requireQuantity(BigDecimal quantity) {
        if (quantity == null || quantity.signum() <= 0) {
            throw new InvalidItem("Quantity must be positive");
        }
    }

    public static BigDecimal grossAmount(UUID productId, BigDecimal quantity, BigDecimal price, int quantityScale) {
        OrderLine line;
        try {
            line = new OrderLine(productId, quantity, price);
        } catch (IllegalArgumentException exception) {
            throw new InvalidItem(exception.getMessage());
        }
        if (line.quantity().stripTrailingZeros().scale() > quantityScale) {
            throw new InvalidItem("Quantity exceeds the product's allowed decimal places");
        }
        BigDecimal amount;
        try {
            amount = line.grossAmount().setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new InvalidItem("Line amount requires a rounding policy");
        }
        if (amount.precision() > 18) {
            throw new InvalidItem("Line amount exceeds the supported range");
        }
        return amount;
    }

    public interface ProductCatalog {
        Optional<Product> findActive(UUID tenantId, UUID productId);
    }

    public record Product(String sku, String name, String unit, int quantityScale, BigDecimal price, String currency) {
    }

    public interface Store {
        void add(UUID tenantId, UUID actorId, UUID orderId, UUID productId, Product product, BigDecimal quantity);
        void changeQuantity(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity);
        void remove(UUID tenantId, UUID actorId, UUID orderId, UUID productId);
    }

    public static class NotFound extends RuntimeException {
        public NotFound(String message) {
            super(message);
        }
    }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    public static class CatalogUnavailable extends RuntimeException {
    }

    public static class InvalidItem extends RuntimeException {
        public InvalidItem(String message) {
            super(message);
        }
    }
}
