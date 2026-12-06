package com.ragpos.customer_service.adapter.in.web.dto;

import com.ragpos.customer_service.domain.model.CustomerStatus;
import jakarta.validation.constraints.NotBlank;

public final class CustomerRequests {

    private CustomerRequests() {
    }

    public record CreateCustomer(
            @NotBlank(message = "Vui lòng nhập tên khách hàng.") String fullName,
            String phone,
            String email,
            String address
    ) {
    }

    public record UpdateCustomer(String fullName, String phone, String email, String address, CustomerStatus status) {
    }
}
