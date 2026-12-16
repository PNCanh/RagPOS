package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Real PostgreSQL active stock count lock checker (Plan 04 Task 2).
 * Checks expires_at > now so overdue sessions never hold stale product locks even before cleanup runs (F13).
 */
@Primary
@Component
public class JdbcActiveCountLockChecker implements ActiveCountLockChecker {

	private final JdbcClient jdbc;
	private final Clock clock;

	@org.springframework.beans.factory.annotation.Autowired
	public JdbcActiveCountLockChecker(
			JdbcClient jdbc,
			org.springframework.beans.factory.ObjectProvider<Clock> clockProvider) {
		this(jdbc, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public JdbcActiveCountLockChecker(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Override
	public boolean isLockedForCount(UUID tenantId, UUID productId) {
		if (tenantId == null || productId == null) {
			return false;
		}
		Instant now = clock.instant();
		Boolean exists = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM stock_count_sessions
				    WHERE tenant_id = :tenantId
				      AND product_id = :productId
				      AND status = 'OPEN'
				      AND expires_at > :now
				)
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("now", Timestamp.from(now))
				.query(Boolean.class)
				.single();
		return Boolean.TRUE.equals(exists);
	}

	@Override
	public Set<UUID> findActiveCountProductIds(UUID tenantId, Collection<UUID> productIds) {
		if (tenantId == null || productIds == null || productIds.isEmpty()) {
			return Collections.emptySet();
		}
		List<UUID> distinctIds = productIds.stream().distinct().toList();
		Instant now = clock.instant();
		List<UUID> locked = jdbc.sql("""
				SELECT DISTINCT product_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId
				  AND product_id IN (:ids)
				  AND status = 'OPEN'
				  AND expires_at > :now
				""")
				.param("tenantId", tenantId)
				.param("ids", distinctIds)
				.param("now", Timestamp.from(now))
				.query(UUID.class)
				.list();
		return new HashSet<>(locked);
	}
}
