package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase;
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
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import com.ragpos.authentication_service.domain.service.RoleHierarchyPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Implements tenant-scoped staff directory, creation, updates, locking, and disabling (BR-FR01-06).
 */
@Service
public class StaffManagementService implements StaffManagementUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final UserRepository userRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final AuthSessionRepository authSessionRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public StaffManagementService(
            UserRepository userRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            AuthSessionRepository authSessionRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.passwordHistoryRepository = passwordHistoryRepository;
        this.authSessionRepository = authSessionRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffMemberView> listStaff(
            String rawAccessToken,
            RoleCode roleFilter,
            UserStatus statusFilter,
            String search
    ) {
        Instant now = Instant.now();
        ActiveSessionContext caller = requireAuthorizedTenantCaller(rawAccessToken, "staff.read", "STAFF_LIST", null, now);
        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);

        return userRepository.findByTenantIdOrderByCreatedAtDesc(caller.user().getTenantId()).stream()
                .filter(user -> roleFilter == null || user.getRoleCode() == roleFilter)
                .filter(user -> statusFilter == null || user.getStatus() == statusFilter)
                .filter(user -> matchesSearch(user, normalizedSearch))
                .map(user -> toView(user, policy))
                .toList();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffMemberView createStaff(CreateStaffCommand command) {
        Instant now = Instant.now();
        ActiveSessionContext callerContext = requireAuthorizedTenantCaller(
                command.rawAccessToken(),
                "staff.create",
                "STAFF_CREATE",
                null,
                now
        );
        UserEntity caller = callerContext.user();

        if (command.roleCode() == null || !RoleHierarchyPolicy.isManagedStaffRole(command.roleCode())) {
            throw AuthException.badRequest(
                    "INVALID_STAFF_ROLE",
                    "Vai trò nhân sự chỉ được chọn MANAGER, SALES_STAFF hoặc WAREHOUSE_STAFF.",
                    Map.of("roleCode", "Vai trò nhân sự không hợp lệ.")
            );
        }
        assertCanManageRole(caller, command.roleCode(), null, "STAFF_CREATE");

        String fullName = requireFullName(command.fullName());
        String normalizedEmail = normalizeOptionalEmail(command.email());
        String normalizedPhone = normalizeOptionalPhone(command.phone());
        if (normalizedEmail == null && normalizedPhone == null) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng cung cấp ít nhất email hoặc số điện thoại cho nhân sự.",
                    Map.of("email", "Cần ít nhất email hoặc số điện thoại.")
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        PasswordPolicyValidator.requireValidPassword(command.temporaryPassword(), policy);
        assertUniqueContactsForCreate(normalizedEmail, normalizedPhone);

        String passwordHash = secretHasher.hash(command.temporaryPassword());
        UserEntity staff = new UserEntity();
        staff.setTenantId(caller.getTenantId());
        staff.setRoleCode(command.roleCode());
        staff.setFullName(fullName);
        staff.setEmailNormalized(normalizedEmail);
        staff.setPhoneNormalized(normalizedPhone);
        staff.setPasswordHash(passwordHash);
        staff.setStatus(UserStatus.ACTIVE);
        staff.setMustChangePassword(true);
        staff.setMustSetupPin(command.roleCode().isPinEligible());
        staff.setAuthVersion(0L);
        UserEntity saved = userRepository.save(staff);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(caller.getTenantId());
        history.setUserId(saved.getUserId());
        history.setPasswordHash(passwordHash);
        passwordHistoryRepository.save(history);

        authAuditLogger.logWithinTransaction(
                caller.getTenantId(),
                caller.getUserId(),
                saved.getUserId(),
                "STAFF_CREATE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("roleCode", saved.getRoleCode().name())
        );

        return toView(saved, policy);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffMemberView updateStaff(UpdateStaffCommand command) {
        Instant now = Instant.now();
        ActiveSessionContext callerContext = requireAuthorizedTenantCaller(
                command.rawAccessToken(),
                "staff.update",
                "STAFF_UPDATE",
                command.targetUserId(),
                now
        );
        UserEntity caller = callerContext.user();
        UserEntity target = findTargetInTenant(caller.getTenantId(), command.targetUserId());
        assertCanManageTargetUser(caller, target, "STAFF_UPDATE");

        if (target.getStatus() == UserStatus.DISABLED) {
            throw AuthException.conflict("USER_DISABLED", "Tài khoản nhân sự đã ngừng hoạt động.");
        }

        boolean roleChanged = false;
        if (command.roleCode() != null && command.roleCode() != target.getRoleCode()) {
            if (!RoleHierarchyPolicy.isManagedStaffRole(command.roleCode())) {
                throw AuthException.badRequest(
                        "INVALID_STAFF_ROLE",
                        "Vai trò nhân sự chỉ được chọn MANAGER, SALES_STAFF hoặc WAREHOUSE_STAFF.",
                        Map.of("roleCode", "Vai trò nhân sự không hợp lệ.")
                );
            }
            assertCanManageRole(caller, command.roleCode(), target.getUserId(), "STAFF_UPDATE");
            target.setRoleCode(command.roleCode());
            roleChanged = true;
        }

        if (command.fullName() != null) {
            target.setFullName(requireFullName(command.fullName()));
        }

        String updatedEmail = target.getEmailNormalized();
        if (command.email() != null) {
            updatedEmail = command.email().isBlank() ? null : IdentifierNormalizer.requireValidEmail(command.email());
        }
        String updatedPhone = target.getPhoneNormalized();
        if (command.phone() != null) {
            updatedPhone = command.phone().isBlank() ? null : IdentifierNormalizer.requireValidPhone(command.phone());
        }
        if (updatedEmail == null && updatedPhone == null) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Tài khoản phải giữ lại ít nhất email hoặc số điện thoại."
            );
        }

        assertUniqueContactsForUpdate(target.getUserId(), updatedEmail, updatedPhone);
        target.setEmailNormalized(updatedEmail);
        target.setPhoneNormalized(updatedPhone);

        if (roleChanged) {
            target.setAuthVersion(target.getAuthVersion() + 1);
            authSessionRepository.revokeAllActiveByUserId(target.getUserId(), now, "ROLE_CHANGED");
        }

        UserEntity saved = userRepository.save(target);
        authAuditLogger.logWithinTransaction(
                caller.getTenantId(),
                caller.getUserId(),
                saved.getUserId(),
                "STAFF_UPDATE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "roleCode", saved.getRoleCode().name(),
                        "roleChanged", roleChanged,
                        "authVersion", saved.getAuthVersion()
                )
        );

        return toView(saved, securityPolicyProvider.loadPolicies());
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffMemberView lockStaff(String rawAccessToken, UUID targetUserId) {
        Instant now = Instant.now();
        ActiveSessionContext callerContext = requireAuthorizedTenantCaller(
                rawAccessToken,
                "staff.lock",
                "STAFF_LOCK",
                targetUserId,
                now
        );
        UserEntity caller = callerContext.user();
        UserEntity target = findTargetInTenant(caller.getTenantId(), targetUserId);
        assertCanManageTargetUser(caller, target, "STAFF_LOCK");

        if (target.getStatus() == UserStatus.DISABLED) {
            throw AuthException.conflict("USER_DISABLED", "Tài khoản nhân sự đã ngừng hoạt động.");
        }

        target.setStatus(UserStatus.LOCKED);
        target.setAuthVersion(target.getAuthVersion() + 1);
        UserEntity saved = userRepository.save(target);
        authSessionRepository.revokeAllActiveByUserId(saved.getUserId(), now, "STAFF_LOCKED");

        authAuditLogger.logWithinTransaction(
                caller.getTenantId(),
                caller.getUserId(),
                saved.getUserId(),
                "STAFF_LOCK",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("authVersion", saved.getAuthVersion())
        );

        return toView(saved, securityPolicyProvider.loadPolicies());
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffMemberView disableStaff(String rawAccessToken, UUID targetUserId) {
        Instant now = Instant.now();
        ActiveSessionContext callerContext = requireAuthorizedTenantCaller(
                rawAccessToken,
                "staff.lock",
                "STAFF_DISABLE",
                targetUserId,
                now
        );
        UserEntity caller = callerContext.user();
        UserEntity target = findTargetInTenant(caller.getTenantId(), targetUserId);
        assertCanManageTargetUser(caller, target, "STAFF_DISABLE");

        target.setStatus(UserStatus.DISABLED);
        target.setLockedUntil(null);
        target.setAuthVersion(target.getAuthVersion() + 1);
        UserEntity saved = userRepository.save(target);
        authSessionRepository.revokeAllActiveByUserId(saved.getUserId(), now, "STAFF_DISABLED");

        authAuditLogger.logWithinTransaction(
                caller.getTenantId(),
                caller.getUserId(),
                saved.getUserId(),
                "STAFF_DISABLE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("authVersion", saved.getAuthVersion())
        );

        return toView(saved, securityPolicyProvider.loadPolicies());
    }

    private ActiveSessionContext requireAuthorizedTenantCaller(
            String rawAccessToken,
            String requiredPermission,
            String auditAction,
            UUID targetUserId,
            Instant now
    ) {
        ActiveSessionContext caller = sessionSupport.requireCompletedOnboardingSession(rawAccessToken, now);
        if (caller.tenant() == null || caller.user().getTenantId() == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }

        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                caller.user().getTenantId(),
                caller.user().getUserId(),
                caller.user().getRoleCode()
        );
        if (!permissions.contains(requiredPermission)) {
            authAuditLogger.log(
                    caller.user().getTenantId(),
                    caller.user().getUserId(),
                    targetUserId,
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", requiredPermission)
            );
            throw AuthException.forbidden("FORBIDDEN", "Bạn không có quyền thực hiện thao tác quản lý nhân sự này.");
        }
        return caller;
    }

    private UserEntity findTargetInTenant(UUID tenantId, UUID targetUserId) {
        return userRepository.findByUserIdAndTenantId(targetUserId, tenantId)
                .orElseThrow(() -> AuthException.notFound(
                        "STAFF_NOT_FOUND",
                        "Không tìm thấy tài khoản nhân sự trong hộ kinh doanh."
                ));
    }

    private void assertCanManageTargetUser(UserEntity caller, UserEntity target, String auditAction) {
        if (caller.getUserId().equals(target.getUserId())) {
            throw AuthException.forbidden(
                    "SELF_OPERATION_NOT_ALLOWED",
                    "Không thể tự thực hiện thao tác quản trị trên tài khoản của chính mình."
            );
        }
        assertCanManageRole(caller, target.getRoleCode(), target.getUserId(), auditAction);
    }

    private void assertCanManageRole(UserEntity caller, RoleCode targetRole, UUID targetUserId, String auditAction) {
        if (!RoleHierarchyPolicy.canManageTargetRole(caller.getRoleCode(), targetRole)) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    targetUserId,
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of(
                            "reason", "INSUFFICIENT_ROLE_HIERARCHY",
                            "callerRole", caller.getRoleCode().name(),
                            "targetRole", targetRole.name()
                    )
            );
            throw AuthException.forbidden(
                    "INSUFFICIENT_ROLE_HIERARCHY",
                    "Bạn không có quyền thực hiện thao tác này trên tài khoản đã chọn."
            );
        }
    }

    private void assertUniqueContactsForCreate(String email, String phone) {
        Map<String, String> duplicates = new LinkedHashMap<>();
        if (email != null && userRepository.existsByEmailNormalized(email)) {
            duplicates.put("email", "Email đã được sử dụng bởi một tài khoản khác.");
        }
        if (phone != null && userRepository.existsByPhoneNormalized(phone)) {
            duplicates.put("phone", "Số điện thoại đã được sử dụng bởi một tài khoản khác.");
        }
        if (!duplicates.isEmpty()) {
            throw AuthException.conflict("DUPLICATE_CONTACT", String.join(" ", duplicates.values()), duplicates);
        }
    }

    private void assertUniqueContactsForUpdate(UUID targetUserId, String email, String phone) {
        Map<String, String> duplicates = new LinkedHashMap<>();
        if (email != null && userRepository.existsByEmailNormalizedAndUserIdNot(email, targetUserId)) {
            duplicates.put("email", "Email đã được sử dụng bởi một tài khoản khác.");
        }
        if (phone != null && userRepository.existsByPhoneNormalizedAndUserIdNot(phone, targetUserId)) {
            duplicates.put("phone", "Số điện thoại đã được sử dụng bởi một tài khoản khác.");
        }
        if (!duplicates.isEmpty()) {
            throw AuthException.conflict("DUPLICATE_CONTACT", String.join(" ", duplicates.values()), duplicates);
        }
    }

    private static String requireFullName(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 150) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Họ và tên nhân sự không hợp lệ (1–150 ký tự).",
                    Map.of("fullName", "Họ và tên nhân sự không hợp lệ.")
            );
        }
        return trimmed;
    }

    private static String normalizeOptionalEmail(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return IdentifierNormalizer.requireValidEmail(raw);
    }

    private static String normalizeOptionalPhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return IdentifierNormalizer.requireValidPhone(raw);
    }

    private static boolean matchesSearch(UserEntity user, String normalizedSearch) {
        if (normalizedSearch.isEmpty()) {
            return true;
        }
        return (user.getFullName() != null && user.getFullName().toLowerCase(Locale.ROOT).contains(normalizedSearch))
                || (user.getEmailNormalized() != null && user.getEmailNormalized().contains(normalizedSearch))
                || (user.getPhoneNormalized() != null && user.getPhoneNormalized().contains(normalizedSearch));
    }

    private static StaffMemberView toView(UserEntity user, SecurityPolicySet policy) {
        return new StaffMemberView(
                user.getUserId(),
                user.getTenantId(),
                user.getFullName(),
                user.getEmailNormalized(),
                user.getPhoneNormalized(),
                user.getRoleCode(),
                user.getStatus(),
                user.isMustChangePassword(),
                user.isMustSetupPin(),
                user.getPinFailCount() >= policy.maxFailedAttempts(),
                user.getLastLoginAt(),
                user.getCreatedAt()
        );
    }
}
