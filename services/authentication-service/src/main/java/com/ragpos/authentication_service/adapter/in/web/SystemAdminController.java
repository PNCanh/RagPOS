package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.ApproveTenantRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.AuditLogPageResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.SecurityPoliciesResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.TenantSummaryResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.UnlockTenantRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateSecurityPoliciesRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateTenantRequest;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogQuery;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.UpdateTenantCommand;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Exposes SYSTEM_ADMIN tenant governance, security policy, and audit log endpoints.
 */
@Tag(
        name = "System Administration",
        description = "Quản trị hộ kinh doanh, chính sách bảo mật toàn hệ thống và nhật ký kiểm toán"
)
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

    @Operation(summary = "Liệt kê và tìm kiếm toàn bộ hộ kinh doanh (SYSTEM_ADMIN)")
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

    @Operation(summary = "Cập nhật thông tin hoặc thời hạn gói dịch vụ hộ kinh doanh (SYSTEM_ADMIN)")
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

    @Operation(summary = "Phê duyệt kích hoạt hộ kinh doanh đang chờ duyệt (SYSTEM_ADMIN)")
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

    @Operation(summary = "Khóa hộ kinh doanh và thu hồi toàn bộ phiên người dùng thuộc hộ (SYSTEM_ADMIN)")
    @PostMapping("/tenants/{tenantId}/lock")
    public ResponseEntity<TenantSummaryResponse> lockTenant(
            @PathVariable UUID tenantId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(TenantSummaryResponse.from(systemAdminUseCase.lockTenant(rawAccessToken, tenantId)));
    }

    @Operation(summary = "Mở khóa hộ kinh doanh và tùy chọn gia hạn thời gian dịch vụ (SYSTEM_ADMIN)")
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

    @Operation(summary = "Lấy cấu hình 10 chính sách bảo mật toàn hệ thống (SYSTEM_ADMIN)")
    @GetMapping("/security-policies")
    public ResponseEntity<SecurityPoliciesResponse> getSecurityPolicies(HttpServletRequest request) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(SecurityPoliciesResponse.from(
                systemAdminUseCase.getSecurityPolicies(rawAccessToken)
        ));
    }

    @Operation(summary = "Cập nhật các chính sách bảo mật toàn hệ thống (SYSTEM_ADMIN)")
    @PutMapping("/security-policies")
    public ResponseEntity<SecurityPoliciesResponse> updateSecurityPolicies(
            @Valid @RequestBody UpdateSecurityPoliciesRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(SecurityPoliciesResponse.from(
                systemAdminUseCase.updateSecurityPolicies(rawAccessToken, body.policies())
        ));
    }

    @Operation(summary = "Tra cứu phân trang nhật ký kiểm toán bảo mật auth_audit_logs (SYSTEM_ADMIN)")
    @GetMapping("/audit-logs")
    public ResponseEntity<AuditLogPageResponse> queryAuditLogs(
            @RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) AuditResult result,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(AuditLogPageResponse.from(
                systemAdminUseCase.queryAuditLogs(new AuditLogQuery(
                        rawAccessToken,
                        tenantId,
                        actorUserId,
                        action,
                        result,
                        from,
                        to,
                        page,
                        size
                ))
        ));
    }
}
