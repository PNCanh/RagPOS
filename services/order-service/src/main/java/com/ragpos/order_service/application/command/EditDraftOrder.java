package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.domain.model.OrderLine;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class EditDraftOrder {

    public static final String AMOUNT = "AMOUNT";
    public static final String PERCENT = "PERCENT";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal CENT = new BigDecimal("0.01");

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

    public void setDiscount(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal amount) {
        store.setDiscount(tenantId, actorId, orderId, productId, discountValue(amount));
    }

    /** Discount on the whole order: AMOUNT in currency units or PERCENT of the amount left after line discounts. */
    public void setOrderDiscount(UUID tenantId, UUID actorId, UUID orderId, String type, BigDecimal value) {
        if (!AMOUNT.equals(type) && !PERCENT.equals(type)) {
            throw new InvalidItem("Discount type must be AMOUNT or PERCENT");
        }
        BigDecimal normalized = discountValue(value);
        if (PERCENT.equals(type) && normalized.compareTo(HUNDRED) > 0) {
            throw new InvalidItem("Discount percent cannot exceed 100");
        }
        store.setOrderDiscount(tenantId, actorId, orderId, type, normalized);
    }

    public void clearOrderDiscount(UUID tenantId, UUID actorId, UUID orderId) {
        store.setOrderDiscount(tenantId, actorId, orderId, null, null);
    }

    private static BigDecimal discountValue(BigDecimal amount) {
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
        return normalized.setScale(2);
    }

    /**
     * Amount of the order discount for the given amount after line discounts. A percentage is rounded half up to
     * whole units for VND (no minor unit), else to cents, and never above {@code net}: 100% of 6,172.50 VND is
     * 6,172.50, not 6,173. An AMOUNT larger than {@code net} is a conflict: the cashier must lower the discount
     * first, as with a line discount above its line.
     */
    public static BigDecimal orderDiscountAmount(String type, BigDecimal value, BigDecimal net, String currency) {
        if (type == null) {
            return BigDecimal.ZERO.setScale(2);
        }
        BigDecimal amount = AMOUNT.equals(type) ? value
                : net.multiply(value).divide(HUNDRED, "VND".equals(currency) ? 0 : 2, RoundingMode.HALF_UP).min(net);
        if (amount.compareTo(net) > 0) {
            throw new Conflict("Order discount cannot exceed the amount after line discounts");
        }
        return amount.setScale(2);
    }

    /**
     * As {@link #allocate(BigDecimal, List)}, but in whole units for VND when the amount and every line are whole,
     * so a whole-đồng order discount never leaves fractional đồng on a line (or on its refund).
     */
    public static List<BigDecimal> allocate(BigDecimal amount, List<BigDecimal> nets, String currency) {
        boolean whole = "VND".equals(currency) && isWhole(amount) && nets.stream().allMatch(EditDraftOrder::isWhole);
        return allocate(amount, nets, whole ? BigDecimal.ONE : CENT);
    }

    /**
     * Splits {@code amount} over the lines in proportion to {@code nets} (amount after line discount), in cents,
     * by largest remainder: the shares add up to {@code amount} exactly and no share exceeds its line.
     */
    public static List<BigDecimal> allocate(BigDecimal amount, List<BigDecimal> nets) {
        return allocate(amount, nets, CENT);
    }

    private static boolean isWhole(BigDecimal value) {
        return value.signum() == 0 || value.stripTrailingZeros().scale() <= 0;
    }

    private static List<BigDecimal> allocate(BigDecimal amount, List<BigDecimal> nets, BigDecimal unit) {
        int scale = unit.scale();
        BigDecimal total = nets.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<BigDecimal> shares = new ArrayList<>();
        List<BigDecimal> remainders = new ArrayList<>();
        for (BigDecimal net : nets) {
            BigDecimal exact = total.signum() == 0 ? BigDecimal.ZERO
                    : net.multiply(amount).divide(total, 12, RoundingMode.DOWN);
            BigDecimal share = exact.setScale(scale, RoundingMode.DOWN);
            shares.add(share);
            remainders.add(exact.subtract(share));
        }
        int units = amount.subtract(shares.stream().reduce(BigDecimal.ZERO, BigDecimal::add))
                .movePointRight(scale).intValueExact();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < nets.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparing((Integer i) -> remainders.get(i)).reversed()
                .thenComparing(Comparator.comparing((Integer i) -> nets.get(i)).reversed()));
        for (int k = 0; k < units; k++) {
            int i = order.get(k);
            shares.set(i, shares.get(i).add(unit));
        }
        return shares.stream().map(share -> share.setScale(2)).toList();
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
        /** {@code type} and {@code value} both null remove the order discount. */
        void setOrderDiscount(UUID tenantId, UUID actorId, UUID orderId, String type, BigDecimal value);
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
