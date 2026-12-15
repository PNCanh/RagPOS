package com.ragpos.report_service;

import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.FeedPage;
import com.ragpos.report_service.application.port.out.SourceFeeds.PaymentFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SalesFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import com.ragpos.report_service.application.port.out.TenantPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** In-memory stand-ins for Auth (tenant profile) and the Sales / Payment reconciliation feeds. */
@TestConfiguration
public class StubPortsConfig {

    public static class InMemoryTenantPort implements TenantPort {
        public String timeZone = "Asia/Ho_Chi_Minh";
        public String currency = "VND";

        @Override
        public Optional<TenantInfo> find(UUID tenantId) {
            return Optional.of(new TenantInfo("Tap hoa Hoa Mai", timeZone, currency));
        }
    }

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
    InMemoryTenantPort inMemoryTenantPort() {
        return new InMemoryTenantPort();
    }

    @Bean
    @Primary
    InMemoryFeeds inMemoryFeeds() {
        return new InMemoryFeeds();
    }
}
