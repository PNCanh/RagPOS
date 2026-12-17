package com.ragpos.order_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.EditDraftOrder.CatalogUnavailable;
import org.junit.jupiter.api.Test;

class ProductAndCustomerHttpClientTests {

    private final UUID tenant = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();

    private String product(String status) {
        return """
                {"tenantId":"%s","productId":"%s","sku":"SKU-1","barcode":"b","productName":"Tea","unitCode":"box","quantityScale":2,
                 "sellingPrice":12500.00,"currency":"VND","status":"%s","version":3}
                """.formatted(tenant, id, status);
    }

    @Test
    void productCatalogReturnsOnlyActiveProductsUsingTheCredentialHeader() throws Exception {
        try (var server = new StubServer()) {
            var client = new ProductCatalogHttpClient(server.url(), "order-cred");
            server.respond(200, product("ACTIVE"));
            var found = client.findActive(tenant, id).orElseThrow();
            assertEquals("SKU-1", found.sku());
            assertEquals("Tea", found.name());
            assertEquals("box", found.unit());
            assertEquals(2, found.quantityScale());
            assertEquals(0, new BigDecimal("12500").compareTo(found.price()));
            assertEquals("order-cred", server.last().headers().getFirst("X-Internal-Service-Credential"));
            assertEquals("/internal/products/" + id + "?tenantId=" + tenant, server.last().uri());

            server.respond(200, product("DISCONTINUED"));
            assertTrue(client.findActive(tenant, id).isEmpty());
            server.respond(200, product("INACTIVE"));
            assertThrows(CatalogUnavailable.class, () -> client.findActive(tenant, id));
            server.respond(404, "{}");
            assertTrue(client.findActive(tenant, id).isEmpty());
            server.respond(401, "{}");
            assertThrows(CatalogUnavailable.class, () -> client.findActive(tenant, id));
            server.respond(500, "{}");
            assertThrows(CatalogUnavailable.class, () -> client.findActive(tenant, id));
        }
        var unconfigured = new ProductCatalogHttpClient("http://x", " ");
        assertThrows(CatalogUnavailable.class, () -> unconfigured.findActive(tenant, id));
    }

    @Test
    void customerClientSendsSecretAndTenantAndMapsNotFound() throws Exception {
        try (var server = new StubServer()) {
            SecurityProperties security = new SecurityProperties();
            security.setInternalSecret("shared-secret");
            var factory = new InternalRestClientFactory(security, "order-service",
                    Duration.ofSeconds(1), Duration.ofSeconds(2));
            var client = new CustomerHttpClient(factory, server.url());

            server.respond(200, "{\"customerId\":\"%s\",\"fullName\":\"A\",\"status\":\"ACTIVE\"}".formatted(id));
            var found = client.find(tenant, id).orElseThrow();
            assertEquals(id, found.customerId());
            assertEquals("ACTIVE", found.status());
            assertEquals("shared-secret", server.last().headers().getFirst("X-Internal-Token"));
            assertEquals(tenant.toString(), server.last().headers().getFirst("X-Tenant-Id"));
            assertEquals("/internal/customers/" + id, server.last().uri());

            server.respond(404, "{}");
            assertTrue(client.find(tenant, id).isEmpty());
            server.respond(500, "{}");
            var failure = assertThrows(DomainException.class, () -> client.find(tenant, id));
            assertEquals(503, failure.getStatus().value());
        }
    }
}
