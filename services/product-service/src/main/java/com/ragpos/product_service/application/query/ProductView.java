package com.ragpos.product_service.application.query;

import com.ragpos.product_service.domain.model.ProductStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ProductView(
        UUID productId,
        UUID categoryId,
        String categoryName,
        String sku,
        String barcode,
        String productName,
        String unitCode,
        int quantityScale,
        BigDecimal sellingPrice,
        String currency,
        ProductStatus status,
        Instant updatedAt
) {
}
