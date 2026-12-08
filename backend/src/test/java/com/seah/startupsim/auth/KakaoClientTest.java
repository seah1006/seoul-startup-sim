package com.seah.startupsim.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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
            assertTrue(client.authorizeUrl("test-state", UUID.randomUUID().toString()).contains("prompt=login"));
            String loginUrl = client.authorizeUrl("test-state", null);
            assertFalse(loginUrl.contains("prompt="));
            assertFalse(loginUrl.contains("nonce="));
        } finally {
            server.stop(0);
        }
    }

    enum ReauthCase {
        SUCCESS, ARRAY_AUDIENCE, START_SECOND_ALLOWED, LATEST_ALLOWED,
        MISSING, NULL_TOKEN, NON_STRING, NONCE_MISMATCH, OLD_AUTH_TIME, FUTURE_AUTH_TIME, MISSING_AUTH_TIME,
        ISSUER_MISMATCH, AUDIENCE_MISMATCH, WRONG_AUDIENCE_ARRAY, SUBJECT_MISMATCH, EXPIRED, WRONG_ALG, MALFORMED,
        PROVIDER_ERROR
    }

    @ParameterizedTest
    @EnumSource(ReauthCase.class)
    void reauthUsesOnlyFreshIdTokenFromTokenEndpoint(ReauthCase scenario) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new AtomicReference<String>();
        server.createContext("/oauth/token", request -> {
            if (scenario == ReauthCase.PROVIDER_ERROR) {
                try (request) {
                    request.sendResponseHeaders(503, -1);
                }
            } else respond(request, body.get());
        });
        server.createContext("/v2/user/me", request -> respond(request, "{\"id\":123456789}"));
        server.start();
        try {
            URI local = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var json = new ObjectMapper();
            String audience = UUID.randomUUID().toString();
            var client = new KakaoClient(json, audience, "", "https://example.invalid/callback",
                    local.resolve("/oauth/token"), local.resolve("/v2/user/me"));
            var now = Instant.parse("2026-12-08T00:00:00.500Z");
            var clock = Clock.fixed(now, ZoneOffset.UTC);
            var auth = mock(AuthService.class);
            var login = new KakaoLogin(client, auth, new KakaoReauthVerifier(json, audience), clock);
            var user = new AuthenticatedUser(1L, "MEMBER", UUID.randomUUID().toString());
            URI url = URI.create(login.authorize("reauth", null, user));
            var params = UriComponentsBuilder.fromUriString(url.toString()).build().getQueryParams();
            assertEquals("login", params.getFirst("prompt"));
            String nonce = params.getFirst("nonce");
            assertTrue(nonce != null && nonce.matches("[A-Za-z0-9_-]+"));
            String state = params.getFirst("state");
            assertNotNull(state);
            var secondParams = UriComponentsBuilder.fromUriString(login.authorize("reauth", null, user))
                    .build().getQueryParams();
            assertNotEquals(nonce, secondParams.getFirst("nonce"));
            String memberId = "123456789";
            var claims = json.createObjectNode();
            claims.put("iss", "https://kauth.kakao.com");
            claims.put("aud", audience);
            claims.put("sub", memberId);
            claims.put("nonce", nonce);
            claims.put("auth_time", now.getEpochSecond());
            claims.put("exp", now.plusSeconds(60).getEpochSecond());
            switch (scenario) {
                case ARRAY_AUDIENCE -> claims.putArray("aud").add(audience);
                case START_SECOND_ALLOWED -> claims.put("auth_time", now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).getEpochSecond());
                case LATEST_ALLOWED -> claims.put("auth_time", now.plusSeconds(30).getEpochSecond());
                case NONCE_MISMATCH -> claims.put("nonce", secondParams.getFirst("nonce"));
                case OLD_AUTH_TIME -> claims.put("auth_time", now.minusSeconds(1).getEpochSecond());
                case FUTURE_AUTH_TIME -> claims.put("auth_time", now.plusSeconds(31).getEpochSecond());
                case MISSING_AUTH_TIME -> claims.remove("auth_time");
                case ISSUER_MISMATCH -> claims.put("iss", "https://example.invalid");
                case AUDIENCE_MISMATCH -> claims.put("aud", "다른 앱");
                case WRONG_AUDIENCE_ARRAY -> claims.putArray("aud").add("다른 앱");
                case SUBJECT_MISMATCH -> claims.put("sub", "987654321");
                case EXPIRED -> claims.put("exp", now.getEpochSecond());
                default -> { }
            }
            var encoder = Base64.getUrlEncoder().withoutPadding();
            String header = encoder.encodeToString(json.writeValueAsBytes(
                    Map.of("alg", scenario == ReauthCase.WRONG_ALG ? "none" : "RS256")));
            String payload = scenario == ReauthCase.MALFORMED ? "!" : encoder.encodeToString(json.writeValueAsBytes(claims));
            var tokens = json.createObjectNode().put("access_token", UUID.randomUUID().toString());
            if (scenario == ReauthCase.NULL_TOKEN) tokens.putNull("id_token");
            else if (scenario == ReauthCase.NON_STRING) tokens.put("id_token", 123);
            else if (scenario != ReauthCase.MISSING) tokens.put("id_token", header + "." + payload + ".AA");
            body.set(json.writeValueAsString(tokens));
            String code = UUID.randomUUID().toString();
            if (List.of(ReauthCase.SUCCESS, ReauthCase.ARRAY_AUDIENCE, ReauthCase.START_SECOND_ALLOWED,
                    ReauthCase.LATEST_ALLOWED).contains(scenario)) {
                assertNotNull(login.callback(code, state, false, user).deletionToken());
                verify(auth).requireKakaoWithdrawal(user, memberId);
            } else {
                var failure = assertThrows(AuthException.class, () -> login.callback(code, state, false, user));
                assertEquals(scenario == ReauthCase.PROVIDER_ERROR ? 502 : 400, failure.status);
                assertEquals(scenario == ReauthCase.PROVIDER_ERROR ? "KAKAO_UNAVAILABLE" : "KAKAO_REAUTH_UNVERIFIED", failure.code);
                assertNull(failure.getCause());
                verify(auth, never()).requireKakaoWithdrawal(user, memberId);
                verify(auth, never()).me(user.userId());
            }
            assertEquals("INVALID_KAKAO_STATE",
                    assertThrows(AuthException.class, () -> login.callback(code, state, false, user)).code);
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
