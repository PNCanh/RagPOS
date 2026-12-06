package com.ragpos.report_service.adapter.out.client;

import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.application.port.out.TenantPort;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;
import java.util.UUID;

/** GET /api/auth/internal/tenants/{id}: Auth checks X-Internal-Token itself (the factory already sets it). */
@Component
public class AuthClient implements TenantPort {

    private record TenantResponse(UUID tenantId, String businessName, String timeZone, String currency) {
    }

    private final RestClient client;

    public AuthClient(@Qualifier("authRestClient") RestClient client) {
        this.client = client;
    }

    @Override
    public Optional<TenantInfo> find(UUID tenantId) {
        try {
            TenantResponse body = client.get().uri("/api/auth/internal/tenants/{id}", tenantId).retrieve().body(TenantResponse.class);
            return body == null ? Optional.empty() : Optional.of(new TenantInfo(body.businessName(), body.timeZone(), body.currency()));
        } catch (HttpClientErrorException.NotFound ex) {
            return Optional.empty();
        } catch (RestClientException ex) {
            throw DomainException.serviceUnavailable("AUTH_UNAVAILABLE", "Dịch vụ xác thực không phản hồi: " + ex.getMessage());
        }
    }
}
