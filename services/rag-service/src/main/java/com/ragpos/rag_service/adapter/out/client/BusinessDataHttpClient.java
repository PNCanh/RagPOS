package com.ragpos.rag_service.adapter.out.client;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.BusinessDataPort;
import com.ragpos.rag_service.configuration.ServiceUrlsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Calls the household's services with the caller's own Authorization header and cookie, exactly as the browser would. */
@Component
public class BusinessDataHttpClient implements BusinessDataPort {

    private static final Logger log = LoggerFactory.getLogger(BusinessDataHttpClient.class);

    private final ServiceUrlsProperties urls;
    private final RestClient client;

    public BusinessDataHttpClient(ServiceUrlsProperties urls) {
        this.urls = urls;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(20));
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public JsonNode revenue(Caller caller, LocalDate from, LocalDate to) {
        return get(caller, UriComponentsBuilder.fromUriString(urls.getReportUrl()).path("/api/reports/revenue")
                .queryParam("from", from).queryParam("to", to).queryParam("groupBy", "day"));
    }

    @Override
    public JsonNode products(Caller caller, LocalDate from, LocalDate to, String sort) {
        return get(caller, UriComponentsBuilder.fromUriString(urls.getReportUrl()).path("/api/reports/products")
                .queryParam("from", from).queryParam("to", to).queryParam("sort", sort));
    }

    @Override
    public JsonNode orders(Caller caller, Instant createdFrom, Instant createdTo, String status, int page, int size) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(urls.getOrderUrl()).path("/api/orders")
                .queryParam("page", page).queryParam("size", size);
        if (createdFrom != null) uri.queryParam("createdFrom", createdFrom);
        if (createdTo != null) uri.queryParam("createdTo", createdTo);
        if (status != null) uri.queryParam("status", status);
        return get(caller, uri);
    }

    @Override
    public JsonNode balances(Caller caller, String query, int page, int size) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(urls.getInventoryUrl()).path("/api/inventory/balances")
                .queryParam("page", page).queryParam("size", size);
        if (query != null && !query.isBlank()) uri.queryParam("q", query);
        return get(caller, uri);
    }

    @Override
    public JsonNode catalog(Caller caller, String query, int page, int size) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(urls.getProductUrl()).path("/api/products")
                .queryParam("page", page).queryParam("size", size);
        if (query != null && !query.isBlank()) uri.queryParam("q", query);
        return get(caller, uri);
    }

    @Override
    public JsonNode staff(Caller caller) {
        return get(caller, UriComponentsBuilder.fromUriString(urls.getAuthUrl()).path("/api/auth/staff"));
    }

    @Override
    public JsonNode staffPermissions(Caller caller, UUID userId) {
        return get(caller, UriComponentsBuilder.fromUriString(urls.getAuthUrl()).path("/api/auth/staff/{userId}/permissions")
                .uriVariables(java.util.Map.of("userId", userId)));
    }

    @Override
    public JsonNode ledger(Caller caller, UUID productId, Instant from, Instant to, int size) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(urls.getInventoryUrl()).path("/api/inventory/ledger/stock")
                .queryParam("productId", productId).queryParam("page", 0).queryParam("size", size);
        if (from != null) uri.queryParam("from", from);
        if (to != null) uri.queryParam("to", to);
        return get(caller, uri);
    }

    private JsonNode get(Caller caller, UriComponentsBuilder uri) {
        URI target = uri.encode().build().toUri();
        try {
            JsonNode body = client.get().uri(target)
                    .headers(headers -> {
                        if (caller.authorization() != null) headers.set(HttpHeaders.AUTHORIZATION, caller.authorization());
                        if (caller.cookie() != null) headers.set(HttpHeaders.COOKIE, caller.cookie());
                    })
                    .retrieve().body(JsonNode.class);
            if (body == null) throw DomainException.serviceUnavailable("BUSINESS_DATA_UNAVAILABLE", "Dịch vụ dữ liệu trả kết quả rỗng.");
            return body;
        } catch (RestClientResponseException e) {
            HttpStatusCode status = e.getStatusCode();
            if (status.value() == 401 || status.value() == 403) {
                throw DomainException.forbidden("BUSINESS_DATA_FORBIDDEN", "Tài khoản không có quyền xem dữ liệu này.");
            }
            log.warn("Business data request {} failed: HTTP {}", target.getPath(), status.value());
            throw DomainException.serviceUnavailable("BUSINESS_DATA_UNAVAILABLE", "Dịch vụ dữ liệu bán hàng không phản hồi.");
        } catch (RestClientException e) {
            log.warn("Business data request {} failed: {}", target.getPath(), e.getMessage());
            throw DomainException.serviceUnavailable("BUSINESS_DATA_UNAVAILABLE", "Dịch vụ dữ liệu bán hàng không phản hồi.");
        }
    }
}
