package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.domain.model.OrderLine;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class EditDraftOrder {

    private final Store store;
    private final CountCheck counts;

    public interface CountCheck {
        boolean isCounting(UUID tenant, UUID product);
    }
    private final ObjectProvider<ProductCatalog> catalog;

    public EditDraftOrder(Store store, CountCheck counts, ObjectProvider<ProductCatalog> catalog) {
        this.store = store;
        this.counts = counts;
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
        requireUnlocked(tenantId, productId);
        store.add(tenantId, actorId, orderId, productId, product, quantity);
    }

    public void changeQuantity(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity) {
        requireQuantity(quantity);
        requireUnlocked(tenantId, productId);
        store.changeQuantity(tenantId, actorId, orderId, productId, quantity);
    }

    private void requireUnlocked(UUID tenant, UUID product) {
        if (counts.isCounting(tenant, product)) {
            throw new Conflict("Sản phẩm đang kiểm kê. Bạn có thể bỏ dòng này khỏi giỏ.");
        }
    }

    public void remove(UUID tenantId, UUID actorId, UUID orderId, UUID productId) {
        store.remove(tenantId, actorId, orderId, productId);
    }

    public void setDiscount(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new InvalidItem("Discount amount must be zero or positive");
        }
        if (amount.signum() != 0 && (long) amount.precision() - amount.scale() > 16) {
            throw new InvalidItem("Discount amount exceeds the supported range");
        }
        BigDecimal normalized = amount.stripTrailingZeros();
        if (normalized.scale() > 2) {
            throw new InvalidItem("Discount amount has too many decimal places");
        }
        store.setDiscount(tenantId, actorId, orderId, productId, normalized.setScale(2));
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
        BigDecimal amount = line.grossAmount().setScale(2, RoundingMode.HALF_UP);
        if (amount.precision() > 18) {
            throw new InvalidItem("Line amount exceeds the supported range");
        }
        return amount;
    }

    public interface ProductCatalog {
        Optional<Product> findActive(UUID tenantId, UUID productId);
        List<ProductMatch> lookup(UUID tenantId, String query, String barcode, int limit);
    }

    public record ProductMatch(UUID productId, String sku, String barcode, String productName, String unitCode,
                               int quantityScale, BigDecimal sellingPrice, String currency) {
    }

    public record Product(String sku, String name, String unit, int quantityScale, BigDecimal price, String currency,
                          Long version) {
        public Product(String sku, String name, String unit, int quantityScale, BigDecimal price, String currency) {
            this(sku, name, unit, quantityScale, price, currency, null);
        }
    }

    public interface Store {
        void add(UUID tenantId, UUID actorId, UUID orderId, UUID productId, Product product, BigDecimal quantity);
        void changeQuantity(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity);
        void remove(UUID tenantId, UUID actorId, UUID orderId, UUID productId);
        void setDiscount(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal amount);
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
