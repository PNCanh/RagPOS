package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.InvoiceHeaderUseCase;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuthException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Any active user of a tenant may read its store details and the name of a colleague who issued an invoice.
 */
@Service
public class InvoiceHeaderService implements InvoiceHeaderUseCase {

    private final UserRepository userRepository;
    private final AuthSessionSupport sessionSupport;

    public InvoiceHeaderService(UserRepository userRepository, AuthSessionSupport sessionSupport) {
        this.userRepository = userRepository;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceHeaderView getInvoiceHeader(String rawAccessToken, UUID issuedBy) {
        ActiveSessionContext caller = sessionSupport.requireActiveSession(rawAccessToken, Instant.now());
        TenantEntity tenant = caller.tenant();
        if (tenant == null || caller.user().getTenantId() == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }
        String issuedByName = issuedBy == null ? null : userRepository
                .findByUserIdAndTenantId(issuedBy, tenant.getTenantId())
                .map(UserEntity::getFullName)
                .orElse(null);
        return new InvoiceHeaderView(tenant.getBusinessName(), tenant.getTaxCode(), tenant.getAddress(), issuedByName);
    }
}
