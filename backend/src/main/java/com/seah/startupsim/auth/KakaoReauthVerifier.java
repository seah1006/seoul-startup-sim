package com.seah.startupsim.auth;

import java.time.Instant;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 서버가 카카오 토큰 엔드포인트에서 직접 받은 ID 토큰만 검증한다. */
@Component
final class KakaoReauthVerifier {
    private static final Logger LOG = LoggerFactory.getLogger(KakaoReauthVerifier.class);
    private static final String ISSUER = "https://kauth.kakao.com";
    private static final long CLOCK_SKEW_SECONDS = 30; // 초 단위 허용 오차, 임의 지정
    private final ObjectMapper json;
    private final String key;

    KakaoReauthVerifier(ObjectMapper json, @Value("${KAKAO_REST_API_KEY:}") String key) {
        this.json = json;
        this.key = key;
    }

    void verify(KakaoClient.Exchange exchange, String nonce, Instant issuedAt, Instant now) {
        if (exchange.idToken() == null) {
            LOG.warn("카카오 탈퇴 재인증 응답에 ID 토큰이 없습니다. 카카오 콘솔의 OpenID Connect 설정을 확인해 주세요.");
            throw unverified();
        }
        if (!matches(exchange, nonce, issuedAt, now)) throw unverified();
    }

    private boolean matches(KakaoClient.Exchange exchange, String nonce, Instant issuedAt, Instant now) {
        try {
            // OpenID Connect Core 1.0 §3.1.3.7 6번: 토큰 엔드포인트에서 직접 받은 경우
            // TLS 서버 검증으로 발급자를 확인할 수 있다. 여기서는 JWKS 서명 검증을 하지 않는다.
            String[] parts = exchange.idToken().split("\\.", -1);
            if (parts.length != 3 || parts[2].isEmpty() || !textEquals(decode(parts[0]).path("alg"), "RS256")) {
                return false;
            }
            JsonNode claims = decode(parts[1]);
            JsonNode expiration = claims.path("exp");
            JsonNode authTime = claims.path("auth_time");
            return textEquals(claims.path("iss"), ISSUER)
                    && audienceMatches(claims.path("aud"))
                    && epochSeconds(expiration) && expiration.asLong() > now.getEpochSecond()
                    && textEquals(claims.path("nonce"), nonce)
                    && textEquals(claims.path("sub"), exchange.memberId())
                    && epochSeconds(authTime)
                    && authTime.asLong() >= issuedAt.getEpochSecond() - CLOCK_SKEW_SECONDS
                    && authTime.asLong() <= now.getEpochSecond() + CLOCK_SKEW_SECONDS;
        } catch (RuntimeException malformed) {
            // 파싱 예외는 토큰 원문을 포함할 수 있으므로 전달하거나 기록하지 않는다.
            return false;
        }
    }

    private JsonNode decode(String part) {
        return json.readTree(Base64.getUrlDecoder().decode(part));
    }

    private boolean audienceMatches(JsonNode audience) {
        if (!audience.isArray()) return textEquals(audience, key);
        boolean found = false;
        for (JsonNode value : audience) {
            if (!value.isTextual()) return false;
            found |= textEquals(value, key);
        }
        return found;
    }

    private static boolean textEquals(JsonNode value, String expected) {
        return expected != null && value.isTextual() && expected.equals(value.asText());
    }

    private static boolean epochSeconds(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong();
    }

    private static AuthException unverified() {
        return new AuthException(400, "KAKAO_REAUTH_UNVERIFIED",
                "카카오 재인증을 확인하지 못했습니다. 카카오톡 앱 안 브라우저가 아닌 일반 브라우저에서 다시 시도해 주세요.");
    }
}
