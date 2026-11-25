package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Implements FR03/UC05 tenant-scoped staff account support (unlock, temporary password reset, PIN reset).
 */
@Service
public class StaffSupportService implements StaffSupportUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final String REQUIRED_PERMISSION = "staff.support";

    private final UserRepository userRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;
    private final PasswordCredentialSupport passwordCredentialSupport;

    public StaffSupportService(
            UserRepository userRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            SecurityPolicyProvider securityPolicyProvider,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport,
            PasswordCredentialSupport passwordCredentialSupport
    ) {
        this.userRepository = userRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.securityPolicyProvider = securityPolicyProvider;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
        this.passwordCredentialSupport = passwordCredentialSupport;
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffSupportResult unlockStaff(String rawAccessToken, UUID targetUserId) {
        Instant now = Instant.now();
        SupportContext context = resolveAuthorizedContext(rawAccessToken, targetUserId, "STAFF_UNLOCK", now);
        UserEntity caller = context.caller().user();
        UserEntity target = context.target();

        target.setPasswordFailCount(0);
        target.setPinFailCount(0);
        target.setLockedUntil(null);
        if (target.getStatus() == UserStatus.LOCKED) {
            target.setStatus(UserStatus.ACTIVE);
        }
        UserEntity savedTarget = userRepository.save(target);

        authAuditLogger.log(
                caller.getTenantId(),
                caller.getUserId(),
                savedTarget.getUserId(),
                "STAFF_UNLOCK",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("targetRole", savedTarget.getRoleCode().name())
        );

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        return toResult(savedTarget, policy, "Đã mở khóa tài khoản nhân sự thành công.");
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffSupportResult resetStaffPassword(ResetStaffPasswordCommand command) {
        Instant now = Instant.now();
        SupportContext context = resolveAuthorizedContext(
                command.rawAccessToken(),
                command.targetUserId(),
                "STAFF_RESET_PASSWORD",
                now
        );
        UserEntity caller = context.caller().user();
        UserEntity target = context.target();

        String temporaryPassword = command.temporaryPassword();
        if (temporaryPassword == null || temporaryPassword.isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập mật khẩu tạm cho nhân sự.",
                    Map.of("temporaryPassword", "Vui lòng nhập mật khẩu tạm cho nhân sự.")
            );
        }
        if (command.confirmTemporaryPassword() != null
                && !temporaryPassword.equals(command.confirmTemporaryPassword())) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Xác nhận mật khẩu tạm không khớp.",
                    Map.of("confirmTemporaryPassword", "Xác nhận mật khẩu tạm không khớp.")
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        PasswordPolicyValidator.requireValidPassword(temporaryPassword, policy);
        passwordCredentialSupport.assertNotPasswordReused(
                target,
                temporaryPassword,
                policy,
                caller.getUserId(),
                "STAFF_RESET_PASSWORD"
        );

        UserEntity savedTarget = passwordCredentialSupport.applyPasswordUpdate(
                target,
                temporaryPassword,
                true,
                true,
                "ADMIN_RESET_PASSWORD",
                now
        );

        authAuditLogger.log(
                caller.getTenantId(),
                caller.getUserId(),
                savedTarget.getUserId(),
                "STAFF_RESET_PASSWORD",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "targetRole", savedTarget.getRoleCode().name(),
                        "mustChangePassword", true,
                        "authVersion", savedTarget.getAuthVersion()
                )
        );

        return toResult(savedTarget, policy, "Đã cấp lại mật khẩu tạm. Nhân sự cần đổi mật khẩu sau khi đăng nhập.");
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffSupportResult resetStaffPin(String rawAccessToken, UUID targetUserId) {
        Instant now = Instant.now();
        SupportContext context = resolveAuthorizedContext(rawAccessToken, targetUserId, "STAFF_RESET_PIN", now);
        UserEntity caller = context.caller().user();
        UserEntity target = context.target();

        if (!target.getRoleCode().isPinEligible()) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    target.getUserId(),
                    "STAFF_RESET_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_NOT_SUPPORTED_FOR_ROLE", "targetRole", target.getRoleCode().name())
            );
            throw AuthException.badRequest(
                    "PIN_NOT_SUPPORTED_FOR_ROLE",
                    "Vai trò của tài khoản này không sử dụng mã PIN nhanh."
            );
        }

        target.setPinHash(null);
        target.setPinFailCount(0);
        target.setMustSetupPin(true);
        UserEntity savedTarget = userRepository.save(target);

        authAuditLogger.log(
                caller.getTenantId(),
                caller.getUserId(),
                savedTarget.getUserId(),
                "STAFF_RESET_PIN",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "targetRole", savedTarget.getRoleCode().name(),
                        "mustSetupPin", true
                )
        );

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        return toResult(savedTarget, policy, "Đã đặt lại trạng thái PIN. Nhân sự cần thiết lập PIN 6 chữ số mới khi vào ca.");
    }

    private SupportContext resolveAuthorizedContext(
            String rawAccessToken,
            UUID targetUserId,
            String auditAction,
            Instant now
    ) {
        ActiveSessionContext callerContext = sessionSupport.requireActiveSession(rawAccessToken, now);
        UserEntity caller = callerContext.user();
        if (callerContext.tenant() == null || caller.getTenantId() == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }

        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                caller.getTenantId(),
                caller.getUserId(),
                caller.getRoleCode()
        );
        if (!permissions.contains(REQUIRED_PERMISSION)) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    targetUserId,
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", REQUIRED_PERMISSION)
            );
            throw AuthException.forbidden(
                    "FORBIDDEN",
                    "Bạn không có quyền thực hiện thao tác hỗ trợ nhân sự."
            );
        }

        UserEntity target = userRepository.findByUserIdAndTenantId(targetUserId, caller.getTenantId())
                .orElseThrow(() -> AuthException.notFound(
                        "STAFF_NOT_FOUND",
                        "Không tìm thấy tài khoản nhân sự trong hộ kinh doanh."
                ));

        if (!canManageRole(caller.getRoleCode(), target.getRoleCode())) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    target.getUserId(),
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of(
                            "reason", "INSUFFICIENT_ROLE_HIERARCHY",
                            "callerRole", caller.getRoleCode().name(),
                            "targetRole", target.getRoleCode().name()
                    )
            );
            throw AuthException.forbidden(
                    "INSUFFICIENT_ROLE_HIERARCHY",
                    "Bạn không có quyền thực hiện thao tác này trên tài khoản đã chọn."
            );
        }

        if (target.getStatus() == UserStatus.DISABLED) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    target.getUserId(),
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "USER_DISABLED")
            );
            throw AuthException.conflict(
                    "USER_DISABLED",
                    "Tài khoản nhân sự đã bị vô hiệu hóa."
            );
        }

        return new SupportContext(callerContext, target);
    }

    private boolean canManageRole(RoleCode callerRole, RoleCode targetRole) {
        if (callerRole == RoleCode.OWNER) {
            return targetRole == RoleCode.MANAGER
                    || targetRole == RoleCode.SALES_STAFF
                    || targetRole == RoleCode.WAREHOUSE_STAFF;
        }
        if (callerRole == RoleCode.MANAGER) {
            return targetRole == RoleCode.SALES_STAFF
                    || targetRole == RoleCode.WAREHOUSE_STAFF;
        }
        return false;
    }

    private StaffSupportResult toResult(UserEntity user, SecurityPolicySet policy, String message) {
        return new StaffSupportResult(
                user.getUserId(),
                user.getFullName(),
                user.getRoleCode(),
                user.getStatus(),
                user.isMustChangePassword(),
                user.isMustSetupPin(),
                user.getPinFailCount() >= policy.maxFailedAttempts(),
                message
        );
    }

    private record SupportContext(ActiveSessionContext caller, UserEntity target) {
    }
}
