package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.AuditLogPageResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.CreateStaffRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.StaffMemberResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.StaffPermissionsResponse;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateStaffPermissionsRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateStaffRequest;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.CreateStaffCommand;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.UpdateStaffCommand;
import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase;
import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase.PermissionOverrideItem;
import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase.ReplaceStaffPermissionsCommand;
import com.ragpos.authentication_service.application.port.in.TenantAuditUseCase;
import com.ragpos.authentication_service.application.port.in.TenantAuditUseCase.TenantAuditLogQuery;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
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
 * Exposes tenant staff directory, creation, updates, locking, and disabling endpoints.
 */
@Tag(
        name = "Staff Management & Permissions",
        description = "Quản lý nhân sự nội bộ hộ kinh doanh và phân quyền ngoại lệ ALLOW/DENY"
)
@RestController
@RequestMapping("/api/auth/staff")
public class StaffManagementController {

    private final StaffManagementUseCase staffManagementUseCase;
    private final StaffPermissionUseCase staffPermissionUseCase;
    private final TenantAuditUseCase tenantAuditUseCase;
    private final AuthCookieService authCookieService;

    public StaffManagementController(
            StaffManagementUseCase staffManagementUseCase,
            StaffPermissionUseCase staffPermissionUseCase,
            TenantAuditUseCase tenantAuditUseCase,
            AuthCookieService authCookieService
    ) {
        this.staffManagementUseCase = staffManagementUseCase;
        this.staffPermissionUseCase = staffPermissionUseCase;
        this.tenantAuditUseCase = tenantAuditUseCase;
        this.authCookieService = authCookieService;
    }

    @Operation(summary = "Liệt kê và tìm kiếm nhân sự trong hộ kinh doanh")
    @GetMapping
    public ResponseEntity<List<StaffMemberResponse>> listStaff(
            @RequestParam(required = false) RoleCode roleCode,
            @RequestParam(required = false) UserStatus status,
            @RequestParam(required = false) String search,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        List<StaffMemberResponse> staff = staffManagementUseCase
                .listStaff(rawAccessToken, roleCode, status, search)
                .stream()
                .map(StaffMemberResponse::from)
                .toList();
        return ResponseEntity.ok(staff);
    }

    @Operation(summary = "Tạo tài khoản nhân sự mới với mật khẩu tạm")
    @PostMapping
    public ResponseEntity<StaffMemberResponse> createStaff(
            @Valid @RequestBody CreateStaffRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffMemberResponse created = StaffMemberResponse.from(staffManagementUseCase.createStaff(
                new CreateStaffCommand(
                        rawAccessToken,
                        body.fullName(),
                        body.email(),
                        body.phone(),
                        body.roleCode(),
                        body.temporaryPassword()
                )
        ));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @Operation(summary = "Cập nhật thông tin hoặc vai trò của nhân sự")
    @PatchMapping("/{userId}")
    public ResponseEntity<StaffMemberResponse> updateStaff(
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateStaffRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        StaffMemberResponse updated = StaffMemberResponse.from(staffManagementUseCase.updateStaff(
                new UpdateStaffCommand(
                        rawAccessToken,
                        userId,
                        body.fullName(),
                        body.email(),
                        body.phone(),
                        body.roleCode()
                )
        ));
        return ResponseEntity.ok(updated);
    }

    @Operation(summary = "Khóa tài khoản nhân sự và thu hồi mọi phiên ngay lập tức")
    @PostMapping("/{userId}/lock")
    public ResponseEntity<StaffMemberResponse> lockStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(StaffMemberResponse.from(staffManagementUseCase.lockStaff(rawAccessToken, userId)));
    }

    @Operation(summary = "Vô hiệu hóa vĩnh viễn tài khoản nhân sự")
    @PostMapping("/{userId}/disable")
    public ResponseEntity<StaffMemberResponse> disableStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(StaffMemberResponse.from(staffManagementUseCase.disableStaff(rawAccessToken, userId)));
    }

    @Operation(summary = "Xem quyền theo vai trò, danh sách ngoại lệ ALLOW/DENY và quyền hiệu lực của nhân sự")
    @GetMapping("/{userId}/permissions")
    public ResponseEntity<StaffPermissionsResponse> getStaffPermissions(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(StaffPermissionsResponse.from(
                staffPermissionUseCase.getStaffPermissions(rawAccessToken, userId)
        ));
    }

    @Operation(summary = "Thay thế toàn bộ quyền ngoại lệ ALLOW/DENY của nhân sự")
    @PutMapping("/{userId}/permissions")
    public ResponseEntity<StaffPermissionsResponse> replaceStaffPermissions(
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateStaffPermissionsRequest body,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        List<PermissionOverrideItem> items = body.overrides() == null
                ? List.of()
                : body.overrides().stream()
                        .map(entry -> entry == null ? null : new PermissionOverrideItem(entry.permissionCode(), entry.effect()))
                        .toList();
        return ResponseEntity.ok(StaffPermissionsResponse.from(
                staffPermissionUseCase.replaceStaffPermissions(new ReplaceStaffPermissionsCommand(
                        rawAccessToken,
                        userId,
                        items
                ))
        ));
    }

    @Operation(summary = "Tra cứu phân trang nhật ký bảo mật trong phạm vi hộ kinh doanh")
    @GetMapping("/audit-logs")
    public ResponseEntity<AuditLogPageResponse> queryTenantAuditLogs(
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
                tenantAuditUseCase.queryTenantAuditLogs(new TenantAuditLogQuery(
                        rawAccessToken,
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
