package com.ragpos.authentication_service.application.port.in;

import java.util.UUID;

/**
 * Tells another service whether a tenant has an approver besides the requester (inventory count adjustments, XN-AUTH-05).
 */
public interface TenantApproverQueryUseCase {

    /**
     * @return true when an ACTIVE OWNER of the tenant, other than {@code excludeUserId}, holds {@code permission}
     *         after role defaults and per-user overrides. Only an OWNER may approve an adjustment in Inventory.
     */
    boolean hasOtherApprover(UUID tenantId, String permission, UUID excludeUserId);
}
