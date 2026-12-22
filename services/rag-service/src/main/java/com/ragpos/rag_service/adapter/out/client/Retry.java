package com.ragpos.rag_service.adapter.out.client;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.function.Supplier;

/** Retries a model call on errors that usually pass (rate limit, overload, network): hosted models often answer 429/503 briefly. */
final class Retry {

    static final int ATTEMPTS = 3;
    private static final long DELAY_MILLIS = 1000;

    private Retry() {
    }

    static <T> T onTransientErrors(Supplier<T> call) {
        for (int attempt = 1; ; attempt++) {
            try {
                return call.get();
            } catch (RestClientException e) {
                if (attempt == ATTEMPTS || !isTransient(e)) throw e;
                try {
                    Thread.sleep(DELAY_MILLIS * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static boolean isTransient(RestClientException e) {
        if (e instanceof ResourceAccessException) return true;
        if (e instanceof RestClientResponseException response) {
            int status = response.getStatusCode().value();
            return status == 408 || status == 429 || status >= 500;
        }
        return false;
    }
}
