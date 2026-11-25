package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SecurityPolicyRepository extends JpaRepository<SecurityPolicyEntity, String> {
}
