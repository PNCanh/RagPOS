package com.ragpos.order_service.configuration;

import com.ragpos.common.client.InternalRestClientFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@Configuration
@EnableScheduling
public class ClientConfig {

    @Bean
    public RestClient productRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.product-url}") String url) {
        return factory.forBaseUrl(url);
    }

    @Bean
    public RestClient customerRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.customer-url}") String url) {
        return factory.forBaseUrl(url);
    }

    @Bean
    public RestClient inventoryRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.inventory-url}") String url) {
        return factory.forBaseUrl(url);
    }

    @Bean
    public RestClient paymentRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.payment-url}") String url) {
        return factory.forBaseUrl(url);
    }
}
