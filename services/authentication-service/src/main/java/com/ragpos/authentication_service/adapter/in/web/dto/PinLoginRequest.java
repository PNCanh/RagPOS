package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record PinLoginRequest(
        UUID tenantId,

        @NotNull(message = "Vui lòng chọn tài khoản nhân viên.")
        UUID userId,

        @NotBlank(message = "Vui lòng nhập mã PIN.")
        String pin
) {
}
