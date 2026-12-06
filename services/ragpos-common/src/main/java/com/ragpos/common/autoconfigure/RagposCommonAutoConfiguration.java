package com.ragpos.common.autoconfigure;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.outbox.OutboxProperties;
import com.ragpos.common.outbox.OutboxPublisher;
import com.ragpos.common.outbox.OutboxRelayScheduler;
import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.common.security.CurrentPrincipal;
import com.ragpos.common.security.JwtVerifier;
import com.ragpos.common.security.PermissionInterceptor;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.common.web.GlobalExceptionHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

/**
 * Registers the shared security filter, permission interceptor, principal argument resolver, error handler,
 * internal REST client factory, idempotency service and (optionally) the outbox relay.
 */
@AutoConfiguration(after = {JdbcTemplateAutoConfiguration.class, JacksonAutoConfiguration.class})
@EnableConfigurationProperties({SecurityProperties.class, OutboxProperties.class})
public class RagposCommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JwtVerifier jwtVerifier(SecurityProperties properties) {
        return new JwtVerifier(properties);
    }

    @Bean
    public FilterRegistrationBean<AuthenticationFilter> authenticationFilter(SecurityProperties properties,
                                                                             JwtVerifier jwtVerifier,
                                                                             ObjectMapper objectMapper) {
        FilterRegistrationBean<AuthenticationFilter> registration =
                new FilterRegistrationBean<>(new AuthenticationFilter(properties, jwtVerifier, objectMapper));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public InternalRestClientFactory internalRestClientFactory(SecurityProperties securityProperties,
                                                               @Value("${spring.application.name:unknown}") String applicationName,
                                                               @Value("${ragpos.client.connect-timeout-ms:2000}") long connectTimeoutMs,
                                                               @Value("${ragpos.client.read-timeout-ms:5000}") long readTimeoutMs) {
        return new InternalRestClientFactory(securityProperties, applicationName,
                Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs));
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public IdempotencyService idempotencyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        return new IdempotencyService(jdbcTemplate, objectMapper);
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public OutboxPublisher outboxPublisher(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        return new OutboxPublisher(jdbcTemplate, objectMapper);
    }

    @Configuration
    static class WebConfig implements WebMvcConfigurer {
        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new PermissionInterceptor());
        }

        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new CurrentPrincipal());
        }
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(prefix = "ragpos.outbox", name = "enabled", havingValue = "true")
    static class OutboxRelayConfig {
        @Bean
        public OutboxRelayScheduler outboxRelayScheduler(JdbcTemplate jdbcTemplate,
                                                         PlatformTransactionManager transactionManager,
                                                         OutboxProperties properties,
                                                         ObjectMapper objectMapper,
                                                         InternalRestClientFactory clientFactory) {
            return new OutboxRelayScheduler(jdbcTemplate, new TransactionTemplate(transactionManager), properties,
                    objectMapper, clientFactory);
        }
    }
}
