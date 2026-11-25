package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.PinAuthenticationUseCase;
import com.ragpos.authentication_service.application.port.in.PosStaffSummary;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Implements FR01/UC02 Quick PIN onboarding setup, POS staff lookup, and 6-digit PIN login.
 */
@Service
public class PinAuthenticationService implements PinAuthenticationUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final List<RoleCode> PIN_ELIGIBLE_ROLES = List.of(
            RoleCode.MANAGER,
            RoleCode.SALES_STAFF,
            RoleCode.WAREHOUSE_STAFF
    );

    private final UserRepository userRepository;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public PinAuthenticationService(
            UserRepository userRepository,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PosStaffSummary> listPosStaff(String rawAccessToken) {
        Instant now = Instant.now();
        ActiveSessionContext caller = sessionSupport.requireActiveSession(rawAccessToken, now);
        if (caller.tenant() == null || caller.user().getTenantId() == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        return userRepository
                .findByTenantIdAndStatusAndRoleCodeIn(caller.tenant().getTenantId(), UserStatus.ACTIVE, PIN_ELIGIBLE_ROLES)
                .stream()
                .sorted(Comparator.comparing(UserEntity::getFullName, String.CASE_INSENSITIVE_ORDER))
                .map(staff -> new PosStaffSummary(
                        staff.getUserId(),
                        staff.getFullName(),
                        staff.getRoleCode(),
                        staff.getPinHash() != null && !staff.getPinHash().isBlank(),
                        staff.getPinFailCount() >= policy.maxFailedAttempts(),
                        staff.isMustSetupPin()
                ))
                .toList();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public AuthenticatedUserView setupPin(SetupPinCommand command) {
        Instant now = Instant.now();
        ActiveSessionContext caller = sessionSupport.requireActiveSession(command.rawAccessToken(), now);
        UserEntity user = caller.user();
        TenantEntity tenant = caller.tenant();

        if (!user.getRoleCode().isPinEligible()) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PIN_SETUP",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_NOT_SUPPORTED_FOR_ROLE", "role", user.getRoleCode().name())
            );
            throw AuthException.forbidden(
                    "PIN_NOT_SUPPORTED_FOR_ROLE",
                    "Vai trò hiện tại không hỗ trợ đăng nhập bằng mã PIN nhanh."
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        if (user.getPinFailCount() >= policy.maxFailedAttempts()) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PIN_SETUP",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_LOCKED")
            );
            throw AuthException.forbidden(
                    "PIN_LOCKED",
                    "Chức năng đăng nhập bằng PIN đang bị khóa. Vui lòng liên hệ Quản lý/Chủ hộ để đặt lại PIN."
            );
        }

        String pin = command.pin() == null ? "" : command.pin().trim();
        String confirmPin = command.confirmPin() == null ? "" : command.confirmPin().trim();
        PasswordPolicyValidator.requireValidPin(pin);
        if (!pin.equals(confirmPin)) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Mã PIN xác nhận không khớp.",
                    Map.of("confirmPin", "Mã PIN xác nhận không khớp.")
            );
        }

        user.setPinHash(secretHasher.hash(pin));
        user.setMustSetupPin(false);
        user.setPinFailCount(0);
        UserEntity savedUser = userRepository.save(user);

        authAuditLogger.log(
                savedUser.getTenantId(),
                savedUser.getUserId(),
                savedUser.getUserId(),
                "PIN_SETUP",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("role", savedUser.getRoleCode().name())
        );

        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                savedUser.getTenantId(),
                savedUser.getUserId(),
                savedUser.getRoleCode()
        );
        return sessionSupport.toUserView(savedUser, tenant, permissions);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public AuthenticatedSessionResult loginWithPin(LoginPinCommand command) {
        Instant now = Instant.now();
        TenantEntity tenant = resolveTargetTenant(command, now);

        if (command.userId() == null) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng chọn tài khoản nhân viên.",
                    Map.of("userId", "Vui lòng chọn tài khoản nhân viên.")
            );
        }

        UserEntity targetUser = userRepository.findByUserIdAndTenantId(command.userId(), tenant.getTenantId()).orElse(null);
        if (targetUser == null) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    null,
                    command.userId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "USER_NOT_FOUND")
            );
            throw AuthException.unauthorized("INVALID_PIN_CREDENTIALS", "Tài khoản hoặc mã PIN không chính xác.");
        }

        if (!targetUser.getRoleCode().isPinEligible()) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_NOT_SUPPORTED_FOR_ROLE", "role", targetUser.getRoleCode().name())
            );
            throw AuthException.forbidden(
                    "PIN_NOT_SUPPORTED_FOR_ROLE",
                    "Tài khoản này không hỗ trợ đăng nhập nhanh bằng mã PIN."
            );
        }

        try {
            sessionSupport.assertUserActive(targetUser, now);
            sessionSupport.assertTenantActive(tenant, now);
        } catch (AuthException ex) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", ex.getErrorCode())
            );
            throw ex;
        }

        if (targetUser.isMustChangePassword()) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MUST_CHANGE_PASSWORD")
            );
            throw AuthException.forbidden(
                    "MUST_CHANGE_PASSWORD",
                    "Tài khoản cần đăng nhập bằng mật khẩu để đổi mật khẩu lần đầu trước khi sử dụng mã PIN."
            );
        }

        if (targetUser.getPinHash() == null || targetUser.getPinHash().isBlank() || targetUser.isMustSetupPin()) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_NOT_CONFIGURED")
            );
            throw AuthException.forbidden(
                    "PIN_NOT_CONFIGURED",
                    "Tài khoản chưa thiết lập mã PIN cá nhân. Vui lòng đăng nhập bằng mật khẩu để thiết lập PIN."
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        if (targetUser.getPinFailCount() >= policy.maxFailedAttempts()) {
            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "PIN_LOCKED", "failCount", targetUser.getPinFailCount())
            );
            throw AuthException.forbidden(
                    "PIN_LOCKED",
                    "Chức năng đăng nhập bằng PIN đã bị khóa do nhập sai quá " + policy.maxFailedAttempts()
                            + " lần. Vui lòng liên hệ Quản lý/Chủ hộ để mở khóa hoặc đặt lại PIN."
            );
        }

        String pin = command.pin() == null ? "" : command.pin().trim();
        PasswordPolicyValidator.requireValidPin(pin);

        if (!secretHasher.matches(pin, targetUser.getPinHash())) {
            int nextFailCount = targetUser.getPinFailCount() + 1;
            targetUser.setPinFailCount(nextFailCount);
            userRepository.save(targetUser);

            if (nextFailCount >= policy.maxFailedAttempts()) {
                authAuditLogger.log(
                        tenant.getTenantId(),
                        targetUser.getUserId(),
                        targetUser.getUserId(),
                        "LOGIN_PIN",
                        SOURCE_SERVICE,
                        AuditResult.FAILED,
                        Map.of("reason", "PIN_MAX_ATTEMPTS", "failCount", nextFailCount)
                );
                throw AuthException.forbidden(
                        "PIN_LOCKED",
                        "Bạn đã nhập sai mã PIN quá " + policy.maxFailedAttempts()
                                + " lần. Chức năng đăng nhập nhanh đã bị khóa, vui lòng liên hệ Quản lý/Chủ hộ."
                );
            }

            authAuditLogger.log(
                    tenant.getTenantId(),
                    targetUser.getUserId(),
                    targetUser.getUserId(),
                    "LOGIN_PIN",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "INVALID_PIN", "failCount", nextFailCount)
            );
            throw AuthException.unauthorized("INVALID_PIN_CREDENTIALS", "Mã PIN không chính xác.");
        }

        targetUser.setPinFailCount(0);
        targetUser.setLastLoginAt(now);
        UserEntity savedUser = userRepository.save(targetUser);

        AuthenticatedSessionResult result = sessionSupport.issueSession(savedUser, tenant, policy, now);
        authAuditLogger.log(
                tenant.getTenantId(),
                savedUser.getUserId(),
                savedUser.getUserId(),
                "LOGIN_PIN",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("role", savedUser.getRoleCode().name())
        );
        return result;
    }

    private TenantEntity resolveTargetTenant(LoginPinCommand command, Instant now) {
        if (command.rawAccessToken() != null && !command.rawAccessToken().isBlank()) {
            ActiveSessionContext caller = sessionSupport.requireActiveSession(command.rawAccessToken(), now);
            if (caller.tenant() == null) {
                throw AuthException.forbidden(
                        "TENANT_CONTEXT_REQUIRED",
                        "Phiên hiện tại không gắn với hộ kinh doanh POS."
                );
            }
            if (command.tenantId() != null && !command.tenantId().equals(caller.tenant().getTenantId())) {
                authAuditLogger.log(
                        caller.tenant().getTenantId(),
                        caller.user().getUserId(),
                        command.userId(),
                        "LOGIN_PIN",
                        SOURCE_SERVICE,
                        AuditResult.FAILED,
                        Map.of("reason", "CROSS_TENANT_ACCESS", "targetTenantId", command.tenantId().toString())
                );
                throw AuthException.forbidden(
                        "CROSS_TENANT_ACCESS",
                        "Không thể đăng nhập nhanh sang hộ kinh doanh khác."
                );
            }
            return caller.tenant();
        }

        if (command.tenantId() == null) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng đăng nhập quầy POS hoặc cung cấp hộ kinh doanh để mở khóa PIN.",
                    Map.of("tenantId", "Thiếu thông tin hộ kinh doanh.")
            );
        }

        TenantEntity tenant = sessionSupport.resolveTenant(command.tenantId());
        if (tenant == null) {
            throw AuthException.unauthorized("TENANT_NOT_FOUND", "Không tìm thấy hộ kinh doanh liên kết.");
        }
        sessionSupport.assertTenantActive(tenant, now);
        return tenant;
    }
}
