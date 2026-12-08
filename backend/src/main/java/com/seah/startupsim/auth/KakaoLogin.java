package com.seah.startupsim.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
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
    private static final Duration DELETION_TTL = Duration.ofMinutes(5); // 임의 지정
    private static final int MAX_PENDING = 4096; // 임의 지정
    private final Map<String, Pending> states = new HashMap<>();
    private final Map<String, DeletionProof> deletionProofs = new HashMap<>();
    private final KakaoClient client;
    private final AuthService auth;
    private final KakaoReauthVerifier verifier;
    private final Clock clock;

    public KakaoLogin(KakaoClient client, AuthService auth, KakaoReauthVerifier verifier, Clock clock) {
        this.client = client;
        this.auth = auth;
        this.verifier = verifier;
        this.clock = clock;
    }

    private record Pending(String mode, Long userId, String session, Instant expires,
            String kakaoId, String codeHash, Instant issuedAt, String nonce) {}

    private record DeletionProof(long userId, String session, String kakaoId, Instant expires) {}

    public record CallbackResult(String token, AuthService.UserMe user,
            @JsonInclude(JsonInclude.Include.NON_NULL) String deletionToken) {}

    public String authorize(String mode, String currentPassword, AuthenticatedUser user) {
        enabled();
        boolean link = "link".equals(mode);
        boolean reauth = "reauth".equals(mode);
        if (!link && !reauth && !"login".equals(mode)) throw invalid();
        if ((link || reauth) && (user == null || !"MEMBER".equals(user.role()))) {
            throw new AuthException(403, "MEMBER_REQUIRED", "회원 인증이 필요합니다.");
        }
        if (link) auth.confirmLinkPassword(user, currentPassword);
        if (reauth) auth.requireKakaoWithdrawal(user, null);
        String state = UUID.randomUUID().toString();
        Instant issuedAt = clock.instant();
        String nonce = reauth ? UUID.randomUUID().toString() : null; // URL에 안전한 UUID v4 형식, 임의 지정
        put(state, new Pending(mode, user == null ? null : user.userId(), user == null ? null : user.tokenHash(),
                issuedAt.plus(STATE_TTL), null, null, issuedAt, nonce));
        return client.authorizeUrl(state, nonce);
    }

    public CallbackResult callback(String code, String state, Boolean agreed, AuthenticatedUser user) {
        enabled();
        if (code == null || code.isBlank() || code.length() > 2048 || state == null || state.length() != 36) {
            throw invalid();
        }
        String codeHash = AuthService.hash(code);
        Pending pending = take(state, user, codeHash);
        if ("reauth".equals(pending.mode())) {
            var exchange = client.exchange(code);
            verifier.verify(exchange, pending.nonce(), pending.issuedAt(), clock.instant());
            auth.requireKakaoWithdrawal(user, exchange.memberId());
            return new CallbackResult(null, auth.me(user.userId()), issueDeletion(user, exchange.memberId()));
        }
        String kakaoId = pending.kakaoId() == null ? client.memberId(code) : pending.kakaoId();
        try {
            var result = auth.kakao(kakaoId, "link".equals(pending.mode()), user, Boolean.TRUE.equals(agreed));
            return new CallbackResult(result.token(), result.user(), null);
        } catch (AuthException exception) {
            if (pending.kakaoId() == null && "TERMS_REQUIRED".equals(exception.code)) {
                put(state, new Pending("login", pending.userId(), pending.session(),
                        clock.instant().plus(CONSENT_TTL), kakaoId, codeHash, pending.issuedAt(), null));
            }
            throw exception;
        }
    }

    @Scheduled(fixedDelay = 60_000) // 임의 지정
    synchronized void purgeExpired() {
        Instant now = clock.instant();
        states.values().removeIf(pending -> !pending.expires().isAfter(now));
        deletionProofs.values().removeIf(proof -> !proof.expires().isAfter(now));
    }

    private synchronized void put(String state, Pending value) {
        purgeExpired();
        ensureCapacity();
        states.put(state, value);
    }

    private void ensureCapacity() {
        if (states.size() + deletionProofs.size() >= MAX_PENDING) {
            throw new AuthException(503, "KAKAO_UNAVAILABLE", "카카오 로그인을 잠시 후 다시 시도해 주세요.");
        }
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

    public void delete(AuthenticatedUser user, String password, String deletionToken) {
        auth.delete(user, password, deletionToken == null ? null : consumeDeletion(user, deletionToken));
    }

    private synchronized String issueDeletion(AuthenticatedUser user, String kakaoId) {
        purgeExpired();
        deletionProofs.values().removeIf(proof -> proof.session().equals(user.tokenHash()));
        ensureCapacity();
        String token = UUID.randomUUID().toString();
        deletionProofs.put(AuthService.hash(token), new DeletionProof(user.userId(), user.tokenHash(), kakaoId,
                clock.instant().plus(DELETION_TTL)));
        return token;
    }

    private synchronized String consumeDeletion(AuthenticatedUser user, String token) {
        if (token.length() != 36) throw AuthService.deletionProofRequired();
        String hash = AuthService.hash(token);
        var proof = deletionProofs.get(hash);
        if (proof == null || !proof.expires().isAfter(clock.instant()) || proof.userId() != user.userId()
                || !proof.session().equals(user.tokenHash())) throw AuthService.deletionProofRequired();
        deletionProofs.remove(hash);
        return proof.kakaoId();
    }

    private void enabled() {
        if (!client.enabled()) throw new AuthException(503, "KAKAO_DISABLED", "카카오 로그인 설정을 준비 중입니다.");
    }

    private AuthException invalid() {
        return new AuthException(400, "INVALID_KAKAO_STATE", "카카오 로그인을 처음부터 다시 시작해 주세요.");
    }
}
