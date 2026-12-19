package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionId;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.RoleHierarchyPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reads and replaces explicit ALLOW/DENY permission overrides for tenant staff.
 */
@Service
public class StaffPermissionService implements StaffPermissionUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final UserRepository userRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserPermissionRepository userPermissionRepository;
    private final AuthSessionRepository authSessionRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public StaffPermissionService(
            UserRepository userRepository,
            RolePermissionRepository rolePermissionRepository,
            UserPermissionRepository userPermissionRepository,
            AuthSessionRepository authSessionRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.userPermissionRepository = userPermissionRepository;
        this.authSessionRepository = authSessionRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public StaffPermissionsView getStaffPermissions(String rawAccessToken, UUID targetUserId) {
        Instant now = Instant.now();
        ActiveSessionContext caller = requireTenantCaller(rawAccessToken, now);
        List<String> callerPermissions = effectivePermissionResolver.resolvePermissions(
                caller.user().getTenantId(),
                caller.user().getUserId(),
                caller.user().getRoleCode()
        );
        if (!callerPermissions.contains("staff.permission.manage") && !callerPermissions.contains("staff.read")) {
            throw AuthException.forbidden("FORBIDDEN", "Bạn không có quyền xem phân quyền nhân sự.");
        }

        UserEntity target = userRepository.findByUserIdAndTenantId(targetUserId, caller.user().getTenantId())
                .orElseThrow(() -> AuthException.notFound("STAFF_NOT_FOUND", "Không tìm thấy tài khoản nhân sự trong hộ kinh doanh."));

        return buildView(target);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffPermissionsView replaceStaffPermissions(ReplaceStaffPermissionsCommand command) {
        Instant now = Instant.now();
        ActiveSessionContext callerContext = requireTenantCaller(command.rawAccessToken(), now);
        UserEntity caller = callerContext.user();

        List<String> callerPermissions = effectivePermissionResolver.resolvePermissions(
                caller.getTenantId(),
                caller.getUserId(),
                caller.getRoleCode()
        );
        if (!callerPermissions.contains("staff.permission.manage")) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    command.targetUserId(),
                    "STAFF_PERMISSIONS_UPDATE",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", "staff.permission.manage")
            );
            throw AuthException.forbidden("FORBIDDEN", "Bạn không có quyền phân quyền cho nhân sự.");
        }

        UserEntity target = userRepository.findByUserIdAndTenantId(command.targetUserId(), caller.getTenantId())
                .orElseThrow(() -> AuthException.notFound("STAFF_NOT_FOUND", "Không tìm thấy tài khoản nhân sự trong hộ kinh doanh."));

        if (caller.getUserId().equals(target.getUserId())) {
            throw AuthException.forbidden("SELF_OPERATION_NOT_ALLOWED", "Không thể tự thay đổi quyền của chính mình.");
        }
        if (!RoleHierarchyPolicy.canManageTargetRole(caller.getRoleCode(), target.getRoleCode())) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    target.getUserId(),
                    "STAFF_PERMISSIONS_UPDATE",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "INSUFFICIENT_ROLE_HIERARCHY", "targetRole", target.getRoleCode().name())
            );
            throw AuthException.forbidden(
                    "INSUFFICIENT_ROLE_HIERARCHY",
                    "Bạn không có quyền thực hiện thao tác này trên tài khoản đã chọn."
            );
        }
        if (target.getStatus() == UserStatus.DISABLED) {
            throw AuthException.conflict("USER_DISABLED", "Tài khoản nhân sự đã ngừng hoạt động.");
        }

        // OWNER holds the complete universe of tenant-assignable permissions; system-only permissions are excluded.
        Set<String> tenantAssignablePermissions = rolePermissionRepository.findByIdRoleCode(RoleCode.OWNER).stream()
                .map(rp -> rp.getId().getPermissionCode())
                .collect(Collectors.toSet());

        Map<String, PermissionEffect> deduplicated = new LinkedHashMap<>();
        List<PermissionOverrideItem> requested = command.overrides() == null ? List.of() : command.overrides();
        for (PermissionOverrideItem item : requested) {
            if (item == null || item.permissionCode() == null || item.permissionCode().isBlank() || item.effect() == null) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Danh sách quyền ngoại lệ không hợp lệ.");
            }
            String code = item.permissionCode().trim();
            if (!tenantAssignablePermissions.contains(code)) {
                throw AuthException.badRequest(
                        "INVALID_TENANT_PERMISSION",
                        "Mã quyền không tồn tại hoặc không được phép cấp trong phạm vi hộ kinh doanh: " + code,
                        Map.of("permissionCode", code)
                );
            }
            // If both ALLOW and DENY appear for the same permission, DENY takes precedence.
            deduplicated.merge(code, item.effect(),
                    (existing, incoming) -> (existing == PermissionEffect.DENY || incoming == PermissionEffect.DENY)
                            ? PermissionEffect.DENY
                            : PermissionEffect.ALLOW);
        }

        userPermissionRepository.deleteByIdTenantIdAndIdUserId(caller.getTenantId(), target.getUserId());
        userPermissionRepository.flush();

        List<UserPermissionEntity> entities = deduplicated.entrySet().stream()
                .map(entry -> {
                    UserPermissionEntity entity = new UserPermissionEntity();
                    entity.setId(new UserPermissionId(caller.getTenantId(), target.getUserId(), entry.getKey()));
                    entity.setEffect(entry.getValue());
                    entity.setGrantedBy(caller.getUserId());
                    return entity;
                })
                .toList();
        if (!entities.isEmpty()) {
            userPermissionRepository.saveAll(entities);
            userPermissionRepository.flush();
        }

        target.setAuthVersion(target.getAuthVersion() + 1);
        UserEntity savedTarget = userRepository.save(target);
        authSessionRepository.revokeAllActiveByUserId(savedTarget.getUserId(), now, "PERMISSIONS_CHANGED");

        authAuditLogger.logWithinTransaction(
                caller.getTenantId(),
                caller.getUserId(),
                savedTarget.getUserId(),
                "STAFF_PERMISSIONS_UPDATE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "overrideCount", entities.size(),
                        "authVersion", savedTarget.getAuthVersion()
                )
        );

        return buildView(savedTarget);
    }

    private ActiveSessionContext requireTenantCaller(String rawAccessToken, Instant now) {
        ActiveSessionContext caller = sessionSupport.requireCompletedOnboardingSession(rawAccessToken, now);
        if (caller.tenant() == null || caller.user().getTenantId() == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }
        return caller;
    }

    private StaffPermissionsView buildView(UserEntity target) {
        List<String> rolePermissions = rolePermissionRepository.findByIdRoleCode(target.getRoleCode()).stream()
                .map(RolePermissionEntity::getId)
                .map(id -> id.getPermissionCode())
                .sorted()
                .toList();

        List<PermissionOverrideItem> overrides = userPermissionRepository
                .findByIdTenantIdAndIdUserId(target.getTenantId(), target.getUserId())
                .stream()
                .sorted(Comparator.comparing(e -> e.getId().getPermissionCode()))
                .map(e -> new PermissionOverrideItem(e.getId().getPermissionCode(), e.getEffect()))
                .toList();

        List<String> effective = effectivePermissionResolver.resolvePermissions(
                target.getTenantId(),
                target.getUserId(),
                target.getRoleCode()
        );

        return new StaffPermissionsView(
                target.getUserId(),
                target.getTenantId(),
                target.getRoleCode(),
                rolePermissions,
                overrides,
                effective
        );
    }
}
