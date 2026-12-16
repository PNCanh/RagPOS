package com.ragpos.inventory_service;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Inventory Health", description = "Kiểm tra tình trạng hoạt động của Inventory Service")
@RestController
public class InventoryController {

    @Operation(summary = "Kiểm tra trạng thái Inventory Service")
    @GetMapping({"/status", "/api/inventory/status"})
    public Map<String, Object> status() {
        return Map.of("service", "inventory-service", "status", "UP", "timestamp", Instant.now().toString());
    }
}
