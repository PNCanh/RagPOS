package com.ragpos.inventory_service.application.port.out;

import java.util.UUID;

/**
 * Verifies whether a tenant has another OWNER holding inventory.adjust.approve (SC05, XN-AUTH-05).
 */
public interface TenantApproverDirectory {

	ApproverAvailability checkOtherOwnerApprover(UUID tenantId, UUID excludeUserId);

	sealed interface ApproverAvailability
			permits ApproverAvailability.Available, ApproverAvailability.NoneFound, ApproverAvailability.Unavailable {

		record Available() implements ApproverAvailability {
		}

		record NoneFound() implements ApproverAvailability {
		}

		record Unavailable(String code, String message) implements ApproverAvailability {
		}
	}
}
