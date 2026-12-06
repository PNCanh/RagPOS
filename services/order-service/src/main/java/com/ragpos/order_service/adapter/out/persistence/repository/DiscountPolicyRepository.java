package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.DiscountPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface DiscountPolicyRepository extends JpaRepository<DiscountPolicyEntity, UUID> {
}
