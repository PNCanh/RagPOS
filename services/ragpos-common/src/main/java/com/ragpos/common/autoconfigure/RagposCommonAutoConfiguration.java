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
import com.ragpos.common.security.RemoteSessionVerifier;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.common.web.DomainExceptionHandler;
import com.ragpos.common.web.GlobalExceptionHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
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
 * Registers the shared helpers. Every bean name is prefixed with {@code ragpos} so it cannot collide with a
 * service's own beans (e.g. {@code globalExceptionHandler}, {@code outboxRelayScheduler}).
 * <ul>
 *   <li>always: {@link DomainExceptionHandler}, {@link InternalRestClientFactory}, principal argument resolver;</li>
 *   <li>{@code ragpos.security.enabled=true}: JWT verifier, authentication filter, permission interceptor and,
 *       unless {@code ragpos.security.session-check=local}, the {@link RemoteSessionVerifier};</li>
 *   <li>{@code ragpos.web.global-exception-handler.enabled=true}: the full {@link GlobalExceptionHandler};</li>
 *   <li>a {@link JdbcTemplate} bean: {@link IdempotencyService};</li>
 *   <li>{@code ragpos.outbox.enabled=true} and a {@link JdbcTemplate}: outbox publisher and relay.</li>
 * </ul>
 */
@AutoConfiguration(after = {JdbcTemplateAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
        JacksonAutoConfiguration.class})
@EnableConfigurationProperties({SecurityProperties.class, OutboxProperties.class})
public class RagposCommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public DomainExceptionHandler ragposDomainExceptionHandler() {
        return new DomainExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ragpos.web.global-exception-handler", name = "enabled", havingValue = "true")
    public GlobalExceptionHandler ragposGlobalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public InternalRestClientFactory ragposInternalRestClientFactory(SecurityProperties securityProperties,
                                                                     @Value("${spring.application.name:unknown}") String applicationName,
                                                                     @Value("${ragpos.client.connect-timeout-ms:2000}") long connectTimeoutMs,
                                                                     @Value("${ragpos.client.read-timeout-ms:5000}") long readTimeoutMs) {
        return new InternalRestClientFactory(securityProperties, applicationName,
                Duration.ofMillis(connectTimeoutMs), Duration.ofMillis(readTimeoutMs));
    }

    @Bean
    @ConditionalOnBean(JdbcTemplate.class)
    @ConditionalOnMissingBean
    public IdempotencyService ragposIdempotencyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        return new IdempotencyService(jdbcTemplate, objectMapper);
    }

    @Configuration(proxyBeanMethods = false)
    static class RagposPrincipalResolverConfig implements WebMvcConfigurer {
        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new CurrentPrincipal());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "ragpos.security", name = "enabled", havingValue = "true")
    static class RagposSecurityConfig implements WebMvcConfigurer {

        @Bean
        @ConditionalOnMissingBean
        public JwtVerifier ragposJwtVerifier(SecurityProperties properties) {
            return new JwtVerifier(properties);
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "ragpos.security", name = "session-check", havingValue = "remote",
                matchIfMissing = true)
        public RemoteSessionVerifier ragposRemoteSessionVerifier(SecurityProperties properties) {
            return new RemoteSessionVerifier(properties);
        }

        @Bean
        public FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter(
                SecurityProperties properties, JwtVerifier jwtVerifier, ObjectMapper objectMapper,
                ObjectProvider<RemoteSessionVerifier> remoteSessionVerifier) {
            FilterRegistrationBean<AuthenticationFilter> registration = new FilterRegistrationBean<>(
                    new AuthenticationFilter(properties, jwtVerifier, objectMapper, remoteSessionVerifier.getIfAvailable()));
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
            registration.addUrlPatterns("/*");
            return registration;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new PermissionInterceptor());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "ragpos.outbox", name = "enabled", havingValue = "true")
    @ConditionalOnBean(JdbcTemplate.class)
    static class RagposOutboxPublisherConfig {
        @Bean
        @ConditionalOnMissingBean
        public OutboxPublisher ragposOutboxPublisher(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
            return new OutboxPublisher(jdbcTemplate, objectMapper);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(prefix = "ragpos.outbox", name = "enabled", havingValue = "true")
    @ConditionalOnBean({JdbcTemplate.class, PlatformTransactionManager.class})
    static class RagposOutboxRelayConfig {
        @Bean
        @ConditionalOnMissingBean
        public OutboxRelayScheduler ragposOutboxRelayScheduler(JdbcTemplate jdbcTemplate,
                                                               PlatformTransactionManager transactionManager,
                                                               OutboxProperties properties,
                                                               ObjectMapper objectMapper,
                                                               InternalRestClientFactory clientFactory) {
            return new OutboxRelayScheduler(jdbcTemplate, new TransactionTemplate(transactionManager), properties,
                    objectMapper, clientFactory);
        }
    }
}
