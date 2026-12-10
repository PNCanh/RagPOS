package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.domain.model.RoleCode;

public record UpdateStaffRequest(
        String fullName,
        String email,
        String phone,
        RoleCode roleCode
) {
}
