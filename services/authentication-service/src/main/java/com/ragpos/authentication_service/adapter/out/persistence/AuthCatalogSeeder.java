package com.ragpos.authentication_service.adapter.out.persistence;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.PermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RoleEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionId;
import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RolePermissionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RoleRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Idempotently seeds roles, permissions, default role-permission mappings,
 * initial SYSTEM_ADMIN (when BOOTSTRAP_ADMIN_PASSWORD is supplied), and default security policies.
 */
@Component
public class AuthCatalogSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AuthCatalogSeeder.class);

    private record PermissionSeed(String code, String service, String description) {
    }

    private static final List<PermissionSeed> PERMISSIONS = List.of(
            new PermissionSeed("tenant.manage", "auth", "Quản lý danh sách, phê duyệt, khóa và gia hạn hộ kinh doanh"),
            new PermissionSeed("policy.manage", "auth", "Cấu hình chính sách bảo mật cấp hệ thống"),
            new PermissionSeed("audit.view.system", "auth", "Tra cứu nhật ký bảo mật toàn hệ thống"),
            new PermissionSeed("staff.read", "auth", "Xem danh sách nhân sự trong hộ kinh doanh"),
            new PermissionSeed("staff.create", "auth", "Tạo tài khoản quản lý và nhân viên trong hộ kinh doanh"),
            new PermissionSeed("staff.update", "auth", "Chỉnh sửa thông tin và vai trò nhân sự trong hộ kinh doanh"),
            new PermissionSeed("staff.lock", "auth", "Khóa, mở khóa hoặc ngừng hoạt động tài khoản nhân viên"),
            new PermissionSeed("staff.support", "auth", "Hỗ trợ mở khóa và cấp lại mật khẩu hoặc mã PIN nhân viên"),
            new PermissionSeed("staff.permission.manage", "auth", "Cấp hoặc thu hồi quyền bổ sung cho nhân sự"),
            new PermissionSeed("audit.view.tenant", "auth", "Tra cứu nhật ký bảo mật trong phạm vi hộ kinh doanh"),
            new PermissionSeed("sales.order.create", "sales", "Tạo và cập nhật đơn hàng nháp tại quầy POS"),
            new PermissionSeed("sales.order.read.own", "sales", "Tra cứu đơn hàng do bản thân thực hiện"),
            new PermissionSeed("sales.order.read.all", "sales", "Tra cứu toàn bộ đơn hàng của hộ kinh doanh"),
            new PermissionSeed("sales.order.cancel", "sales", "Hủy đơn hàng chưa hoàn tất"),
            new PermissionSeed("sales.return.create", "sales", "Tiếp nhận yêu cầu trả hàng"),
            new PermissionSeed("sales.return.approve", "sales", "Phê duyệt yêu cầu trả hàng và hoàn tiền"),
            new PermissionSeed("sales.discount.manage", "sales", "Thiết lập chính sách giảm giá của hộ kinh doanh"),
            new PermissionSeed("inventory.read", "inventory", "Tra cứu tồn kho, lượng giữ và danh sách sắp hết hàng"),
            new PermissionSeed("inventory.stock_in", "inventory", "Thực hiện nhập kho thủ công"),
            new PermissionSeed("inventory.stock_out", "inventory", "Thực hiện xuất kho ngoài giao dịch bán hàng"),
            new PermissionSeed("inventory.count", "inventory", "Thực hiện kiểm kê và gửi yêu cầu điều chỉnh tồn kho"),
            new PermissionSeed("inventory.history.read", "inventory", "Tra cứu lịch sử biến động và giữ hàng trong kho"),
            new PermissionSeed("inventory.return.receive", "inventory", "Tiếp nhận hàng trả vào kho"),
            new PermissionSeed("inventory.adjust.approve", "inventory", "Phê duyệt hoặc từ chối yêu cầu điều chỉnh tồn kho"),
            new PermissionSeed("inventory.threshold.manage", "inventory", "Thiết lập mức tồn kho tối thiểu"),
            new PermissionSeed("report.view", "report", "Xem và phân tích báo cáo doanh thu"),
            new PermissionSeed("report.export", "report", "Xuất tệp báo cáo doanh thu CSV"),
            new PermissionSeed("law.access", "knowledge", "Tra cứu văn bản luật và hỏi đáp trợ lý pháp lý"),
            new PermissionSeed("knowledge.manage", "knowledge", "Quản lý tài liệu cửa hàng cho trợ lý và hỏi đáp trên các tài liệu đó"),
            new PermissionSeed("product.read", "product", "Tra cứu sản phẩm"),
            new PermissionSeed("product.manage", "product", "Quản lý sản phẩm và danh mục"),
            new PermissionSeed("product.export", "product", "Xuất danh sách sản phẩm"),
            new PermissionSeed("customer.manage", "customer", "Quản lý khách hàng")
    );

    private static final Map<RoleCode, List<String>> ROLE_PERMISSIONS = Map.of(
            RoleCode.SYSTEM_ADMIN, List.of(
                    "tenant.manage", "policy.manage", "audit.view.system", "law.access"
            ),
            RoleCode.OWNER, List.of(
                    "staff.read", "staff.create", "staff.update", "staff.lock", "staff.support",
                    "staff.permission.manage", "audit.view.tenant",
                    "sales.order.create", "sales.order.read.own", "sales.order.read.all",
                    "sales.order.cancel", "sales.return.create", "sales.return.approve", "sales.discount.manage",
                    "inventory.read", "inventory.stock_in", "inventory.stock_out", "inventory.count",
                    "inventory.history.read", "inventory.return.receive", "inventory.adjust.approve",
                    "inventory.threshold.manage",
                    "product.read", "product.manage", "product.export", "customer.manage",
                    "report.view", "report.export", "law.access", "knowledge.manage"
            ),
            RoleCode.MANAGER, List.of(
                    "staff.read", "staff.support",
                    "sales.order.create", "sales.order.read.own", "sales.return.create",
                    "product.read", "product.manage", "product.export", "customer.manage",
                    "law.access"
            ),
            RoleCode.SALES_STAFF, List.of(
                    "sales.order.create", "sales.order.read.own", "sales.return.create", "sales.discount.manage",
                    "law.access"
            ),
            RoleCode.WAREHOUSE_STAFF, List.of(
                    "inventory.read", "inventory.stock_in", "inventory.stock_out",
                    "inventory.count", "inventory.history.read", "inventory.return.receive", "law.access"
            )
    );

    private final AuthProperties authProperties;
    private final RoleRepository roleRepository;
    private final PermissionRepository permissionRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserRepository userRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final SecurityPolicyRepository securityPolicyRepository;
    private final SecretHasher secretHasher;

    public AuthCatalogSeeder(
            AuthProperties authProperties,
            RoleRepository roleRepository,
            PermissionRepository permissionRepository,
            RolePermissionRepository rolePermissionRepository,
            UserRepository userRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            SecurityPolicyRepository securityPolicyRepository,
            SecretHasher secretHasher
    ) {
        this.authProperties = authProperties;
        this.roleRepository = roleRepository;
        this.permissionRepository = permissionRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.userRepository = userRepository;
        this.passwordHistoryRepository = passwordHistoryRepository;
        this.securityPolicyRepository = securityPolicyRepository;
        this.secretHasher = secretHasher;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!authProperties.getSeed().isEnabled()) {
            return;
        }
        seedRoles();
        seedPermissions();
        seedRolePermissions();
        Optional<UserEntity> systemAdmin = ensureBootstrapSystemAdmin();
        systemAdmin.ifPresent(this::seedDefaultSecurityPolicies);
    }

    private void seedRoles() {
        for (RoleCode roleCode : RoleCode.values()) {
            if (!roleRepository.existsById(roleCode)) {
                RoleEntity entity = new RoleEntity();
                entity.setRoleCode(roleCode);
                entity.setRoleName(roleCode.getDefaultDisplayName());
                entity.setScope(roleCode.getScope());
                roleRepository.save(entity);
            }
        }
    }

    private void seedPermissions() {
        for (PermissionSeed seed : PERMISSIONS) {
            PermissionEntity entity = permissionRepository.findById(seed.code())
                    .orElseGet(PermissionEntity::new);
            entity.setPermissionCode(seed.code());
            entity.setServiceName(seed.service());
            entity.setDescription(seed.description());
            permissionRepository.save(entity);
        }
    }

    private void seedRolePermissions() {
        for (Map.Entry<RoleCode, List<String>> entry : ROLE_PERMISSIONS.entrySet()) {
            RoleCode roleCode = entry.getKey();
            for (String permissionCode : entry.getValue()) {
                RolePermissionId id = new RolePermissionId(roleCode, permissionCode);
                if (!rolePermissionRepository.existsById(id)) {
                    rolePermissionRepository.save(new RolePermissionEntity(id));
                }
            }
        }
    }

    private Optional<UserEntity> ensureBootstrapSystemAdmin() {
        Optional<UserEntity> existing = userRepository.findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode.SYSTEM_ADMIN);
        if (existing.isPresent()) {
            return existing;
        }
        String rawPassword = authProperties.getBootstrap().getAdminPassword();
        if (rawPassword == null || rawPassword.isBlank()) {
            log.warn("No SYSTEM_ADMIN exists and BOOTSTRAP_ADMIN_PASSWORD is empty; skipping SYSTEM_ADMIN and default security_policies bootstrap.");
            return Optional.empty();
        }
        String email = IdentifierNormalizer.requireValidEmail(authProperties.getBootstrap().getAdminEmail());
        String passwordHash = secretHasher.hash(rawPassword);

        UserEntity admin = new UserEntity();
        admin.setTenantId(null);
        admin.setRoleCode(RoleCode.SYSTEM_ADMIN);
        admin.setFullName(authProperties.getBootstrap().getAdminName());
        admin.setEmailNormalized(email);
        admin.setPasswordHash(passwordHash);
        admin.setStatus(UserStatus.ACTIVE);
        UserEntity saved = userRepository.save(admin);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(null);
        history.setUserId(saved.getUserId());
        history.setPasswordHash(passwordHash);
        passwordHistoryRepository.save(history);

        log.info("Bootstrapped initial SYSTEM_ADMIN account with email={}", email);
        return Optional.of(saved);
    }

    private void seedDefaultSecurityPolicies(UserEntity systemAdmin) {
        for (Map.Entry<String, Object> entry : SecurityPolicyDefaults.allDefaults().entrySet()) {
            if (!securityPolicyRepository.existsById(entry.getKey())) {
                SecurityPolicyEntity entity = new SecurityPolicyEntity();
                entity.setPolicyKey(entry.getKey());
                entity.setPolicyValue(Map.of("value", entry.getValue()));
                entity.setModifiedBy(systemAdmin.getUserId());
                securityPolicyRepository.save(entity);
            }
        }
    }
}
