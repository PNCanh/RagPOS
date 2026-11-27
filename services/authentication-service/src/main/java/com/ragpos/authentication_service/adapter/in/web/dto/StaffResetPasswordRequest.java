package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record StaffResetPasswordRequest(
        @NotBlank(message = "Vui lòng nhập mật khẩu tạm cho nhân sự.")
        String temporaryPassword,

        @NotBlank(message = "Vui lòng xác nhận mật khẩu tạm cho nhân sự.")
        String confirmTemporaryPassword
) {
}
