package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.application.port.in.AuditQueryUseCase;
import com.ragpos.authentication_service.application.port.in.AuditQueryUseCase.AuditPage;
import com.ragpos.authentication_service.application.port.in.AuditQueryUseCase.AuditQuery;
import com.ragpos.authentication_service.domain.model.AuditResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Security audit log browsing; scope (system vs. own tenant) is decided by the caller's permissions.
 */
@RestController
@RequestMapping("/api/auth/audit")
public class AuditController {

    private final AuditQueryUseCase auditQueryUseCase;
    private final AuthCookieService authCookieService;

    public AuditController(AuditQueryUseCase auditQueryUseCase, AuthCookieService authCookieService) {
        this.auditQueryUseCase = auditQueryUseCase;
        this.authCookieService = authCookieService;
    }

    @GetMapping
    public AuditPage query(
            @RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) AuditResult result,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            HttpServletRequest request
    ) {
        String token = authCookieService.extractAccessToken(request).orElse(null);
        return auditQueryUseCase.query(new AuditQuery(token, tenantId, action, result, page, size));
    }
}
