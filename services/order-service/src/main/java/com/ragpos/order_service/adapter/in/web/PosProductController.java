package com.ragpos.order_service.adapter.in.web;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.adapter.out.client.InventoryCountHttpClient;
import com.ragpos.order_service.adapter.out.client.InventoryCountHttpClient.CountStatus;
import com.ragpos.order_service.application.command.EditDraftOrder.CatalogUnavailable;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductCatalog;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductMatch;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders/products")
class PosProductController {

    private final AuthProfileClient auth;
    private final ProductCatalog catalog;
    private final InventoryCountHttpClient inventory;

    PosProductController(AuthProfileClient auth, ProductCatalog catalog, InventoryCountHttpClient inventory) {
        this.auth = auth;
        this.catalog = catalog;
        this.inventory = inventory;
    }

    @GetMapping
    List<ProductMatch> lookup(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                              @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                              @RequestParam(defaultValue = "") String q,
                              @RequestParam(defaultValue = "") String barcode,
                              @RequestParam(defaultValue = "50") int limit) {
        UUID tenant = tenantForSale(authorization, cookie);
        if (limit < 1 || limit > 100 || q.indexOf(0) >= 0 || barcode.indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid product query or limit");
        }
        try {
            return catalog.lookup(tenant, q.strip(), barcode.strip(), limit);
        } catch (CatalogUnavailable unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Product catalog is unavailable");
        }
    }

    @PostMapping("/count-status")
    List<CountStatus> countStatus(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                  @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                                  @RequestBody CountRequest request) {
        UUID tenant = tenantForSale(authorization, cookie);
        List<UUID> ids = request.productIds();
        if (ids == null || ids.isEmpty() || ids.size() > 500 || ids.stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide 1 to 500 product IDs");
        }
        try {
            return inventory.check(tenant, ids.stream().distinct().toList());
        } catch (RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Inventory count status is unavailable");
        }
    }

    private UUID tenantForSale(String authorization, String cookie) {
        var actor = auth.authenticate(authorization, cookie);
        if (!actor.allows("sales.order.create")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing order creation permission");
        }
        return actor.tenantId();
    }

    record CountRequest(List<UUID> productIds) {
    }
}
