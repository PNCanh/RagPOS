package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogPageView;

import java.util.List;

public record AuditLogPageResponse(
        List<AuditLogEntryResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
    public static AuditLogPageResponse from(AuditLogPageView view) {
        return new AuditLogPageResponse(
                view.items().stream().map(AuditLogEntryResponse::from).toList(),
                view.page(),
                view.size(),
                view.totalElements(),
                view.totalPages()
        );
    }
}
