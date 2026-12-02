package com.ragpos.product_service.application.service;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.product_service.adapter.out.persistence.entity.CategoryEntity;
import com.ragpos.product_service.adapter.out.persistence.entity.ProductEntity;
import com.ragpos.product_service.adapter.out.persistence.repository.CategoryRepository;
import com.ragpos.product_service.adapter.out.persistence.repository.ProductRepository;
import com.ragpos.product_service.application.port.in.ProductUseCase;
import com.ragpos.product_service.application.port.out.InventoryPort;
import com.ragpos.product_service.application.query.PageResult;
import com.ragpos.product_service.application.query.ProductView;
import com.ragpos.product_service.domain.model.CategoryStatus;
import com.ragpos.product_service.domain.model.ProductStatus;
import com.ragpos.product_service.domain.service.ProductCodeNormalizer;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProductService implements ProductUseCase {

    private static final int MAX_PAGE_SIZE = 200;

    private final ProductRepository products;
    private final CategoryRepository categories;
    private final InventoryPort inventory;

    public ProductService(ProductRepository products, CategoryRepository categories, InventoryPort inventory) {
        this.products = products;
        this.categories = categories;
        this.inventory = inventory;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ProductView> search(UUID tenantId, String query, UUID categoryId, ProductStatus status,
                                          List<UUID> productIds, int page, int size) {
        String term = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Specification<ProductEntity> spec = (root, q, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (!term.isEmpty()) {
                String like = "%" + term + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("productName")), like),
                        cb.like(cb.lower(root.get("sku")), like),
                        cb.like(cb.lower(root.get("barcode")), like)));
            }
            if (categoryId != null) predicates.add(cb.equal(root.get("categoryId"), categoryId));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (productIds != null && !productIds.isEmpty()) predicates.add(root.get("productId").in(productIds));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        Page<ProductEntity> result = products.findAll(spec, PageRequest.of(Math.max(page, 0), safeSize, Sort.by("productName").ascending()));
        Map<UUID, String> names = categoryNames(tenantId);
        return PageResult.from(result, p -> toView(p, names));
    }

    @Override
    @Transactional(readOnly = true)
    public ProductView get(UUID tenantId, UUID productId) {
        ProductEntity entity = requireProduct(tenantId, productId);
        return toView(entity, categoryNames(tenantId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductView> batch(UUID tenantId, List<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> names = categoryNames(tenantId);
        return products.findByTenantIdAndProductIdIn(tenantId, productIds).stream().map(p -> toView(p, names)).toList();
    }

    @Override
    @Transactional
    public ProductView create(UUID tenantId, UUID actorUserId, CreateProductCommand command) {
        String sku = ProductCodeNormalizer.normalizeSku(command.sku());
        String barcode = ProductCodeNormalizer.normalizeBarcode(command.barcode());
        String unit = ProductCodeNormalizer.normalizeUnit(command.unitCode());
        String name = requireName(command.productName());
        if (command.quantityScale() < 0 || command.quantityScale() > MoneyMath.QUANTITY_MAX_SCALE) {
            throw DomainException.badRequest("INVALID_SCALE", "Độ chính xác số lượng phải từ 0 đến 3.");
        }
        BigDecimal price = requirePrice(command.sellingPrice());
        if (products.existsByTenantIdAndSku(tenantId, sku)) {
            throw DomainException.conflict("SKU_EXISTS", "Mã SKU đã tồn tại trong hộ kinh doanh.");
        }
        if (barcode != null && products.existsByTenantIdAndBarcode(tenantId, barcode)) {
            throw DomainException.conflict("BARCODE_EXISTS", "Mã barcode đã tồn tại trong hộ kinh doanh.");
        }
        UUID categoryId = requireCategory(tenantId, command.categoryId());

        ProductEntity entity = new ProductEntity();
        entity.setTenantId(tenantId);
        entity.setCategoryId(categoryId);
        entity.setSku(sku);
        entity.setBarcode(barcode);
        entity.setProductName(name);
        entity.setUnitCode(unit);
        entity.setQuantityScale((short) command.quantityScale());
        entity.setSellingPrice(price);
        entity.setCurrency(command.currency() == null || command.currency().isBlank() ? "VND" : command.currency().trim().toUpperCase(Locale.ROOT));
        entity.setModifiedBy(actorUserId);
        ProductEntity saved = products.saveAndFlush(entity);

        // Inventory starts tracking the product at S = 0; if the call fails the whole creation rolls back
        // (Inventory's endpoint is idempotent, so a retry is safe).
        inventory.initializeBalance(tenantId, actorUserId, saved.getProductId(), unit, command.quantityScale());
        return toView(saved, categoryNames(tenantId));
    }

    @Override
    @Transactional
    public ProductView update(UUID tenantId, UUID actorUserId, UUID productId, UpdateProductCommand command) {
        ProductEntity entity = requireProduct(tenantId, productId);
        if (command.productName() != null) {
            entity.setProductName(requireName(command.productName()));
        }
        if (command.barcode() != null) {
            String barcode = ProductCodeNormalizer.normalizeBarcode(command.barcode());
            if (barcode != null && !Objects.equals(barcode, entity.getBarcode())
                    && products.existsByTenantIdAndBarcode(tenantId, barcode)) {
                throw DomainException.conflict("BARCODE_EXISTS", "Mã barcode đã tồn tại trong hộ kinh doanh.");
            }
            entity.setBarcode(barcode);
        }
        if (command.sellingPrice() != null) {
            entity.setSellingPrice(requirePrice(command.sellingPrice()));
        }
        if (command.categoryId() != null) {
            entity.setCategoryId(requireCategory(tenantId, command.categoryId()));
        }
        if (command.status() != null) {
            entity.setStatus(command.status());
        }
        entity.setModifiedBy(actorUserId);
        return toView(products.saveAndFlush(entity), categoryNames(tenantId));
    }

    private ProductEntity requireProduct(UUID tenantId, UUID productId) {
        return products.findByTenantIdAndProductId(tenantId, productId)
                .orElseThrow(() -> DomainException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));
    }

    private UUID requireCategory(UUID tenantId, UUID categoryId) {
        if (categoryId == null) {
            return null;
        }
        CategoryEntity category = categories.findByTenantIdAndCategoryId(tenantId, categoryId)
                .orElseThrow(() -> DomainException.badRequest("CATEGORY_NOT_FOUND", "Danh mục không tồn tại."));
        if (category.getStatus() != CategoryStatus.ACTIVE) {
            throw DomainException.badRequest("CATEGORY_INACTIVE", "Danh mục đã ngừng sử dụng.");
        }
        return category.getCategoryId();
    }

    private Map<UUID, String> categoryNames(UUID tenantId) {
        return categories.findByTenantIdOrderByCategoryNameAsc(tenantId).stream()
                .collect(Collectors.toMap(CategoryEntity::getCategoryId, CategoryEntity::getCategoryName));
    }

    private static String requireName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            throw DomainException.badRequest("PRODUCT_NAME_REQUIRED", "Vui lòng nhập tên sản phẩm.");
        }
        if (name.length() > 200) {
            throw DomainException.badRequest("PRODUCT_NAME_TOO_LONG", "Tên sản phẩm tối đa 200 ký tự.");
        }
        return name;
    }

    private static BigDecimal requirePrice(BigDecimal raw) {
        if (raw == null || raw.signum() < 0) {
            throw DomainException.badRequest("INVALID_PRICE", "Giá bán phải lớn hơn hoặc bằng 0.");
        }
        return MoneyMath.money(raw);
    }

    static ProductView toView(ProductEntity p, Map<UUID, String> categoryNames) {
        return new ProductView(
                p.getProductId(), p.getCategoryId(),
                p.getCategoryId() == null ? null : categoryNames.get(p.getCategoryId()),
                p.getSku(), p.getBarcode(), p.getProductName(), p.getUnitCode(), p.getQuantityScale(),
                p.getSellingPrice(), p.getCurrency(), p.getStatus(), p.getUpdatedAt());
    }
}
