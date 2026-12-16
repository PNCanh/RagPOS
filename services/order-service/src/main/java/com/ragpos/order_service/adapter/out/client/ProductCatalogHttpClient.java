package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.order_service.application.command.EditDraftOrder.CatalogUnavailable;
import com.ragpos.order_service.application.command.EditDraftOrder.Product;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductCatalog;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Reads GET /internal/products/{id}?tenantId= from Product. That endpoint still uses Product's own
 * credential map (header X-Internal-Service-Credential, caller "order-service"), not the shared secret.
 */
@Component
@ConditionalOnExpression("!'${order.clients.product-url:}'.isBlank()")
public class ProductCatalogHttpClient implements ProductCatalog {

    static final String CREDENTIAL_HEADER = "X-Internal-Service-Credential";

    private final RestClient client;

    public ProductCatalogHttpClient(@Value("${order.clients.product-url}") String url,
                                    @Value("${order.clients.product-credential:}") String credential) {
        if (credential == null || credential.isBlank()) {
            throw new IllegalArgumentException("order.clients.product-credential is required with product-url");
        }
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader(CREDENTIAL_HEADER, credential).build();
    }

    @Override
    public Optional<Product> findActive(UUID tenantId, UUID productId) {
        try {
            Snapshot snapshot = client.get()
                    .uri("/internal/products/{id}?tenantId={tenant}", productId, tenantId)
                    .retrieve().body(Snapshot.class);
            if (snapshot == null || !"ACTIVE".equals(snapshot.status())) {
                return Optional.empty();
            }
            if (snapshot.sku() == null || snapshot.productName() == null || snapshot.unitCode() == null
                    || snapshot.sellingPrice() == null || snapshot.currency() == null) {
                throw new CatalogUnavailable();
            }
            return Optional.of(new Product(snapshot.sku(), snapshot.productName(), snapshot.unitCode(),
                    snapshot.quantityScale(), snapshot.sellingPrice(), snapshot.currency()));
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new CatalogUnavailable();
        } catch (RestClientException exception) {
            throw new CatalogUnavailable();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Snapshot(String sku, String productName, String unitCode, int quantityScale,
                    BigDecimal sellingPrice, String currency, String status) {
    }
}
