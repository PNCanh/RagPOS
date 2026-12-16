package com.ragpos.order_service.adapter.out.client;

import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.LinkOrderCustomer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** GET customer /internal/customers/{id} with X-Tenant-Id (shared secret via ragpos-common). */
@Component
@ConditionalOnExpression("!'${order.clients.customer-url:}'.isBlank()")
public class CustomerHttpClient implements LinkOrderCustomer.Customers {

    private final RestClient client;

    public CustomerHttpClient(InternalRestClientFactory factory, @Value("${order.clients.customer-url}") String url) {
        this.client = factory.forBaseUrl(url);
    }

    @Override
    public Optional<LinkOrderCustomer.CustomerInfo> find(UUID tenantId, UUID customerId) {
        try {
            Customer customer = client.get().uri("/internal/customers/{id}", customerId)
                    .headers(h -> {
                        String[] pair = InternalRestClientFactory.tenantHeaders(tenantId, null);
                        h.set(pair[0], pair[1]);
                    })
                    .retrieve().body(Customer.class);
            if (customer == null || customer.customerId() == null) {
                throw DomainException.serviceUnavailable("CUSTOMER_SERVICE_UNAVAILABLE", "Customer service returned no data.");
            }
            return Optional.of(new LinkOrderCustomer.CustomerInfo(customer.customerId(), customer.status()));
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw DomainException.serviceUnavailable("CUSTOMER_SERVICE_UNAVAILABLE", "Customer service is unavailable.");
        } catch (RestClientException exception) {
            throw DomainException.serviceUnavailable("CUSTOMER_SERVICE_UNAVAILABLE", "Customer service is unavailable.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Customer(UUID customerId, String status) {
    }
}
