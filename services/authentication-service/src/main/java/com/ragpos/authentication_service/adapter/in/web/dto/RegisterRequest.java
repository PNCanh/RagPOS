package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "Vui lòng nhập tên gian hàng hoặc thương hiệu.")
        @Size(max = 200, message = "Tên gian hàng tối đa 200 ký tự.")
        String businessName,

        @NotBlank(message = "Vui lòng nhập họ và tên Chủ hộ.")
        @Size(max = 150, message = "Họ và tên tối đa 150 ký tự.")
        String fullName,

        @NotBlank(message = "Vui lòng nhập số điện thoại.")
        String phone,

        @NotBlank(message = "Vui lòng nhập email.")
        String email,

        @NotBlank(message = "Vui lòng nhập mã số thuế.")
        String taxCode,

        @NotBlank(message = "Vui lòng nhập địa chỉ hộ kinh doanh.")
        @Size(max = 500, message = "Địa chỉ tối đa 500 ký tự.")
        String address,

        @NotBlank(message = "Vui lòng nhập mật khẩu.")
        String password,

        @NotBlank(message = "Vui lòng xác nhận mật khẩu.")
        String confirmPassword
) {
}
