package com.ragpos.product_service.application.port.in;

import com.ragpos.product_service.application.query.PageResult;
import com.ragpos.product_service.application.query.ProductView;
import com.ragpos.product_service.domain.model.ProductStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface ProductUseCase {

    record CreateProductCommand(
            String sku, String barcode, String productName, UUID categoryId, String unitCode,
            int quantityScale, BigDecimal sellingPrice, String currency) {
    }

    /** Unit and quantity scale are fixed after creation (SRS 3.3.21: no unit change once stock exists). */
    record UpdateProductCommand(
            String barcode, String productName, UUID categoryId, BigDecimal sellingPrice, ProductStatus status) {
    }

    PageResult<ProductView> search(UUID tenantId, String query, UUID categoryId, ProductStatus status,
                                   List<UUID> productIds, int page, int size);

    ProductView get(UUID tenantId, UUID productId);

    List<ProductView> batch(UUID tenantId, List<UUID> productIds);

    ProductView create(UUID tenantId, UUID actorUserId, CreateProductCommand command);

    ProductView update(UUID tenantId, UUID actorUserId, UUID productId, UpdateProductCommand command);
}
