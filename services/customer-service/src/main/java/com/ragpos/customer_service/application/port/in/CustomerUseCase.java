package com.ragpos.customer_service.application.port.in;

import com.ragpos.customer_service.application.query.CustomerView;
import com.ragpos.customer_service.application.query.PageResult;
import com.ragpos.customer_service.domain.model.CustomerStatus;

import java.util.UUID;

public interface CustomerUseCase {

    record CreateCustomerCommand(String fullName, String phone, String email, String address) {
    }

    /** Null fields are left unchanged; an empty phone/email/address clears the value. */
    record UpdateCustomerCommand(String fullName, String phone, String email, String address, CustomerStatus status) {
    }

    PageResult<CustomerView> search(UUID tenantId, String query, String phone, CustomerStatus status, int page, int size);

    CustomerView get(UUID tenantId, UUID customerId);

    CustomerView create(UUID tenantId, UUID actorUserId, CreateCustomerCommand command);

    CustomerView update(UUID tenantId, UUID customerId, UpdateCustomerCommand command);
}
