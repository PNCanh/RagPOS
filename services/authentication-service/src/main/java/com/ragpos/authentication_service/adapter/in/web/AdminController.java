package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.ExtendTenantRequest;
import com.ragpos.authentication_service.application.port.in.SecurityPolicyAdminUseCase;
import com.ragpos.authentication_service.application.port.in.SecurityPolicyAdminUseCase.PolicyView;
import com.ragpos.authentication_service.application.port.in.TenantAdministrationUseCase;
import com.ragpos.authentication_service.application.port.in.TenantAdministrationUseCase.TenantAdminView;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SYSTEM_ADMIN endpoints: tenant lifecycle (FR01/UC02) and security policies (5.3.2.11).
 */
@RestController
@RequestMapping("/api/auth/admin")
public class AdminController {

    private final TenantAdministrationUseCase tenantAdministrationUseCase;
    private final SecurityPolicyAdminUseCase securityPolicyAdminUseCase;
    private final AuthCookieService authCookieService;

    public AdminController(
            TenantAdministrationUseCase tenantAdministrationUseCase,
            SecurityPolicyAdminUseCase securityPolicyAdminUseCase,
            AuthCookieService authCookieService
    ) {
        this.tenantAdministrationUseCase = tenantAdministrationUseCase;
        this.securityPolicyAdminUseCase = securityPolicyAdminUseCase;
        this.authCookieService = authCookieService;
    }

    @GetMapping("/tenants")
    public List<TenantAdminView> tenants(
            @RequestParam(required = false) TenantStatus status,
            HttpServletRequest request
    ) {
        return tenantAdministrationUseCase.listTenants(token(request), status);
    }

    @PostMapping("/tenants/{tenantId}/approve")
    public TenantAdminView approve(@PathVariable UUID tenantId, HttpServletRequest request) {
        return tenantAdministrationUseCase.approveTenant(token(request), tenantId);
    }

    @PostMapping("/tenants/{tenantId}/lock")
    public TenantAdminView lock(@PathVariable UUID tenantId, HttpServletRequest request) {
        return tenantAdministrationUseCase.lockTenant(token(request), tenantId);
    }

    @PostMapping("/tenants/{tenantId}/unlock")
    public TenantAdminView unlock(@PathVariable UUID tenantId, HttpServletRequest request) {
        return tenantAdministrationUseCase.unlockTenant(token(request), tenantId);
    }

    @PostMapping("/tenants/{tenantId}/extend")
    public TenantAdminView extend(
            @PathVariable UUID tenantId,
            @Valid @RequestBody ExtendTenantRequest body,
            HttpServletRequest request
    ) {
        return tenantAdministrationUseCase.extendTenant(token(request), tenantId, body.months());
    }

    @GetMapping("/policies")
    public List<PolicyView> policies(HttpServletRequest request) {
        return securityPolicyAdminUseCase.listPolicies(token(request));
    }

    @PutMapping("/policies")
    public List<PolicyView> updatePolicies(@RequestBody Map<String, Object> values, HttpServletRequest request) {
        return securityPolicyAdminUseCase.updatePolicies(token(request), values);
    }

    private String token(HttpServletRequest request) {
        return authCookieService.extractAccessToken(request).orElse(null);
    }
}
