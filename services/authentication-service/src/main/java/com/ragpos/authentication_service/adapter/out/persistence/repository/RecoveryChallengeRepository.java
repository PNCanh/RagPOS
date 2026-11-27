package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RecoveryChallengeEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RecoveryChallengeRepository extends JpaRepository<RecoveryChallengeEntity, UUID> {

    Optional<RecoveryChallengeEntity> findFirstByTenantIdAndUserIdAndUsedAtIsNullOrderByCreatedAtDesc(
            UUID tenantId,
            UUID userId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT c
              FROM RecoveryChallengeEntity c
             WHERE c.tenantId = :tenantId
               AND c.userId = :userId
               AND c.usedAt IS NULL
             ORDER BY c.createdAt DESC
            """)
    List<RecoveryChallengeEntity> findActiveChallengesForUpdate(
            @Param("tenantId") UUID tenantId,
            @Param("userId") UUID userId
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE RecoveryChallengeEntity c
               SET c.usedAt = :now
             WHERE c.challengeId = :challengeId
               AND c.usedAt IS NULL
               AND c.attemptCount < :maxAttempts
            """)
    int consumeChallengeIfActive(
            @Param("challengeId") UUID challengeId,
            @Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts
    );

    List<RecoveryChallengeEntity> findByTenantIdAndUserIdAndUsedAtIsNull(
            UUID tenantId,
            UUID userId
    );
}
