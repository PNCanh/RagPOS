package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.domain.model.RoleCode;
import jakarta.validation.constraints.NotBlank;

public record UpdateStaffRequest(
        @NotBlank(message = "Vui lòng nhập họ và tên nhân sự.")
        String fullName,

        String email,

        String phone,

        /** Null keeps the current role. */
        RoleCode role
) {
}
