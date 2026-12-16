package com.ragpos.common.autoconfigure;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.outbox.OutboxPublisher;
import com.ragpos.common.outbox.OutboxRelayScheduler;
import com.ragpos.common.security.JwtVerifier;
import com.ragpos.common.security.RemoteSessionVerifier;
import com.ragpos.common.web.DomainExceptionHandler;
import com.ragpos.common.web.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RagposCommonAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, RagposCommonAutoConfiguration.class));

    /** Same bean names inventory/product already declare for their own classes. */
    @Configuration(proxyBeanMethods = false)
    static class ServiceOwnBeans {
        @Bean
        Object globalExceptionHandler() {
            return new Object();
        }

        @Bean
        Object outboxRelayScheduler() {
            return new Object();
        }

        @Bean
        JdbcTemplate jdbcTemplate() {
            return mock(JdbcTemplate.class);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return mock(PlatformTransactionManager.class);
        }
    }

    @Test
    void defaultsNeedNoJwtSecretAndRegisterOnlyAlwaysOnBeans() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(JwtVerifier.class);
            assertThat(context).doesNotHaveBean(RemoteSessionVerifier.class);
            assertThat(context).doesNotHaveBean(FilterRegistrationBean.class);
            assertThat(context).doesNotHaveBean(GlobalExceptionHandler.class);
            assertThat(context).doesNotHaveBean(IdempotencyService.class);
            assertThat(context).doesNotHaveBean(OutboxPublisher.class);
            assertThat(context).hasBean("ragposDomainExceptionHandler");
            assertThat(context).hasSingleBean(DomainExceptionHandler.class);
            assertThat(context).hasBean("ragposInternalRestClientFactory");
            assertThat(context).hasSingleBean(InternalRestClientFactory.class);
        });
    }

    @Test
    void everythingEnabledCoexistsWithServiceBeansOfSameShortNames() {
        runner.withUserConfiguration(ServiceOwnBeans.class)
                .withPropertyValues(
                        "ragpos.security.enabled=true",
                        "ragpos.security.jwt-secret=test-only-jwt-secret-key-at-least-32-bytes-long",
                        "ragpos.security.internal-secret=s",
                        "ragpos.security.auth-base-url=http://127.0.0.1:1",
                        "ragpos.web.global-exception-handler.enabled=true",
                        "ragpos.outbox.enabled=true",
                        "ragpos.outbox.poll-interval-ms=3600000")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("globalExceptionHandler");
                    assertThat(context).hasBean("outboxRelayScheduler");
                    assertThat(context).hasBean("ragposGlobalExceptionHandler");
                    assertThat(context).hasBean("ragposOutboxRelayScheduler");
                    assertThat(context).hasSingleBean(OutboxRelayScheduler.class);
                    assertThat(context).hasBean("ragposOutboxPublisher");
                    assertThat(context).hasBean("ragposIdempotencyService");
                    assertThat(context).hasBean("ragposJwtVerifier");
                    assertThat(context).hasBean("ragposRemoteSessionVerifier");
                    assertThat(context).hasBean("ragposAuthenticationFilter");
                });
    }

    @Test
    void localSessionCheckSkipsRemoteVerifier() {
        runner.withPropertyValues(
                        "ragpos.security.enabled=true",
                        "ragpos.security.jwt-secret=test-only-jwt-secret-key-at-least-32-bytes-long",
                        "ragpos.security.session-check=local")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(JwtVerifier.class);
                    assertThat(context).doesNotHaveBean(RemoteSessionVerifier.class);
                });
    }

    @Test
    void remoteSessionCheckWithoutAuthUrlFailsFast() {
        runner.withPropertyValues(
                        "ragpos.security.enabled=true",
                        "ragpos.security.jwt-secret=test-only-jwt-secret-key-at-least-32-bytes-long",
                        "ragpos.security.internal-secret=s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void idempotencyNeedsJdbcTemplateOnly() {
        runner.withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(IdempotencyService.class);
                    assertThat(context).doesNotHaveBean(OutboxPublisher.class);
                    assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class);
                });
    }
}
