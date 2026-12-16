package com.ragpos.inventory_service.application.port.out;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/**
 * Port for checking active stock-count locks (Phase 2 INV04 integration hook).
 */
public interface ActiveCountLockChecker {

	boolean isLockedForCount(UUID tenantId, UUID productId);

	Set<UUID> findActiveCountProductIds(UUID tenantId, Collection<UUID> productIds);
}
