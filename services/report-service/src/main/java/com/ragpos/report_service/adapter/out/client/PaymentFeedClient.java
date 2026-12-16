package com.ragpos.report_service.adapter.out.client;

import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.application.port.out.SourceFeeds.FeedPage;
import com.ragpos.report_service.application.port.out.SourceFeeds.PaymentFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.List;

/** GET /internal/refunds/succeeded?since=&page=&size= (Payment answers for every tenant). */
@Component
public class PaymentFeedClient implements PaymentFeedPort {

    private static final int PAGE_SIZE = 200;
    private final RestClient client;

    public PaymentFeedClient(@Qualifier("paymentRestClient") RestClient client) {
        this.client = client;
    }

    @Override
    public FeedPage<SucceededRefund> succeededSince(Instant since, int page) {
        try {
            FeedPage<SucceededRefund> body = client.get()
                    .uri(b -> b.path("/internal/refunds/succeeded")
                            .queryParam("since", since.toString())
                            .queryParam("page", page)
                            .queryParam("size", PAGE_SIZE)
                            .build())
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            return body == null ? new FeedPage<>(List.of(), page, 0) : body;
        } catch (RestClientException ex) {
            throw DomainException.serviceUnavailable("PAYMENT_UNAVAILABLE", "Dịch vụ thanh toán không phản hồi: " + ex.getMessage());
        }
    }
}
