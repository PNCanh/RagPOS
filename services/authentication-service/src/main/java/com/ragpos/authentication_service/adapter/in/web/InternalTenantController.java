package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.application.port.in.TenantProfileView;
import com.ragpos.authentication_service.application.service.AuthSessionSupport;
import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.AuthException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Service-to-service lookups guarded by the shared internal secret (header X-Internal-Token).
 * Other services use it to resolve a tenant's time zone, currency and status.
 */
@RestController
@RequestMapping("/api/auth/internal")
public class InternalTenantController {

    private final TenantRepository tenantRepository;
    private final AuthProperties authProperties;

    public InternalTenantController(TenantRepository tenantRepository, AuthProperties authProperties) {
        this.tenantRepository = tenantRepository;
        this.authProperties = authProperties;
    }

    @GetMapping("/tenants/{tenantId}")
    public TenantProfileView tenant(
            @PathVariable UUID tenantId,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken
    ) {
        requireInternalToken(internalToken);
        return tenantRepository.findById(tenantId)
                .map(AuthSessionSupport::toTenantView)
                .orElseThrow(() -> AuthException.notFound("TENANT_NOT_FOUND", "Không tìm thấy hộ kinh doanh."));
    }

    private void requireInternalToken(String provided) {
        String expected = authProperties.getInternal().getSecret();
        if (expected == null || expected.isBlank() || provided == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8))) {
            throw AuthException.unauthorized("INVALID_INTERNAL_TOKEN", "Yêu cầu nội bộ không được xác thực.");
        }
    }
}
