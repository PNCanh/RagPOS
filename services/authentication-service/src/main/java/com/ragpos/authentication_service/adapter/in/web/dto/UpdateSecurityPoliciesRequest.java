package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotEmpty;

import java.util.Map;

public record UpdateSecurityPoliciesRequest(
        @NotEmpty(message = "Danh sách chính sách bảo mật cần cập nhật không được để trống.")
        Map<String, Object> policies
) {
}
