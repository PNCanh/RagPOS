package com.ragpos.order_service.adapter.in.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.adapter.out.client.InventoryCountHttpClient;
import com.ragpos.order_service.adapter.out.client.ProductCatalogHttpClient;
import com.ragpos.order_service.application.command.EditDraftOrder.CatalogUnavailable;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PosProductControllerTests {
    private final UUID tenant = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private final String path = "/api/orders/products";
    private final String active = """
            {"tenantId":"%s","productId":"%s","sku":"TEA","barcode":"0012","productName":"Tea",
             "unitCode":"kg","quantityScale":3,"sellingPrice":25000,"currency":"VND","status":"ACTIVE","version":2}
            """.formatted(tenant, product);
    private final AtomicReference<String> sent = new AtomicReference<>();
    private final AtomicReference<String> reply = new AtomicReference<>(active);
    private final AtomicReference<Integer> code = new AtomicReference<>(200);
    private final AtomicReference<String> location = new AtomicReference<>();
    private HttpServer server;
    private ProductCatalogHttpClient catalog;
    private MockMvc mvc;

    @BeforeEach
    void setup() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                sent.set(exchange.getRequestHeaders().getFirst("X-Internal-Service-Credential") + " "
                        + exchange.getRequestURI() + " "
                        + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (location.get() != null) {
                    exchange.getResponseHeaders().set("Location", location.get());
                }
                byte[] body = reply.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(code.get(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        catalog = new ProductCatalogHttpClient(url, "catalog-test");
        var auth = mock(AuthProfileClient.class);
        when(auth.authenticate("Bearer cashier", null)).thenReturn(new AuthProfileClient.Profile(
                UUID.randomUUID(), tenant, Set.of("sales.order.create"), false, false));
        when(auth.authenticate("Bearer reader", null)).thenReturn(new AuthProfileClient.Profile(
                UUID.randomUUID(), tenant, Set.of("sales.order.read.own"), false, false));
        mvc = MockMvcBuilders.standaloneSetup(new PosProductController(auth, catalog,
                new InventoryCountHttpClient(url, "inventory-test"))).build();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void loadsVerifiedSnapshotForDraftAndDistinguishesMissingFromUnavailable() {
        var item = catalog.findActive(tenant, product).orElseThrow();
        assertEquals(new BigDecimal("25000"), item.price());
        assertEquals("kg", item.unit());
        assertEquals(3, item.quantityScale());
        assertTrue(sent.get().startsWith("catalog-test /internal/products/" + product + "?tenantId=" + tenant));
        assertThrows(CatalogUnavailable.class, () -> catalog.findActive(tenant, UUID.randomUUID()));
        assertThrows(CatalogUnavailable.class, () -> catalog.findActive(UUID.randomUUID(), product));
        reply.set(active.replace("ACTIVE", "DISCONTINUED"));
        assertTrue(catalog.findActive(tenant, product).isEmpty());
        code.set(404);
        assertTrue(catalog.findActive(tenant, product).isEmpty());
        code.set(503);
        assertThrows(CatalogUnavailable.class, () -> catalog.findActive(tenant, product));
        code.set(302);
        location.set("http://127.0.0.1:" + server.getAddress().getPort() + "/redirected");
        assertThrows(CatalogUnavailable.class, () -> catalog.findActive(tenant, product));
        assertThrows(CatalogUnavailable.class,
                () -> new ProductCatalogHttpClient("", "").findActive(tenant, product));
    }

    @Test
    void looksUpActiveProductsAndIgnoresCallerTenant() throws Exception {
        reply.set("[" + active + "," + active.replace("ACTIVE", "DISCONTINUED") + "]");
        mvc.perform(get(path).header("Authorization", "Bearer cashier")
                        .param("tenantId", UUID.randomUUID().toString()).param("barcode", "0012"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].barcode").value("0012")).andExpect(jsonPath("$[0].tenantId").doesNotExist());
        assertTrue(sent.get().contains("tenantId=" + tenant + "&activeOnly=true&q=&barcode=0012"));
        mvc.perform(get(path).header("Authorization", "Bearer cashier").param("q", "A+B & C"))
                .andExpect(status().isOk());
        assertTrue(sent.get().contains("q=A%2BB%20%26%20C"));
        reply.set("[" + active.replace(tenant.toString(), UUID.randomUUID().toString()) + "]");
        mvc.perform(get(path).header("Authorization", "Bearer cashier")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void checksCountOncePerProductAndRejectsIncompleteResults() throws Exception {
        String ids = "{\"productIds\":[\"" + product + "\",\"" + product + "\"]}";
        String item = """
                {"productId":"%s","isBeingCounted":true,"countSessionExpiresAt":"2026-12-16T10:00:00Z",
                 "hasPendingNegativeAdjustment":true}
                """.formatted(product);
        reply.set("{\"tenantId\":\"" + tenant + "\",\"items\":[" + item + "]}");
        var request = post(path + "/count-status").header("Authorization", "Bearer cashier")
                .contentType("application/json").content(ids);
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$[0].isBeingCounted").value(true))
                .andExpect(jsonPath("$[0].hasPendingNegativeAdjustment").value(true));
        assertTrue(sent.get().startsWith("inventory-test /internal/inventory/products/count-status"));
        assertTrue(sent.get().contains(tenant.toString()));
        assertEquals(sent.get().indexOf(product.toString()), sent.get().lastIndexOf(product.toString()));
        reply.set("{\"tenantId\":\"" + tenant + "\",\"items\":[]}");
        mvc.perform(request).andExpect(status().isServiceUnavailable());
        code.set(503);
        mvc.perform(request).andExpect(status().isServiceUnavailable());
    }

    @Test
    void rejectsUnauthorizedAndInvalidInputsBeforeCallingServices() throws Exception {
        mvc.perform(get(path).header("Authorization", "Bearer reader")).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", "Bearer cashier").param("limit", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path + "/count-status").header("Authorization", "Bearer cashier")
                        .contentType("application/json").content("{\"productIds\":[null]}"))
                .andExpect(status().isBadRequest());
        assertNull(sent.get());
    }
}
