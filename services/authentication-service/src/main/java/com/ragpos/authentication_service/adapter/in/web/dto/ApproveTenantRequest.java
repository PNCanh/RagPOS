package com.ragpos.authentication_service.adapter.in.web.dto;

import java.time.Instant;

public record ApproveTenantRequest(Instant serviceExpiresAt) {
}
