package com.ragpos.product_service.application.query;

import com.ragpos.product_service.domain.model.CategoryStatus;

import java.time.Instant;
import java.util.UUID;

public record CategoryView(UUID categoryId, String categoryName, CategoryStatus status, Instant updatedAt) {
}
