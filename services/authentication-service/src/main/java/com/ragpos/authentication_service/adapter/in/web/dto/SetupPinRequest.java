package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record SetupPinRequest(
        @NotBlank(message = "Vui lòng nhập mã PIN 6 chữ số.")
        String pin,

        @NotBlank(message = "Vui lòng xác nhận mã PIN.")
        String confirmPin
) {
}
