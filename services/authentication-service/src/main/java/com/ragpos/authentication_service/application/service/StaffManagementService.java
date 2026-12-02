package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionId;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserPermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import com.ragpos.authentication_service.domain.service.RoleHierarchy;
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
 * Implements FR03 staff administration inside one tenant. Every mutation is audited; lock, disable,
 * role change and permission change bump {@code auth_version} and revoke the target's sessions.
 */
@Service
public class StaffManagementService implements StaffManagementUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    /** Permissions a Manager may never receive through user_permissions (docs/decisions.md). */
    private static final Set<String> MANAGER_FORBIDDEN_GRANTS = Set.of("inventory.adjust.approve");
    /** Auth-service permissions that are system scoped and never granted inside a tenant. */
    private static final Set<String> SYSTEM_ONLY_PERMISSIONS = Set.of("tenant.manage", "policy.manage", "audit.view.system");

    private final UserRepository userRepository;
    private final UserPermissionRepository userPermissionRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final PermissionRepository permissionRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final AuthSessionRepository authSessionRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public StaffManagementService(
            UserRepository userRepository,
            UserPermissionRepository userPermissionRepository,
            RolePermissionRepository rolePermissionRepository,
            PermissionRepository permissionRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            AuthSessionRepository authSessionRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.userPermissionRepository = userPermissionRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.permissionRepository = permissionRepository;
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
    public List<StaffView> listStaff(String rawAccessToken) {
        Caller caller = requireTenantCaller(rawAccessToken, "staff.read", "STAFF_LIST", null);
        return userRepository.findByTenantIdOrderByCreatedAtDesc(caller.tenantId()).stream()
                .sorted(Comparator.comparing(UserEntity::getRoleCode)
                        .thenComparing(UserEntity::getFullName, String.CASE_INSENSITIVE_ORDER))
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public StaffDetailView getStaff(String rawAccessToken, UUID targetUserId) {
        Caller caller = requireTenantCaller(rawAccessToken, "staff.read", "STAFF_READ", targetUserId);
        return toDetail(requireTenantUser(caller, targetUserId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PermissionCatalogEntry> listPermissionCatalog(String rawAccessToken) {
        requireTenantCaller(rawAccessToken, "staff.read", "PERMISSION_CATALOG", null);
        return permissionRepository.findAll().stream()
                .filter(p -> !SYSTEM_ONLY_PERMISSIONS.contains(p.getPermissionCode()))
                .sorted(Comparator.comparing(PermissionEntity::getServiceName)
                        .thenComparing(PermissionEntity::getPermissionCode))
                .map(p -> new PermissionCatalogEntry(p.getPermissionCode(), p.getServiceName(), p.getDescription()))
                .toList();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffView createStaff(CreateStaffCommand command) {
        Caller caller = requireTenantCaller(command.rawAccessToken(), "staff.create", "STAFF_CREATE", null);
        RoleCode role = requireAssignableRole(caller, command.role(), "STAFF_CREATE", null);
        String fullName = requireFullName(command.fullName());
        Identifiers identifiers = requireIdentifiers(command.email(), command.phone(), null);

        String temporaryPassword = command.temporaryPassword();
        if (temporaryPassword == null || temporaryPassword.isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Vui lòng nhập mật khẩu tạm cho nhân sự.",
                    Map.of("temporaryPassword", "Vui lòng nhập mật khẩu tạm cho nhân sự."));
        }
        if (!temporaryPassword.equals(command.confirmTemporaryPassword())) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Xác nhận mật khẩu tạm không khớp.",
                    Map.of("confirmTemporaryPassword", "Xác nhận mật khẩu tạm không khớp."));
        }
        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        PasswordPolicyValidator.requireValidPassword(temporaryPassword, policy);

        String encoded = secretHasher.hash(temporaryPassword);
        UserEntity user = new UserEntity();
        user.setTenantId(caller.tenantId());
        user.setRoleCode(role);
        user.setFullName(fullName);
        user.setEmailNormalized(identifiers.email());
        user.setPhoneNormalized(identifiers.phone());
        user.setPasswordHash(encoded);
        user.setStatus(UserStatus.ACTIVE);
        user.setMustChangePassword(true);
        user.setMustSetupPin(role.isPinEligible());
        user.setAuthVersion(0L);
        UserEntity saved = userRepository.save(user);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(caller.tenantId());
        history.setUserId(saved.getUserId());
        history.setPasswordHash(encoded);
        passwordHistoryRepository.save(history);

        // Same transaction as the insert: the audit row references the new user (auth_audit_logs FK).
        authAuditLogger.logWithinTransaction(caller.tenantId(), caller.userId(), saved.getUserId(), "STAFF_CREATE",
                SOURCE_SERVICE, AuditResult.SUCCEEDED,
                Map.of("role", role.name(), "mustChangePassword", true, "mustSetupPin", role.isPinEligible()));
        return toView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffView updateStaff(UpdateStaffCommand command) {
        Caller caller = requireTenantCaller(command.rawAccessToken(), "staff.update", "STAFF_UPDATE", command.targetUserId());
        UserEntity target = requireManageableUser(caller, command.targetUserId(), "STAFF_UPDATE");
        RoleCode newRole = command.role() == null ? target.getRoleCode() : command.role();
        boolean roleChanged = newRole != target.getRoleCode();
        if (roleChanged) {
            requireAssignableRole(caller, newRole, "STAFF_UPDATE", target.getUserId());
        }
        String fullName = requireFullName(command.fullName());
        Identifiers identifiers = requireIdentifiers(command.email(), command.phone(), target);

        target.setFullName(fullName);
        target.setEmailNormalized(identifiers.email());
        target.setPhoneNormalized(identifiers.phone());
        target.setRoleCode(newRole);
        if (roleChanged) {
            if (target.getPinHash() == null) {
                target.setMustSetupPin(newRole.isPinEligible());
            }
            invalidateSessions(target, "ROLE_CHANGED");
        }
        UserEntity saved = userRepository.save(target);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("role", saved.getRoleCode().name());
        details.put("roleChanged", roleChanged);
        audit(caller, saved.getUserId(), "STAFF_UPDATE", AuditResult.SUCCEEDED, details);
        return toView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffView lockStaff(String rawAccessToken, UUID targetUserId) {
        Caller caller = requireTenantCaller(rawAccessToken, "staff.lock", "STAFF_LOCK", targetUserId);
        UserEntity target = requireManageableUser(caller, targetUserId, "STAFF_LOCK");
        requireNotDisabled(target);
        target.setStatus(UserStatus.LOCKED);
        invalidateSessions(target, "ADMIN_LOCK");
        UserEntity saved = userRepository.save(target);
        audit(caller, saved.getUserId(), "STAFF_LOCK", AuditResult.SUCCEEDED, Map.of("authVersion", saved.getAuthVersion()));
        return toView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffView disableStaff(String rawAccessToken, UUID targetUserId) {
        Caller caller = requireTenantCaller(rawAccessToken, "staff.lock", "STAFF_DISABLE", targetUserId);
        UserEntity target = requireManageableUser(caller, targetUserId, "STAFF_DISABLE");
        requireNotDisabled(target);
        target.setStatus(UserStatus.DISABLED);
        target.setPinHash(null);
        invalidateSessions(target, "ADMIN_DISABLE");
        UserEntity saved = userRepository.save(target);
        audit(caller, saved.getUserId(), "STAFF_DISABLE", AuditResult.SUCCEEDED, Map.of("authVersion", saved.getAuthVersion()));
        return toView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public StaffDetailView replacePermissions(ReplacePermissionsCommand command) {
        Caller caller = requireTenantCaller(command.rawAccessToken(), "staff.permission.manage",
                "STAFF_PERMISSION_UPDATE", command.targetUserId());
        UserEntity target = requireManageableUser(caller, command.targetUserId(), "STAFF_PERMISSION_UPDATE");
        requireNotDisabled(target);

        Map<String, PermissionEffect> wanted = validateOverrides(caller, target, command.overrides());

        userPermissionRepository.deleteByIdTenantIdAndIdUserId(caller.tenantId(), target.getUserId());
        userPermissionRepository.flush();
        for (Map.Entry<String, PermissionEffect> entry : wanted.entrySet()) {
            UserPermissionEntity entity = new UserPermissionEntity();
            entity.setId(new UserPermissionId(caller.tenantId(), target.getUserId(), entry.getKey()));
            entity.setEffect(entry.getValue());
            entity.setGrantedBy(caller.userId());
            userPermissionRepository.save(entity);
        }
        userPermissionRepository.flush();
        invalidateSessions(target, "PERMISSIONS_CHANGED");
        UserEntity saved = userRepository.save(target);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("allow", codesWithEffect(wanted, PermissionEffect.ALLOW));
        details.put("deny", codesWithEffect(wanted, PermissionEffect.DENY));
        audit(caller, saved.getUserId(), "STAFF_PERMISSION_UPDATE", AuditResult.SUCCEEDED, details);
        return toDetail(saved);
    }

    private Map<String, PermissionEffect> validateOverrides(Caller caller, UserEntity target, List<PermissionOverride> overrides) {
        Map<String, PermissionEffect> wanted = new LinkedHashMap<>();
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        Set<String> known = permissionRepository.findAll().stream()
                .map(PermissionEntity::getPermissionCode)
                .collect(Collectors.toSet());
        for (PermissionOverride override : overrides == null ? List.<PermissionOverride>of() : overrides) {
            String code = override.permissionCode() == null ? "" : override.permissionCode().trim();
            if (code.isEmpty() || override.effect() == null) {
                fieldErrors.put("overrides", "Mỗi quyền cần có mã quyền và hiệu lực ALLOW/DENY.");
                continue;
            }
            if (!known.contains(code)) {
                fieldErrors.put(code, "Mã quyền không tồn tại.");
            } else if (override.effect() == PermissionEffect.ALLOW && SYSTEM_ONLY_PERMISSIONS.contains(code)) {
                fieldErrors.put(code, "Không thể cấp quyền cấp hệ thống cho nhân sự.");
            } else if (override.effect() == PermissionEffect.ALLOW && !caller.permissions().contains(code)) {
                fieldErrors.put(code, "Bạn không thể cấp quyền mà chính bạn không có.");
            } else if (override.effect() == PermissionEffect.ALLOW
                    && target.getRoleCode() == RoleCode.MANAGER && MANAGER_FORBIDDEN_GRANTS.contains(code)) {
                fieldErrors.put(code, "Quản lý không được cấp quyền phê duyệt điều chỉnh tồn kho.");
            } else {
                wanted.put(code, override.effect());
            }
        }
        if (!fieldErrors.isEmpty()) {
            audit(caller, target.getUserId(), "STAFF_PERMISSION_UPDATE", AuditResult.FAILED,
                    Map.of("reason", "INVALID_OVERRIDES", "fields", String.join(",", fieldErrors.keySet())));
            throw AuthException.badRequest("INVALID_PERMISSION_OVERRIDES", "Danh sách quyền không hợp lệ.", fieldErrors);
        }
        return wanted;
    }

    private static List<String> codesWithEffect(Map<String, PermissionEffect> overrides, PermissionEffect effect) {
        return overrides.entrySet().stream()
                .filter(e -> e.getValue() == effect)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    // ---- authorization helpers -------------------------------------------------------------

    private Caller requireTenantCaller(String rawAccessToken, String requiredPermission, String auditAction, UUID targetUserId) {
        ActiveSessionContext context = sessionSupport.requireActiveSession(rawAccessToken, Instant.now());
        UserEntity user = context.user();
        if (context.tenant() == null || user.getTenantId() == null) {
            throw AuthException.forbidden("TENANT_CONTEXT_REQUIRED", "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS.");
        }
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                user.getTenantId(), user.getUserId(), user.getRoleCode());
        Caller caller = new Caller(user.getUserId(), user.getTenantId(), user.getRoleCode(), permissions);
        if (!permissions.contains(requiredPermission)) {
            audit(caller, targetUserId, auditAction, AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", requiredPermission));
            throw AuthException.forbidden("FORBIDDEN", "Bạn không có quyền thực hiện thao tác quản lý nhân sự này.");
        }
        return caller;
    }

    private UserEntity requireTenantUser(Caller caller, UUID targetUserId) {
        return userRepository.findByUserIdAndTenantId(targetUserId, caller.tenantId())
                .orElseThrow(() -> AuthException.notFound("STAFF_NOT_FOUND", "Không tìm thấy tài khoản nhân sự trong hộ kinh doanh."));
    }

    private UserEntity requireManageableUser(Caller caller, UUID targetUserId, String auditAction) {
        UserEntity target = requireTenantUser(caller, targetUserId);
        if (!RoleHierarchy.canManage(caller.role(), target.getRoleCode())) {
            audit(caller, target.getUserId(), auditAction, AuditResult.FAILED, Map.of(
                    "reason", "INSUFFICIENT_ROLE_HIERARCHY",
                    "callerRole", caller.role().name(),
                    "targetRole", target.getRoleCode().name()));
            throw AuthException.forbidden("INSUFFICIENT_ROLE_HIERARCHY", "Bạn không có quyền thực hiện thao tác này trên tài khoản đã chọn.");
        }
        return target;
    }

    private RoleCode requireAssignableRole(Caller caller, RoleCode role, String auditAction, UUID targetUserId) {
        if (role == null) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Vui lòng chọn vai trò cho nhân sự.",
                    Map.of("role", "Vui lòng chọn vai trò cho nhân sự."));
        }
        if (!RoleHierarchy.canManage(caller.role(), role)) {
            audit(caller, targetUserId, auditAction, AuditResult.FAILED, Map.of(
                    "reason", "INSUFFICIENT_ROLE_HIERARCHY",
                    "callerRole", caller.role().name(),
                    "requestedRole", role.name()));
            throw AuthException.forbidden("INSUFFICIENT_ROLE_HIERARCHY", "Bạn không có quyền gán vai trò này.");
        }
        return role;
    }

    private static void requireNotDisabled(UserEntity target) {
        if (target.getStatus() == UserStatus.DISABLED) {
            throw AuthException.conflict("USER_DISABLED", "Tài khoản nhân sự đã bị vô hiệu hóa.");
        }
    }

    // ---- validation helpers ----------------------------------------------------------------

    private static String requireFullName(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Vui lòng nhập họ và tên nhân sự.",
                    Map.of("fullName", "Vui lòng nhập họ và tên nhân sự."));
        }
        if (trimmed.length() > 150) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Họ và tên tối đa 150 ký tự.",
                    Map.of("fullName", "Họ và tên tối đa 150 ký tự."));
        }
        return trimmed;
    }

    /** Normalizes email/phone, requires at least one, and rejects identifiers used by another account. */
    private Identifiers requireIdentifiers(String rawEmail, String rawPhone, UserEntity existing) {
        String email = IdentifierNormalizer.normalizeEmail(rawEmail) == null ? null : IdentifierNormalizer.requireValidEmail(rawEmail);
        String phone = IdentifierNormalizer.normalizePhone(rawPhone) == null ? null : IdentifierNormalizer.requireValidPhone(rawPhone);
        if (email == null && phone == null) {
            String message = "Cần ít nhất email hoặc số điện thoại để nhân sự đăng nhập.";
            throw AuthException.badRequest("VALIDATION_ERROR", message, Map.of("email", message));
        }
        String currentEmail = existing == null ? null : existing.getEmailNormalized();
        String currentPhone = existing == null ? null : existing.getPhoneNormalized();
        Map<String, String> duplicates = new LinkedHashMap<>();
        if (email != null && !email.equals(currentEmail) && userRepository.existsByEmailNormalized(email)) {
            duplicates.put("email", "Email đã được sử dụng bởi một tài khoản khác.");
        }
        if (phone != null && !phone.equals(currentPhone) && userRepository.existsByPhoneNormalized(phone)) {
            duplicates.put("phone", "Số điện thoại đã được sử dụng bởi một tài khoản khác.");
        }
        if (!duplicates.isEmpty()) {
            String code = duplicates.size() > 1 ? "DUPLICATE_IDENTIFIER"
                    : duplicates.containsKey("email") ? "EMAIL_ALREADY_EXISTS" : "PHONE_ALREADY_EXISTS";
            throw AuthException.conflict(code, String.join(" ", duplicates.values()), duplicates);
        }
        return new Identifiers(email, phone);
    }

    private void invalidateSessions(UserEntity target, String reason) {
        target.setAuthVersion(target.getAuthVersion() + 1);
        authSessionRepository.revokeAllActiveByUserId(target.getUserId(), Instant.now(), reason);
    }

    private void audit(Caller caller, UUID targetUserId, String action, AuditResult result, Map<String, Object> details) {
        authAuditLogger.log(caller.tenantId(), caller.userId(), targetUserId, action, SOURCE_SERVICE, result, details);
    }

    // ---- projections -----------------------------------------------------------------------

    private StaffView toView(UserEntity user) {
        return new StaffView(
                user.getUserId(),
                user.getFullName(),
                user.getEmailNormalized(),
                user.getPhoneNormalized(),
                user.getRoleCode(),
                user.getStatus(),
                user.isMustChangePassword(),
                user.isMustSetupPin(),
                user.getPinHash() != null && !user.getPinHash().isBlank(),
                user.getLastLoginAt(),
                user.getCreatedAt()
        );
    }

    private StaffDetailView toDetail(UserEntity user) {
        List<String> rolePermissions = rolePermissionRepository.findByIdRoleCode(user.getRoleCode()).stream()
                .map(RolePermissionEntity::getId)
                .map(id -> id.getPermissionCode())
                .sorted()
                .toList();
        List<PermissionOverride> overrides = userPermissionRepository
                .findByIdTenantIdAndIdUserId(user.getTenantId(), user.getUserId()).stream()
                .sorted(Comparator.comparing(o -> o.getId().getPermissionCode()))
                .map(o -> new PermissionOverride(o.getId().getPermissionCode(), o.getEffect()))
                .toList();
        List<String> effective = effectivePermissionResolver.resolvePermissions(
                user.getTenantId(), user.getUserId(), user.getRoleCode());
        return new StaffDetailView(toView(user), rolePermissions, overrides, effective);
    }

    private record Caller(UUID userId, UUID tenantId, RoleCode role, List<String> permissions) {
    }

    private record Identifiers(String email, String phone) {
    }
}
