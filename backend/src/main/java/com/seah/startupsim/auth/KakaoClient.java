package com.seah.startupsim.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

/** 카카오 액세스 토큰은 회원번호 조회에만 쓰고 보관하지 않는다. */
@Component
public class KakaoClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(5); // 임의 지정
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final ObjectMapper json;
    private final String key;
    private final String secret;
    private final String redirect;

    private final URI tokenEndpoint;
    private final URI memberEndpoint;

    @Autowired
    public KakaoClient(ObjectMapper json, @Value("${KAKAO_REST_API_KEY:}") String key,
            @Value("${KAKAO_CLIENT_SECRET:}") String secret,
            @Value("${KAKAO_REDIRECT_URI:}") String redirect) {
        this(json, key, secret, redirect, URI.create("https://kauth.kakao.com/oauth/token"),
                URI.create("https://kapi.kakao.com/v2/user/me"));
    }

    KakaoClient(ObjectMapper json, String key, String secret, String redirect, URI tokenEndpoint, URI memberEndpoint) {
        this.tokenEndpoint = tokenEndpoint;
        this.memberEndpoint = memberEndpoint;
        this.json = json;
        this.key = key;
        this.secret = secret;
        this.redirect = redirect;
    }

    public boolean enabled() {
        return !key.isBlank() && !redirect.isBlank();
    }

    public String authorizeUrl(String state, String nonce) {
        var builder = UriComponentsBuilder.fromUriString("https://kauth.kakao.com/oauth/authorize")
                .queryParam("response_type", "code").queryParam("client_id", "{key}")
                .queryParam("redirect_uri", "{redirect}").queryParam("state", "{state}");
        if (nonce != null) {
            return builder.queryParam("prompt", "login").queryParam("nonce", "{nonce}")
                    .encode().buildAndExpand(key, redirect, state, nonce).toUriString();
        }
        return builder.encode().buildAndExpand(key, redirect, state).toUriString();
    }

    public String memberId(String code) {
        return exchange(code).memberId();
    }

    public record Exchange(String memberId, String idToken) {
        @Override
        public String toString() {
            return "KakaoClient.Exchange"; // 인증 응답의 원문을 진단 메시지에 노출하지 않는다.
        }
    }

    public Exchange exchange(String code) {
        String form = "grant_type=authorization_code&client_id=" + encode(key)
                + "&redirect_uri=" + encode(redirect) + "&code=" + encode(code);
        if (!secret.isBlank()) form += "&client_secret=" + encode(secret);
        try {
            var exchange = send(HttpRequest.newBuilder(tokenEndpoint).timeout(TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build());
            var tokens = json.readTree(exchange);
            String access = tokens.path("access_token").asText("");
            if (access.isBlank()) throw unavailable();
            var profile = send(HttpRequest.newBuilder(memberEndpoint).timeout(TIMEOUT)
                    .header("Authorization", "Bearer " + access).GET().build());
            var id = json.readTree(profile).path("id");
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) throw unavailable();
            var idToken = tokens.path("id_token");
            return new Exchange(Long.toString(id.asLong()), idToken.isMissingNode() || idToken.isNull()
                    ? null : idToken.asText(""));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (java.io.IOException | RuntimeException exception) {
            // 응답 본문, 인가 코드, 토큰과 원래 예외를 밖에 전달하지 않는다.
            throw unavailable();
        }
    }

    private String send(HttpRequest request) throws java.io.IOException, InterruptedException {
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw unavailable();
        return response.body();
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private AuthException unavailable() {
        return new AuthException(502, "KAKAO_UNAVAILABLE", "카카오 로그인에 연결하지 못했습니다.");
    }
}
