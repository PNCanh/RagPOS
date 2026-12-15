package com.ragpos.inventory_service;

import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InventoryController {

    @GetMapping({"/status", "/api/inventory/status"})
    public Map<String, Object> status() {
        return Map.of("service", "inventory-service", "status", "UP", "timestamp", Instant.now().toString());
    }
}
