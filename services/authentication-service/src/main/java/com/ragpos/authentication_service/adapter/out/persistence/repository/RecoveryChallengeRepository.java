package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RecoveryChallengeEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RecoveryChallengeRepository extends JpaRepository<RecoveryChallengeEntity, UUID> {

    Optional<RecoveryChallengeEntity> findFirstByTenantIdAndUserIdAndUsedAtIsNullOrderByCreatedAtDesc(
            UUID tenantId,
            UUID userId
    );

    List<RecoveryChallengeEntity> findByTenantIdAndUserIdAndUsedAtIsNull(
            UUID tenantId,
            UUID userId
    );
}
