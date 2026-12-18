package com.ragpos.report_service.adapter.out.client;

import com.ragpos.report_service.application.port.out.TenantPort;
import com.ragpos.report_service.configuration.ReportProperties;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class DefaultTenantAdapter implements TenantPort {

    private final ReportProperties properties;

    public DefaultTenantAdapter(ReportProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<TenantInfo> find(UUID tenantId) {
        return Optional.of(new TenantInfo(tenantId.toString(), properties.getDefaultTimeZone(), properties.getDefaultCurrency()));
    }
}
