package com.ragpos.order_service.application.command;

import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** Sets or clears orders.customer_id on a DRAFT order owned by the caller. */
@Service
public class LinkOrderCustomer {

    private final Store store;
    private final ObjectProvider<Customers> customers;

    public LinkOrderCustomer(Store store, ObjectProvider<Customers> customers) {
        this.store = store;
        this.customers = customers;
    }

    public void link(UUID tenantId, UUID actorId, UUID orderId, UUID customerId) {
        if (customerId != null) {
            Customers directory = customers.getIfAvailable();
            if (directory == null) {
                throw DomainException.serviceUnavailable("CUSTOMER_SERVICE_UNAVAILABLE",
                        "Customer integration is not configured.");
            }
            CustomerInfo customer = directory.find(tenantId, customerId).orElseThrow(
                    () -> DomainException.notFound("CUSTOMER_NOT_FOUND", "Customer not found."));
            if (!"ACTIVE".equals(customer.status())) {
                throw DomainException.conflict("CUSTOMER_INACTIVE", "Customer is not active.");
            }
        }
        store.set(tenantId, actorId, orderId, customerId);
    }

    /** Empty when the order does not exist or the caller may not see it. */
    public Optional<Optional<UUID>> find(UUID tenantId, UUID actorId, boolean canReadAll, UUID orderId) {
        return store.find(tenantId, actorId, canReadAll, orderId);
    }

    public interface Customers {
        Optional<CustomerInfo> find(UUID tenantId, UUID customerId);
    }

    public record CustomerInfo(UUID customerId, String status) {
    }

    public interface Store {
        void set(UUID tenantId, UUID actorId, UUID orderId, UUID customerId);

        Optional<Optional<UUID>> find(UUID tenantId, UUID actorId, boolean canReadAll, UUID orderId);
    }
}
