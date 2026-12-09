package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.ApproveTenantRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.TenantSummaryResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.UnlockTenantRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateTenantRequest;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.UpdateTenantCommand;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Exposes SYSTEM_ADMIN tenant governance, security policy, and audit log endpoints.
 */
@RestController
@RequestMapping("/api/auth/admin")
public class SystemAdminController {

    private final SystemAdminUseCase systemAdminUseCase;
    private final AuthCookieService authCookieService;

    public SystemAdminController(
            SystemAdminUseCase systemAdminUseCase,
            AuthCookieService authCookieService
    ) {
        this.systemAdminUseCase = systemAdminUseCase;
        this.authCookieService = authCookieService;
    }

    @GetMapping("/tenants")
    public ResponseEntity<List<TenantSummaryResponse>> listTenants(
            @RequestParam(required = false) TenantStatus status,
            @RequestParam(required = false) String search,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        List<TenantSummaryResponse> tenants = systemAdminUseCase.listTenants(rawAccessToken, status, search)
                .stream()
                .map(TenantSummaryResponse::from)
                .toList();
        return ResponseEntity.ok(tenants);
    }

    @PatchMapping("/tenants/{tenantId}")
    public ResponseEntity<TenantSummaryResponse> updateTenant(
            @PathVariable UUID tenantId,
            @RequestBody UpdateTenantRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        TenantSummaryResponse updated = TenantSummaryResponse.from(systemAdminUseCase.updateTenant(
                new UpdateTenantCommand(
                        rawAccessToken,
                        tenantId,
                        body.businessName(),
                        body.phone(),
                        body.address(),
                        body.timeZone(),
                        body.currency(),
                        body.serviceExpiresAt(),
                        Boolean.TRUE.equals(body.clearServiceExpiresAt())
                )
        ));
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/tenants/{tenantId}/approve")
    public ResponseEntity<TenantSummaryResponse> approveTenant(
            @PathVariable UUID tenantId,
            @RequestBody(required = false) ApproveTenantRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(TenantSummaryResponse.from(systemAdminUseCase.approveTenant(
                rawAccessToken,
                tenantId,
                body == null ? null : body.serviceExpiresAt()
        )));
    }

    @PostMapping("/tenants/{tenantId}/lock")
    public ResponseEntity<TenantSummaryResponse> lockTenant(
            @PathVariable UUID tenantId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(TenantSummaryResponse.from(systemAdminUseCase.lockTenant(rawAccessToken, tenantId)));
    }

    @PostMapping("/tenants/{tenantId}/unlock")
    public ResponseEntity<TenantSummaryResponse> unlockTenant(
            @PathVariable UUID tenantId,
            @RequestBody(required = false) UnlockTenantRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(TenantSummaryResponse.from(systemAdminUseCase.unlockTenant(
                rawAccessToken,
                tenantId,
                body == null ? null : body.serviceExpiresAt()
        )));
    }
}
