package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles FR02 / UC03 Owner & Business Household self-registration.
 */
@Service
public class RegisterOwnerService implements RegisterOwnerUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;

    public RegisterOwnerService(
            TenantRepository tenantRepository,
            UserRepository userRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger
    ) {
        this.tenantRepository = tenantRepository;
        this.userRepository = userRepository;
        this.passwordHistoryRepository = passwordHistoryRepository;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
    }

    @Override
    @Transactional
    public RegisterOwnerResult registerOwner(RegisterOwnerCommand command) {
        String businessName = requireTrimmed(command.businessName(), "businessName", "Vui lòng nhập tên gian hàng hoặc thương hiệu.", 200);
        String fullName = requireTrimmed(command.fullName(), "fullName", "Vui lòng nhập họ và tên Chủ hộ.", 150);
        String address = requireTrimmed(command.address(), "address", "Vui lòng nhập địa chỉ hộ kinh doanh.", 500);
        String normalizedPhone = IdentifierNormalizer.requireValidPhone(command.phone());
        String normalizedEmail = IdentifierNormalizer.requireValidEmail(command.email());
        String normalizedTaxCode = IdentifierNormalizer.requireValidTaxCode(command.taxCode());

        if (command.confirmPassword() != null && !command.confirmPassword().equals(command.password())) {
            throw AuthException.badRequest(
                    "PASSWORD_MISMATCH",
                    "Mật khẩu xác nhận không khớp.",
                    Map.of("confirmPassword", "Mật khẩu xác nhận không khớp.")
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        PasswordPolicyValidator.requireValidPassword(command.password(), policy);

        Map<String, String> duplicateFields = new LinkedHashMap<>();
        if (tenantRepository.existsByTaxCode(normalizedTaxCode)) {
            duplicateFields.put("taxCode", "Mã số thuế đã được đăng ký trong hệ thống.");
        }
        if (userRepository.existsByEmailNormalized(normalizedEmail)) {
            duplicateFields.put("email", "Email đã được sử dụng bởi một tài khoản khác.");
        }
        if (userRepository.existsByPhoneNormalized(normalizedPhone)) {
            duplicateFields.put("phone", "Số điện thoại đã được sử dụng bởi một tài khoản khác.");
        }

        if (!duplicateFields.isEmpty()) {
            String errorCode = switch (duplicateFields.keySet().iterator().next()) {
                case "taxCode" -> duplicateFields.size() == 1 ? "TAX_CODE_ALREADY_EXISTS" : "DUPLICATE_REGISTRATION";
                case "email" -> duplicateFields.size() == 1 ? "EMAIL_ALREADY_EXISTS" : "DUPLICATE_REGISTRATION";
                default -> duplicateFields.size() == 1 ? "PHONE_ALREADY_EXISTS" : "DUPLICATE_REGISTRATION";
            };
            String message = String.join(" ", duplicateFields.values());
            authAuditLogger.log(
                    null,
                    null,
                    null,
                    "OWNER_REGISTER",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("taxCode", normalizedTaxCode, "duplicates", String.join(",", duplicateFields.keySet()))
            );
            throw AuthException.conflict(errorCode, message, duplicateFields);
        }

        TenantEntity tenant = new TenantEntity();
        tenant.setBusinessName(businessName);
        tenant.setTaxCode(normalizedTaxCode);
        tenant.setPhone(normalizedPhone);
        tenant.setAddress(address);
        tenant.setStatus(TenantStatus.PENDING);
        tenant.setTimeZone("Asia/Ho_Chi_Minh");
        tenant.setCurrency("VND");
        tenant.setAuthVersion(0L);
        TenantEntity savedTenant = tenantRepository.save(tenant);

        String encodedPassword = secretHasher.hash(command.password());
        UserEntity owner = new UserEntity();
        owner.setTenantId(savedTenant.getTenantId());
        owner.setRoleCode(RoleCode.OWNER);
        owner.setFullName(fullName);
        owner.setEmailNormalized(normalizedEmail);
        owner.setPhoneNormalized(normalizedPhone);
        owner.setPasswordHash(encodedPassword);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setMustChangePassword(false);
        owner.setMustSetupPin(false);
        owner.setAuthVersion(0L);
        UserEntity savedOwner = userRepository.save(owner);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(savedTenant.getTenantId());
        history.setUserId(savedOwner.getUserId());
        history.setPasswordHash(encodedPassword);
        passwordHistoryRepository.save(history);

        authAuditLogger.logWithinTransaction(
                savedTenant.getTenantId(),
                savedOwner.getUserId(),
                savedOwner.getUserId(),
                "OWNER_REGISTER",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("taxCode", normalizedTaxCode, "tenantStatus", TenantStatus.PENDING.name())
        );

        return new RegisterOwnerResult(
                savedTenant.getTenantId(),
                savedOwner.getUserId(),
                savedTenant.getBusinessName(),
                savedTenant.getTaxCode(),
                savedTenant.getStatus(),
                "Đăng ký tài khoản chủ hộ thành công. Vui lòng chờ Admin hệ thống phê duyệt trước khi đăng nhập."
        );
    }

    private String requireTrimmed(String raw, String field, String emptyMessage, int maxLength) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", emptyMessage, Map.of(field, emptyMessage));
        }
        if (trimmed.length() > maxLength) {
            String lengthMessage = "Giá trị vượt quá độ dài tối đa " + maxLength + " ký tự.";
            throw AuthException.badRequest("VALIDATION_ERROR", lengthMessage, Map.of(field, lengthMessage));
        }
        return trimmed;
    }
}
