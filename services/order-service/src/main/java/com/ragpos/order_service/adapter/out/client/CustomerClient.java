package com.ragpos.order_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.port.out.CustomerPort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

@Component
public class CustomerClient implements CustomerPort {

    private final RestClient customerRestClient;

    public CustomerClient(RestClient customerRestClient) {
        this.customerRestClient = customerRestClient;
    }

    @Override
    public Optional<CustomerSnapshot> findById(UUID tenantId, UUID actorUserId, UUID customerId) {
        try {
            CustomerSnapshot snapshot = customerRestClient.get()
                    .uri("/internal/customers/{id}", customerId)
                    .headers(h -> {
                        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
                        for (int i = 0; i < pairs.length; i += 2) {
                            if (!pairs[i + 1].isEmpty()) h.set(pairs[i], pairs[i + 1]);
                        }
                    })
                    .retrieve()
                    .body(CustomerSnapshot.class);
            return Optional.ofNullable(snapshot);
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw DomainException.serviceUnavailable("CUSTOMER_UNAVAILABLE", "Không tra cứu được khách hàng: " + ex.getStatusCode().value());
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("CUSTOMER_UNAVAILABLE",
                    "Dịch vụ khách hàng không phản hồi; đơn hàng vẫn được giữ, hãy thử gắn khách lại sau.");
        }
    }
}
