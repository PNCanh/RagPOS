package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.order_service.application.command.EditDraftOrder.CatalogUnavailable;
import com.ragpos.order_service.application.command.EditDraftOrder.Product;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductCatalog;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductMatch;

@Component
public class ProductCatalogHttpClient implements ProductCatalog {

    private final InternalServiceClient service;

    public ProductCatalogHttpClient(@Value("${order.clients.product-url:}") String url,
                                    @Value("${order.clients.product-credential:}") String credential) {
        service = new InternalServiceClient(url, credential);
    }

    @Override
    public Optional<Product> findActive(UUID tenantId, UUID productId) {
        try {
            var response = service.http().get().uri("/internal/products/{id}?tenantId={tenant}", productId, tenantId)
                    .retrieve().toEntity(Snapshot.class);
            Snapshot item = response.getBody();
            if (response.getStatusCode().value() != 200 || item == null || !productId.equals(item.productId())) {
                throw new CatalogUnavailable();
            }
            if (!item.activeFor(tenantId)) {
                return Optional.empty();
            }
            return Optional.of(new Product(item.sku(), item.productName(), item.unitCode(), item.quantityScale(),
                    item.sellingPrice(), item.currency(), item.version()));
        } catch (HttpClientErrorException.NotFound missing) {
            return Optional.empty();
        } catch (RestClientException failure) {
            throw new CatalogUnavailable();
        }
    }

    @Override
    public List<ProductMatch> lookup(UUID tenantId, String query, String barcode, int limit) {
        try {
            var response = service.http().get()
                    .uri("/internal/products/lookup?tenantId={tenant}&activeOnly=true&q={q}&barcode={barcode}&limit={limit}",
                            tenantId, query, barcode, limit)
                    .retrieve().toEntity(Snapshot[].class);
            Snapshot[] rows = response.getBody();
            if (response.getStatusCode().value() != 200 || rows == null || rows.length > limit) {
                throw new CatalogUnavailable();
            }
            return Arrays.stream(rows).filter(item -> {
                if (item == null) {
                    throw new CatalogUnavailable();
                }
                return item.activeFor(tenantId);
            }).map(item -> new ProductMatch(item.productId(), item.sku(), item.barcode(), item.productName(),
                    item.unitCode(), item.quantityScale(), item.sellingPrice(), item.currency())).toList();
        } catch (RestClientException failure) {
            throw new CatalogUnavailable();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Snapshot(UUID tenantId, UUID productId, String sku, String barcode, String productName, String unitCode,
                    Integer quantityScale, BigDecimal sellingPrice, String currency, String status, Long version) {

        boolean activeFor(UUID tenant) {
            if (!tenant.equals(tenantId) || productId == null) {
                throw new CatalogUnavailable();
            }
            if ("DISCONTINUED".equals(status)) {
                return false;
            }
            if (!"ACTIVE".equals(status) || sku == null || sku.isBlank() || productName == null || productName.isBlank()
                    || unitCode == null || unitCode.isBlank() || quantityScale == null || quantityScale < 0
                    || quantityScale > 3 || sellingPrice == null || sellingPrice.signum() < 0
                    || currency == null || !currency.matches("[A-Z]{3}")) {
                throw new CatalogUnavailable();
            }
            return true;
        }
    }
}
