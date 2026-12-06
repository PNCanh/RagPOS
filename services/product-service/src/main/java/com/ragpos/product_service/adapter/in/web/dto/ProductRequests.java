package com.ragpos.product_service.adapter.in.web.dto;

import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public final class ProductRequests {

    private ProductRequests() {
    }

    public record CreateCategory(@NotBlank(message = "Vui lòng nhập tên danh mục.") String categoryName) {
    }

    public record UpdateCategory(String categoryName, CategoryStatus status) {
    }

    public record CreateProduct(
            @NotBlank(message = "Vui lòng nhập mã SKU.") String sku,
            String barcode,
            @NotBlank(message = "Vui lòng nhập tên sản phẩm.") String productName,
            UUID categoryId,
            @NotBlank(message = "Vui lòng nhập đơn vị tính.") String unitCode,
            @Min(value = 0, message = "Độ chính xác từ 0 đến 3.") @Max(value = 3, message = "Độ chính xác từ 0 đến 3.") int quantityScale,
            @NotNull(message = "Vui lòng nhập giá bán.") BigDecimal sellingPrice,
            String currency
    ) {
    }

    public record UpdateProduct(
            String barcode,
            String productName,
            UUID categoryId,
            BigDecimal sellingPrice,
            ProductStatus status
    ) {
    }
}
