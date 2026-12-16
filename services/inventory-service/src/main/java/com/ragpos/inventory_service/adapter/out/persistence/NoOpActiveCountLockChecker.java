package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Default Phase 1 implementation before Phase 2 stock-count sessions are implemented.
 */
@Component
public class NoOpActiveCountLockChecker implements ActiveCountLockChecker {

	@Override
	public boolean isLockedForCount(UUID tenantId, UUID productId) {
		return false;
	}

	@Override
	public Set<UUID> findActiveCountProductIds(UUID tenantId, Collection<UUID> productIds) {
		return Collections.emptySet();
	}
}
