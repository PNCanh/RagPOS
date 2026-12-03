package com.ragpos.report_service.configuration;

import com.ragpos.common.client.InternalRestClientFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(ReportProperties.class)
public class ClientConfig {

    @Bean
    public RestClient authRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.auth-url}") String url) {
        return factory.forBaseUrl(url);
    }

    @Bean
    public RestClient orderRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.order-url}") String url) {
        return factory.forBaseUrl(url);
    }

    @Bean
    public RestClient paymentRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.payment-url}") String url) {
        return factory.forBaseUrl(url);
    }
}
