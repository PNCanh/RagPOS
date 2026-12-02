package com.ragpos.product_service.configuration;

import com.ragpos.common.client.InternalRestClientFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class ClientConfig {

    /** RestClient for inventory-service internal endpoints; tests replace this bean with a mocked server. */
    @Bean
    public RestClient inventoryRestClient(InternalRestClientFactory factory,
                                          @Value("${ragpos.clients.inventory-url}") String inventoryUrl) {
        return factory.forBaseUrl(inventoryUrl);
    }
}
