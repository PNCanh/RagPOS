package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record ResetPasswordRequest(
        @NotBlank(message = "Vui lòng nhập email hoặc số điện thoại.")
        String identifier,

        @NotBlank(message = "Vui lòng nhập mã OTP.")
        String otp,

        @NotBlank(message = "Vui lòng nhập mật khẩu mới.")
        String newPassword,

        @NotBlank(message = "Vui lòng xác nhận mật khẩu mới.")
        String confirmNewPassword
) {
}
