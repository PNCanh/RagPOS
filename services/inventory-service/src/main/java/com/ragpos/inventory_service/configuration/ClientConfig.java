package com.ragpos.inventory_service.configuration;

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
    public RestClient orderRestClient(InternalRestClientFactory factory, @Value("${ragpos.clients.order-url}") String url) {
        return factory.forBaseUrl(url);
    }
}
