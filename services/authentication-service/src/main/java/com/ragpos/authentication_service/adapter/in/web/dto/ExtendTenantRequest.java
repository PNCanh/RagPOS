package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record ExtendTenantRequest(
        @Min(value = 1, message = "Số tháng gia hạn phải từ 1 đến 60.")
        @Max(value = 60, message = "Số tháng gia hạn phải từ 1 đến 60.")
        int months
) {
}
