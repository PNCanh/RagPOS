package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        String tenantCode,

        @NotBlank(message = "Vui lòng nhập email hoặc số điện thoại.")
        String identifier,

        @NotBlank(message = "Vui lòng nhập mật khẩu.")
        String password
) {
}
