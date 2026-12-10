package com.ragpos.authentication_service.adapter.in.web;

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
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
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

import java.util.List;
import java.util.UUID;

/**
 * Exposes tenant staff directory, creation, updates, locking, and disabling endpoints.
 */
@RestController
@RequestMapping("/api/auth/staff")
public class StaffManagementController {

    private final StaffManagementUseCase staffManagementUseCase;
    private final StaffPermissionUseCase staffPermissionUseCase;
    private final AuthCookieService authCookieService;

    public StaffManagementController(
            StaffManagementUseCase staffManagementUseCase,
            StaffPermissionUseCase staffPermissionUseCase,
            AuthCookieService authCookieService
    ) {
        this.staffManagementUseCase = staffManagementUseCase;
        this.staffPermissionUseCase = staffPermissionUseCase;
        this.authCookieService = authCookieService;
    }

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

    @PostMapping("/{userId}/lock")
    public ResponseEntity<StaffMemberResponse> lockStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(StaffMemberResponse.from(staffManagementUseCase.lockStaff(rawAccessToken, userId)));
    }

    @PostMapping("/{userId}/disable")
    public ResponseEntity<StaffMemberResponse> disableStaff(
            @PathVariable UUID userId,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(StaffMemberResponse.from(staffManagementUseCase.disableStaff(rawAccessToken, userId)));
    }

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
}
