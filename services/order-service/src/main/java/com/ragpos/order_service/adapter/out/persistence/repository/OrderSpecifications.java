package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.domain.model.OrderStatus;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Dynamic filters for the order history and the Report feed. */
public final class OrderSpecifications {

    private OrderSpecifications() {
    }

    public static Specification<OrderEntity> search(UUID tenantId, Instant from, Instant toExclusive, OrderStatus status,
                                                    UUID createdBy, String q, UUID productId) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            where.add(cb.equal(root.get("tenantId"), tenantId));
            if (from != null) {
                where.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (toExclusive != null) {
                where.add(cb.lessThan(root.get("createdAt"), toExclusive));
            }
            if (status != null) {
                where.add(cb.equal(root.get("status"), status));
            }
            if (createdBy != null) {
                where.add(cb.equal(root.get("createdBy"), createdBy));
            }
            if (q != null && !q.isBlank()) {
                where.add(cb.like(cb.upper(root.get("orderNumber")), "%" + q.trim().toUpperCase() + "%"));
            }
            if (productId != null) {
                Subquery<UUID> sold = query.subquery(UUID.class);
                Root<OrderItemEntity> line = sold.from(OrderItemEntity.class);
                sold.select(line.get("orderId")).where(cb.equal(line.get("tenantId"), tenantId), cb.equal(line.get("productId"), productId));
                where.add(root.get("orderId").in(sold));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    public static Specification<OrderEntity> completedSince(UUID tenantId, Instant since, Collection<OrderStatus> statuses) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            where.add(root.get("status").in(statuses));
            if (tenantId != null) {
                where.add(cb.equal(root.get("tenantId"), tenantId));
            }
            if (since != null) {
                where.add(cb.greaterThanOrEqualTo(root.get("completedAt"), since));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }
}
