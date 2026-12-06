package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.adapter.in.web.dto.CreateStaffRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.ReplacePermissionsRequest;
import com.ragpos.authentication_service.adapter.in.web.dto.UpdateStaffRequest;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.CreateStaffCommand;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.PermissionCatalogEntry;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.PermissionOverride;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.ReplacePermissionsCommand;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.StaffDetailView;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.StaffView;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.UpdateStaffCommand;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Tenant staff administration (FR03/UC04): list, create, update, lock, disable and permission overrides.
 * Unlock, temporary password and PIN reset live in {@link StaffSupportController}.
 */
@RestController
@RequestMapping("/api/auth/staff")
public class StaffManagementController {

    private final StaffManagementUseCase staffManagementUseCase;
    private final AuthCookieService authCookieService;

    public StaffManagementController(StaffManagementUseCase staffManagementUseCase, AuthCookieService authCookieService) {
        this.staffManagementUseCase = staffManagementUseCase;
        this.authCookieService = authCookieService;
    }

    @GetMapping
    public List<StaffView> list(HttpServletRequest request) {
        return staffManagementUseCase.listStaff(token(request));
    }

    @GetMapping("/permission-catalog")
    public List<PermissionCatalogEntry> permissionCatalog(HttpServletRequest request) {
        return staffManagementUseCase.listPermissionCatalog(token(request));
    }

    @GetMapping("/{userId}")
    public StaffDetailView detail(@PathVariable UUID userId, HttpServletRequest request) {
        return staffManagementUseCase.getStaff(token(request), userId);
    }

    @PostMapping
    public ResponseEntity<StaffView> create(@Valid @RequestBody CreateStaffRequest body, HttpServletRequest request) {
        StaffView created = staffManagementUseCase.createStaff(new CreateStaffCommand(
                token(request),
                body.fullName(),
                body.email(),
                body.phone(),
                body.role(),
                body.temporaryPassword(),
                body.confirmTemporaryPassword()
        ));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{userId}")
    public StaffView update(
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateStaffRequest body,
            HttpServletRequest request
    ) {
        return staffManagementUseCase.updateStaff(new UpdateStaffCommand(
                token(request), userId, body.fullName(), body.email(), body.phone(), body.role()));
    }

    @PostMapping("/{userId}/lock")
    public StaffView lock(@PathVariable UUID userId, HttpServletRequest request) {
        return staffManagementUseCase.lockStaff(token(request), userId);
    }

    @PostMapping("/{userId}/disable")
    public StaffView disable(@PathVariable UUID userId, HttpServletRequest request) {
        return staffManagementUseCase.disableStaff(token(request), userId);
    }

    @PutMapping("/{userId}/permissions")
    public StaffDetailView replacePermissions(
            @PathVariable UUID userId,
            @Valid @RequestBody ReplacePermissionsRequest body,
            HttpServletRequest request
    ) {
        List<PermissionOverride> overrides = body.overrides().stream()
                .map(o -> new PermissionOverride(o.permissionCode(), o.effect()))
                .toList();
        return staffManagementUseCase.replacePermissions(new ReplacePermissionsCommand(token(request), userId, overrides));
    }

    private String token(HttpServletRequest request) {
        return authCookieService.extractAccessToken(request).orElse(null);
    }
}
