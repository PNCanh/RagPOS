package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record ChangePasswordRequest(
        @NotBlank(message = "Vui lòng nhập mật khẩu hiện tại.")
        String currentPassword,

        @NotBlank(message = "Vui lòng nhập mật khẩu mới.")
        String newPassword,

        @NotBlank(message = "Vui lòng xác nhận mật khẩu mới.")
        String confirmNewPassword
) {
}
