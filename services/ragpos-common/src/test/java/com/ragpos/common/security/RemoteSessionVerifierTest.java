package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises the real HTTP contract against a stub of authentication-service /internal/auth/verify-session. */
class RemoteSessionVerifierTest {

    private HttpServer server;
    private final AtomicReference<String> receivedSecret = new AtomicReference<>();
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startAuthStub(int status, String responseBody) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(RemoteSessionVerifier.VERIFY_SESSION_PATH, exchange -> {
            receivedSecret.set(exchange.getRequestHeaders().getFirst(RemoteSessionVerifier.AUTH_INTERNAL_SECRET_HEADER));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static SecurityProperties properties(String baseUrl) {
        SecurityProperties props = new SecurityProperties();
        props.setAuthBaseUrl(baseUrl);
        props.setInternalSecret("shared-internal-secret");
        props.setSessionCheckTimeoutMs(1000);
        return props;
    }

    private static JwtVerifier.VerifiedToken token(UUID sessionId, UUID userId, UUID tenantId) {
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(userId, tenantId, "OWNER", List.of(), sessionId, false, null);
        return new JwtVerifier.VerifiedToken(principal, 4L, 9L);
    }

    @Test
    void validSessionPassesAndSendsAuthServiceContract() throws IOException {
        String url = startAuthStub(200, "{\"valid\":true,\"reason\":null,\"permissions\":[\"x\"],\"mustChangePassword\":false}");
        UUID sessionId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();

        assertThatCode(() -> new RemoteSessionVerifier(properties(url)).verify(token(sessionId, userId, tenantId)))
                .doesNotThrowAnyException();

        assertThat(receivedSecret.get()).isEqualTo("shared-internal-secret");
        assertThat(receivedBody.get())
                .contains("\"sessionId\":\"" + sessionId + "\"")
                .contains("\"userId\":\"" + userId + "\"")
                .contains("\"tenantId\":\"" + tenantId + "\"")
                .contains("\"userAuthVersion\":4")
                .contains("\"tenantAuthVersion\":9");
    }

    @Test
    void dedicatedAuthSecretOverridesSharedSecret() throws IOException {
        String url = startAuthStub(200, "{\"valid\":true}");
        SecurityProperties props = properties(url);
        props.setAuthInternalSecret("auth-only-secret");

        new RemoteSessionVerifier(props).verify(token(UUID.randomUUID(), UUID.randomUUID(), null));

        assertThat(receivedSecret.get()).isEqualTo("auth-only-secret");
    }

    @Test
    void invalidSessionIs401() throws IOException {
        String url = startAuthStub(200, "{\"valid\":false,\"reason\":\"SESSION_REVOKED\"}");

        assertThatThrownBy(() -> new RemoteSessionVerifier(properties(url)).verify(token(UUID.randomUUID(), UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(401));
    }

    @Test
    void non2xxIs401() throws IOException {
        String url = startAuthStub(401, "{\"errorCode\":\"INVALID_INTERNAL_SECRET\"}");

        assertThatThrownBy(() -> new RemoteSessionVerifier(properties(url)).verify(token(UUID.randomUUID(), UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(401));
    }

    @Test
    void unreachableAuthIs401() throws IOException {
        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> new RemoteSessionVerifier(properties("http://127.0.0.1:" + freePort))
                .verify(token(UUID.randomUUID(), UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(401));
    }

    @Test
    void missingBaseUrlOrSecretFailsAtStartup() {
        assertThatThrownBy(() -> new RemoteSessionVerifier(properties(null))).isInstanceOf(IllegalStateException.class);

        SecurityProperties noSecret = properties("http://127.0.0.1:1");
        noSecret.setInternalSecret("");
        assertThatThrownBy(() -> new RemoteSessionVerifier(noSecret)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void mustChangePasswordTrueIs403() throws IOException {
        String url = startAuthStub(200, "{\"valid\":true,\"mustChangePassword\":true,\"mustSetupPin\":false}");

        assertThatThrownBy(() -> new RemoteSessionVerifier(properties(url)).verify(token(UUID.randomUUID(), UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(DomainException.class, ex -> {
                    assertThat(ex.getStatus().value()).isEqualTo(403);
                    assertThat(ex.getErrorCode()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
                });
    }

    @Test
    void mustSetupPinTrueIs403() throws IOException {
        String url = startAuthStub(200, "{\"valid\":true,\"mustChangePassword\":false,\"mustSetupPin\":true}");

        assertThatThrownBy(() -> new RemoteSessionVerifier(properties(url)).verify(token(UUID.randomUUID(), UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(DomainException.class, ex -> {
                    assertThat(ex.getStatus().value()).isEqualTo(403);
                    assertThat(ex.getErrorCode()).isEqualTo("PIN_SETUP_REQUIRED");
                });
    }
}
