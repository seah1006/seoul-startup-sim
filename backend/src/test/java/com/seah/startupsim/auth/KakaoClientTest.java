package com.seah.startupsim.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class KakaoClientTest {
    @Test
    void exchangesWithPostThenReadsMemberIdWithBearerGet() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String access = UUID.randomUUID().toString();
        var tokenMethod = new AtomicReference<String>();
        var memberMethod = new AtomicReference<String>();
        var noQueryOrBody = new AtomicBoolean();
        var hasBearer = new AtomicBoolean();
        server.createContext("/oauth/token", request -> {
            tokenMethod.set(request.getRequestMethod());
            request.getRequestBody().readAllBytes();
            respond(request, "{\"access_token\":\"" + access + "\"}");
        });
        server.createContext("/v2/user/me", request -> {
            memberMethod.set(request.getRequestMethod());
            noQueryOrBody.set(request.getRequestURI().getRawQuery() == null && request.getRequestBody().readAllBytes().length == 0);
            hasBearer.set(("Bearer " + access).equals(request.getRequestHeaders().getFirst("Authorization")));
            respond(request, "{\"id\":123456789,\"properties\":{\"nickname\":\"무시\"}}");
        });
        server.start();
        try {
            URI local = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new KakaoClient(new ObjectMapper(), UUID.randomUUID().toString(), "", "https://example.invalid/callback",
                    local.resolve("/oauth/token"), local.resolve("/v2/user/me"));
            assertEquals("123456789", client.memberId(UUID.randomUUID().toString()));
            assertEquals("POST", tokenMethod.get());
            assertEquals("GET", memberMethod.get());
            assertTrue(noQueryOrBody.get());
            assertTrue(hasBearer.get());
            assertTrue(client.authorizeUrl("test-state", true).contains("prompt=login"));
            assertFalse(client.authorizeUrl("test-state", false).contains("prompt="));
        } finally {
            server.stop(0);
        }
    }

    private void respond(HttpExchange exchange, String json) throws IOException {
        try (exchange) {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
