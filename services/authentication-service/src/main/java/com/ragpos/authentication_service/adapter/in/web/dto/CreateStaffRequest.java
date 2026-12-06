package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.domain.model.RoleCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreateStaffRequest(
        @NotBlank(message = "Vui lòng nhập họ và tên nhân sự.")
        String fullName,

        String email,

        String phone,

        @NotNull(message = "Vui lòng chọn vai trò cho nhân sự.")
        RoleCode role,

        @NotBlank(message = "Vui lòng nhập mật khẩu tạm cho nhân sự.")
        String temporaryPassword,

        @NotBlank(message = "Vui lòng xác nhận mật khẩu tạm cho nhân sự.")
        String confirmTemporaryPassword
) {
}
