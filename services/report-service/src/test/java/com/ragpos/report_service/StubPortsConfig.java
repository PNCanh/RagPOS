package com.ragpos.report_service;

import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.FeedPage;
import com.ragpos.report_service.application.port.out.SourceFeeds.PaymentFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SalesFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** In-memory Sales and Payment reconciliation feeds. */
@TestConfiguration
public class StubPortsConfig {

    public static class InMemoryFeeds implements SalesFeedPort, PaymentFeedPort {
        public final List<CompletedOrder> orders = new ArrayList<>();
        public final List<SucceededRefund> refunds = new ArrayList<>();

        @Override
        public FeedPage<CompletedOrder> completedSince(UUID tenantId, Instant since, int page) {
            List<CompletedOrder> items = orders.stream()
                    .filter(o -> o.tenantId().equals(tenantId) && !o.completedAt().isBefore(since))
                    .sorted((a, b) -> a.completedAt().compareTo(b.completedAt()))
                    .toList();
            return new FeedPage<>(page == 0 ? items : List.of(), page, items.isEmpty() ? 0 : 1);
        }

        @Override
        public FeedPage<SucceededRefund> succeededSince(Instant since, int page) {
            List<SucceededRefund> items = refunds.stream()
                    .filter(r -> !r.refundedAt().isBefore(since))
                    .sorted((a, b) -> a.refundedAt().compareTo(b.refundedAt()))
                    .toList();
            return new FeedPage<>(page == 0 ? items : List.of(), page, items.isEmpty() ? 0 : 1);
        }
    }

    @Bean
    @Primary
    InMemoryFeeds inMemoryFeeds() {
        return new InMemoryFeeds();
    }
}
