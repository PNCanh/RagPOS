package com.ragpos.order_service.adapter.out.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

/** Minimal HTTP stub: one canned response, records every request. */
public final class StubServer implements AutoCloseable {

    public record Call(String method, String uri, com.sun.net.httpserver.Headers headers, String body) {
    }

    public final AtomicInteger status = new AtomicInteger(200);
    public final AtomicReference<String> reply = new AtomicReference<>("{}");
    public record Reply(int status, String body) {
    }

    /** Optional per-request routing; falls back to the canned status/reply when null. */
    public volatile java.util.function.Function<Call, Reply> router;
    public final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    private final HttpServer server;

    public StubServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                Call call = new Call(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                calls.add(call);
                Reply routed = router == null ? null : router.apply(call);
                byte[] response = (routed == null ? reply.get() : routed.body()).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(routed == null ? status.get() : routed.status(), response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Call last() {
        return calls.getLast();
    }

    public void respond(int httpStatus, String json) {
        status.set(httpStatus);
        reply.set(json);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
