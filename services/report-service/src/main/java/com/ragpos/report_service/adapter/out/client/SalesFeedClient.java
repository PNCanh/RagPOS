package com.ragpos.report_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.FeedPage;
import com.ragpos.report_service.application.port.out.SourceFeeds.SalesFeedPort;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.UUID;

/** GET /internal/orders/completed?since=&page=&size= with X-Tenant-Id so Sales narrows to the tenant. */
@Component
public class SalesFeedClient implements SalesFeedPort {

    private static final int PAGE_SIZE = 200;
    private final RestClient client;

    public SalesFeedClient(@Qualifier("orderRestClient") RestClient client) {
        this.client = client;
    }

    @Override
    public FeedPage<CompletedOrder> completedSince(UUID tenantId, Instant since, int page) {
        try {
            FeedPage<CompletedOrder> body = client.get()
                    .uri(b -> b.path("/internal/orders/completed")
                            .queryParam("since", since.toString())
                            .queryParam("page", page)
                            .queryParam("size", PAGE_SIZE)
                            .build())
                    .headers(h -> {
                        String[] tenant = InternalRestClientFactory.tenantHeaders(tenantId, null);
                        h.set(tenant[0], tenant[1]);
                    })
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            return body == null ? new FeedPage<>(java.util.List.of(), page, 0) : body;
        } catch (RestClientException ex) {
            throw DomainException.serviceUnavailable("SALES_UNAVAILABLE", "Dịch vụ bán hàng không phản hồi: " + ex.getMessage());
        }
    }
}
