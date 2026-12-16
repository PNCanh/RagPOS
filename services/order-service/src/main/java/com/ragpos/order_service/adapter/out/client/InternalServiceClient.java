package com.ragpos.order_service.adapter.out.client;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class InternalServiceClient {

    private final RestClient client;

    InternalServiceClient(String url, String credential) {
        if (url.isBlank() || credential.isBlank()) {
            client = null;
            return;
        }
        var http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader("X-Internal-Service-Credential", credential).build();
    }

    RestClient http() {
        if (client == null) {
            throw new RestClientException("Missing internal service configuration");
        }
        return client;
    }
}
