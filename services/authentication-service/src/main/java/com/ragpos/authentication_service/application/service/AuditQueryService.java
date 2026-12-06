package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.AuditQueryUseCase;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuthException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.criteria.Predicate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read-only audit browsing. {@code audit.view.system} sees every tenant (optionally filtered);
 * {@code audit.view.tenant} is pinned to the caller's own tenant.
 */
@Service
public class AuditQueryService implements AuditQueryUseCase {

    private static final int MAX_PAGE_SIZE = 200;

    private final AuthAuditLogRepository auditLogRepository;
    private final UserRepository userRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthSessionSupport sessionSupport;

    public AuditQueryService(
            AuthAuditLogRepository auditLogRepository,
            UserRepository userRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthSessionSupport sessionSupport
    ) {
        this.auditLogRepository = auditLogRepository;
        this.userRepository = userRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public AuditPage query(AuditQuery query) {
        ActiveSessionContext context = sessionSupport.requireActiveSession(query.rawAccessToken(), Instant.now());
        UserEntity caller = context.user();
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                caller.getTenantId(), caller.getUserId(), caller.getRoleCode());

        boolean systemScope = permissions.contains("audit.view.system");
        UUID tenantFilter;
        if (systemScope) {
            tenantFilter = query.tenantId();
        } else if (permissions.contains("audit.view.tenant") && caller.getTenantId() != null) {
            tenantFilter = caller.getTenantId();
        } else {
            throw AuthException.forbidden("FORBIDDEN", "Bạn không có quyền xem nhật ký bảo mật.");
        }

        int size = Math.max(1, Math.min(MAX_PAGE_SIZE, query.size()));
        int page = Math.max(0, query.page());
        String action = query.action() == null || query.action().isBlank() ? null : query.action().trim().toUpperCase();

        Specification<AuthAuditLogEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (tenantFilter != null) {
                predicates.add(cb.equal(root.get("tenantId"), tenantFilter));
            }
            if (action != null) {
                predicates.add(cb.equal(root.get("action"), action));
            }
            if (query.result() != null) {
                predicates.add(cb.equal(root.get("result"), query.result()));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<AuthAuditLogEntity> result = auditLogRepository.findAll(
                spec, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "occurredAt")));

        Set<UUID> userIds = new HashSet<>();
        for (AuthAuditLogEntity entry : result.getContent()) {
            if (entry.getActorUserId() != null) {
                userIds.add(entry.getActorUserId());
            }
            if (entry.getTargetUserId() != null) {
                userIds.add(entry.getTargetUserId());
            }
        }
        Map<UUID, String> names = userIds.isEmpty() ? Map.of() : userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(UserEntity::getUserId, UserEntity::getFullName, (a, b) -> a));

        List<AuditEntryView> items = result.getContent().stream()
                .map(entry -> new AuditEntryView(
                        entry.getAuditId(),
                        entry.getTenantId(),
                        entry.getActorUserId(),
                        names.get(entry.getActorUserId()),
                        entry.getTargetUserId(),
                        names.get(entry.getTargetUserId()),
                        entry.getAction(),
                        entry.getSourceService(),
                        entry.getResult(),
                        entry.getDetails(),
                        entry.getOccurredAt()))
                .toList();
        return new AuditPage(items, page, size, result.getTotalElements(), systemScope);
    }
}
