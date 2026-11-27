package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionRepository extends JpaRepository<AuthSessionEntity, UUID> {

    Optional<AuthSessionEntity> findByRefreshTokenHash(String refreshTokenHash);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE AuthSessionEntity s
               SET s.revokedAt = :revokedAt,
                   s.revokeReason = :reason,
                   s.lastUsedAt = :revokedAt
             WHERE s.sessionId = :sessionId
               AND s.revokedAt IS NULL
            """)
    int revokeIfActive(
            @Param("sessionId") UUID sessionId,
            @Param("revokedAt") Instant revokedAt,
            @Param("reason") String reason
    );

    @Modifying
    @Query("""
            UPDATE AuthSessionEntity s
               SET s.revokedAt = :revokedAt,
                   s.revokeReason = :reason
             WHERE s.userId = :userId
               AND s.revokedAt IS NULL
            """)
    int revokeAllActiveByUserId(
            @Param("userId") UUID userId,
            @Param("revokedAt") Instant revokedAt,
            @Param("reason") String reason
    );

    @Modifying
    @Query("""
            UPDATE AuthSessionEntity s
               SET s.revokedAt = :revokedAt,
                   s.revokeReason = :reason
             WHERE s.tenantId = :tenantId
               AND s.revokedAt IS NULL
            """)
    int revokeAllActiveByTenantId(
            @Param("tenantId") UUID tenantId,
            @Param("revokedAt") Instant revokedAt,
            @Param("reason") String reason
    );
}
