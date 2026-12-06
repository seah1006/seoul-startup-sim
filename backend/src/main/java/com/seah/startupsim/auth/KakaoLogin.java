package com.seah.startupsim.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 단일 인스턴스 OAuth state 저장소. 외부 통신 동안 저장소 잠금을 잡지 않는다. */
@Service
public class KakaoLogin {
    private static final Duration STATE_TTL = Duration.ofMinutes(10); // 임의 지정
    private static final Duration CONSENT_TTL = Duration.ofMinutes(5); // 임의 지정
    private static final int MAX_PENDING = 4096; // 임의 지정
    private final Map<String, Pending> states = new HashMap<>();
    private final KakaoClient client;
    private final AuthService auth;
    private final Clock clock;

    public KakaoLogin(KakaoClient client, AuthService auth, Clock clock) {
        this.client = client;
        this.auth = auth;
        this.clock = clock;
    }

    private record Pending(boolean link, Long userId, String session, Instant expires,
            String kakaoId, String codeHash) {}

    public String authorize(String mode, AuthenticatedUser user) {
        enabled();
        boolean link = "link".equals(mode);
        if (!link && !"login".equals(mode)) throw invalid();
        if (link && (user == null || !"MEMBER".equals(user.role()))) {
            throw new AuthException(403, "MEMBER_REQUIRED", "회원 인증이 필요합니다.");
        }
        String state = UUID.randomUUID().toString();
        put(state, new Pending(link, user == null ? null : user.userId(), user == null ? null : user.tokenHash(),
                clock.instant().plus(STATE_TTL), null, null));
        return client.authorizeUrl(state);
    }

    public AuthService.LoginResult callback(String code, String state, Boolean agreed, AuthenticatedUser user) {
        enabled();
        if (code == null || code.isBlank() || code.length() > 2048 || state == null || state.length() != 36) {
            throw invalid();
        }
        String codeHash = AuthService.hash(code);
        Pending pending = take(state, user, codeHash);
        String kakaoId = pending.kakaoId() == null ? client.memberId(code) : pending.kakaoId();
        try {
            return auth.kakao(kakaoId, pending.link(), user, Boolean.TRUE.equals(agreed));
        } catch (AuthException exception) {
            if (pending.kakaoId() == null && "TERMS_REQUIRED".equals(exception.code)) {
                put(state, new Pending(false, pending.userId(), pending.session(),
                        clock.instant().plus(CONSENT_TTL), kakaoId, codeHash));
            }
            throw exception;
        }
    }

    @Scheduled(fixedDelay = 60_000) // 임의 지정
    synchronized void purgeExpired() {
        Instant now = clock.instant();
        states.values().removeIf(pending -> !pending.expires().isAfter(now));
    }

    private synchronized void put(String state, Pending value) {
        purgeExpired();
        if (states.size() >= MAX_PENDING) {
            throw new AuthException(503, "KAKAO_UNAVAILABLE", "카카오 로그인을 잠시 후 다시 시도해 주세요.");
        }
        states.put(state, value);
    }

    private synchronized Pending take(String state, AuthenticatedUser user, String codeHash) {
        Pending value = states.get(state);
        if (value == null || !value.expires().isAfter(clock.instant())
                || !Objects.equals(value.userId(), user == null ? null : user.userId())
                || !Objects.equals(value.session(), user == null ? null : user.tokenHash())
                || (value.codeHash() != null && !value.codeHash().equals(codeHash))) {
            throw invalid();
        }
        states.remove(state);
        return value;
    }

    private void enabled() {
        if (!client.enabled()) throw new AuthException(503, "KAKAO_DISABLED", "카카오 로그인 설정을 준비 중입니다.");
    }

    private AuthException invalid() {
        return new AuthException(400, "INVALID_KAKAO_STATE", "카카오 로그인을 처음부터 다시 시작해 주세요.");
    }
}
