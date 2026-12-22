package com.ragpos.rag_service.adapter.out.client;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetryTest {

    @Test
    void retriesAnOverloadedModelButNotARejectedRequest() {
        AtomicInteger calls = new AtomicInteger();
        String result = Retry.onTransientErrors(() -> {
            if (calls.incrementAndGet() == 1) throw HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "overloaded", null, null, null);
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(calls).hasValue(2);

        AtomicInteger rejected = new AtomicInteger();
        assertThatThrownBy(() -> Retry.onTransientErrors(() -> {
            rejected.incrementAndGet();
            throw HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "bad", null, null, null);
        })).isInstanceOf(HttpClientErrorException.class);
        assertThat(rejected).hasValue(1);
    }
}
