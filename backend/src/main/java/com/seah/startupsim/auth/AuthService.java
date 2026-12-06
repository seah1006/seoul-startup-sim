package com.seah.startupsim.auth;

import com.seah.startupsim.game.GameResponses.Guest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 가입 전환과 세션 폐기를 사용자 단위 트랜잭션으로 묶는다. */
@Service
public class AuthService {
    static final String TERMS_VERSION = "2026-12-06"; // 임의 지정
    private static final java.security.SecureRandom GUEST_SUFFIX = new java.security.SecureRandom();
    private final AuthRepository repository;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final String dummyHash;

    public AuthService(AuthRepository repository, PasswordEncoder encoder, Clock clock) {
        this.repository = repository;
        this.encoder = encoder;
        this.clock = clock;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    public record UserMe(long userId, String loginId, String nickname, String role, Instant createdAt,
            boolean kakaoLinked, boolean hasPassword) {
    }

    public record LoginResult(String token, UserMe user) {
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    private AuthRepository.Account account(long id, boolean lock) {
        return repository.findById(id, lock)
                .stream().findFirst().orElseThrow(AuthException::unauthorized);
    }

    public UserMe me(long id) {
        var user = account(id, false);
        return new UserMe(user.id(), user.loginId(), user.nickname(), user.role(), user.createdAt(),
                user.kakaoId() != null, user.passwordHash() != null);
    }

    public void requireMember(long id) {
        if (!account(id, false).role().equals("MEMBER")) {
            throw new AuthException(403, "MEMBER_REQUIRED", "회원 인증이 필요합니다.");
        }
    }

    @Transactional
    public Guest createGuest() {
        var guest = newGuest();
        return new Guest(issue(guest.id(), "GUEST"), guest.id(), guest.nickname());
    }

    private record NewGuest(long id, String nickname) {}

    private NewGuest newGuest() {
        // 공유 페이지·랭킹에 그대로 보이므로 짧게(손님-6자리). 겹치면 몇 번 다시 뽑고, 끝내 겹치면 UUID로 물러난다.
        for (int attempt = 0; attempt < 5; attempt++) {
            String nickname = "손님-" + HexFormat.of().toHexDigits(GUEST_SUFFIX.nextInt(0x1000000)).substring(2);
            var id = repository.createGuestIfNicknameFree(nickname);
            if (id.isPresent()) {
                return new NewGuest(id.get(), nickname);
            }
        }
        String nickname = "손님-" + UUID.randomUUID();
        long id = repository.createGuest(nickname);
        return new NewGuest(id, nickname);
    }

    private String issue(long userId, String kind) {
        String token = UUID.randomUUID().toString() + UUID.randomUUID();
        repository.createSession(userId, hash(token), kind, now(), Timestamp.from(clock.instant().plus(Duration.ofDays(kind.equals("MEMBER") ? 14 : 30))));
        return token;
    }

    @Transactional
    public AuthenticatedUser authenticate(String token) {
        if (token == null || token.isBlank()) {
            throw AuthException.unauthorized();
        }
        String tokenHash = hash(token);
        var users = repository.authenticate(tokenHash, now(), Timestamp.from(clock.instant().plus(Duration.ofDays(14))));
        return users.stream().findFirst().orElseThrow(AuthException::unauthorized);
    }

    @Transactional
    public LoginResult signup(String loginId, String password, String nickname, AuthenticatedUser guest, Boolean agreeTerms) {
        if (!Boolean.TRUE.equals(agreeTerms)) {
            throw new AuthException(400, "TERMS_REQUIRED", "약관과 개인정보처리방침에 동의해 주세요.");
        }
        validate(loginId, password, nickname);
        try {
            long id;
            if (guest != null) {
                if (!account(guest.userId(), true).role().equals("GUEST")) {
                    throw new AuthException(409, "ALREADY_MEMBER", "이미 가입한 회원입니다.");
                }
                id = guest.userId();
                repository.convert(id, loginId, encoder.encode(password), nickname, now());
                revokeAll(id, null);
            } else {
                id = repository.createMember(loginId, encoder.encode(password), nickname);
            }
            repository.agree(id, now(), TERMS_VERSION);
            return new LoginResult(issue(id, "MEMBER"), me(id));
        } catch (DuplicateKeyException exception) {
            throw duplicate(exception);
        }
    }

    @Transactional
    public LoginResult kakao(String kakaoId, boolean link, AuthenticatedUser requester, boolean agreed) {
        try {
            if (link) {
                if (requester == null) throw AuthException.unauthorized();
                var member = account(requester.userId(), true);
                if (!member.role().equals("MEMBER")) throw AuthException.unauthorized();
                if (kakaoId.equals(member.kakaoId())) return new LoginResult(null, me(member.id()));
                if (member.kakaoId() != null) throw kakaoConflict();
                repository.setKakao(member.id(), kakaoId, now());
                return new LoginResult(null, me(member.id()));
            }
            var existing = repository.findByKakaoForUpdate(kakaoId).stream().findFirst();
            if (existing.isPresent()) {
                var member = existing.get();
                if (member.lockedUntil() != null && member.lockedUntil().isAfter(clock.instant())) {
                    throw new AuthException(423, "ACCOUNT_LOCKED", "잠시 후 다시 시도해 주세요.");
                }
                return new LoginResult(issue(member.id(), "MEMBER"), me(member.id()));
            }
            if (requester != null && !account(requester.userId(), true).role().equals("GUEST")) {
                throw new AuthException(409, "ALREADY_MEMBER", "내 계정에서 카카오를 연결해 주세요.");
            }
            if (!agreed) throw new AuthException(409, "TERMS_REQUIRED", "약관과 개인정보처리방침에 동의해 주세요.");
            long id;
            if (requester == null) {
                id = newGuest().id();
            } else {
                id = requester.userId();
                revokeAll(id, null);
            }
            repository.setKakao(id, kakaoId, now());
            repository.promoteGuest(id, now());
            repository.agree(id, now(), TERMS_VERSION);
            return new LoginResult(issue(id, "MEMBER"), me(id));
        } catch (DuplicateKeyException exception) {
            throw kakaoConflict();
        }
    }

    @Transactional
    public void unlinkKakao(AuthenticatedUser user) {
        requireMember(user.userId());
        var member = account(user.userId(), true);
        if (member.passwordHash() == null) {
            throw new AuthException(400, "PASSWORD_REQUIRED", "다른 로그인 수단이 없어 카카오 연결을 해제할 수 없습니다.");
        }
        repository.setKakao(member.id(), null, now());
        revokeAll(member.id(), user.tokenHash());
    }

    private AuthException kakaoConflict() {
        return new AuthException(409, "KAKAO_ALREADY_LINKED", "이미 연결된 카카오 계정이 있습니다.");
    }

    private AuthException duplicate(DuplicateKeyException exception) {
        boolean login = exception.getMessage() != null && exception.getMessage().contains("login_id");
        return new AuthException(409, login ? "LOGIN_ID_TAKEN" : "NICKNAME_TAKEN",
                login ? "이미 사용 중인 아이디입니다." : "이미 사용 중인 닉네임입니다.");
    }

    private void validate(String login, String password, String nickname) {
        if (login == null || !login.matches("[a-z0-9_]{4,20}")) {
            throw invalid();
        }
        password(password);
        nickname(nickname);
    }

    private boolean matches(String value, String encoded) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw invalid();
        }
        return encoder.matches(value == null ? "" : value, encoded);
    }

    private void password(String value) {
        if (value == null || value.length() < 8 || value.length() > 64
                || value.getBytes(StandardCharsets.UTF_8).length > 72
                || !value.matches("(?s).*[a-zA-Z].*") || !value.matches("(?s).*[0-9].*")) {
            throw invalid();
        }
    }

    private void nickname(String value) {
        if (value == null || value.isBlank() || value.length() < 2 || value.length() > 12) {
            throw invalid();
        }
    }

    private AuthException invalid() {
        return new AuthException(400, "VALIDATION_FAILED", "요청 값을 확인해 주세요.");
    }

    // 실패 카운트를 오류 응답 이후에도 보존한다.
    @Transactional(noRollbackFor = AuthException.class)
    public LoginResult login(String loginId, String password) {
        var found = repository.findByLoginForUpdate(loginId);
        var user = found.isEmpty() ? null : found.getFirst();
        verifyPassword(user, password);
        return new LoginResult(issue(user.id(), "MEMBER"), me(user.id()));
    }

    @Transactional(noRollbackFor = AuthException.class)
    public void confirmLinkPassword(AuthenticatedUser requester, String password) {
        var member = account(requester.userId(), true);
        if (member.passwordHash() == null) throw new AuthException(400, "PASSWORD_REQUIRED", "확인할 비밀번호가 없습니다.");
        verifyPassword(member, password);
    }

    public void requireKakaoWithdrawal(AuthenticatedUser requester, String kakaoId) {
        var member = account(requester.userId(), false);
        if (member.passwordHash() != null || member.kakaoId() == null) throw deletionProofRequired();
        if (kakaoId != null && !kakaoId.equals(member.kakaoId())) {
            throw new AuthException(403, "KAKAO_ACCOUNT_MISMATCH", "가입할 때 사용한 카카오 계정으로 인증해 주세요.");
        }
    }

    static AuthException deletionProofRequired() {
        return new AuthException(400, "KAKAO_REAUTH_REQUIRED", "카카오로 다시 인증해 주세요.");
    }

    private void verifyPassword(AuthRepository.Account user, String password) {
        boolean matches = matches(password,
                user == null || user.passwordHash() == null ? dummyHash : user.passwordHash());
        if (user == null || user.deletedAt() != null) {
            throw AuthException.credentials();
        }
        if (user.lockedUntil() != null && user.lockedUntil().isAfter(clock.instant())) {
            repository.countLockedAttempt(user.id());
            throw new AuthException(423, "ACCOUNT_LOCKED", "잠시 후 다시 시도해 주세요.");
        }
        if (!matches) {
            Integer count = repository.failLogin(user.id(), Timestamp.from(clock.instant().minus(Duration.ofMinutes(15))), now());
            if (count >= 5) {
                repository.lock(user.id(), Timestamp.from(clock.instant().plus(Duration.ofMinutes(15))));
                throw new AuthException(423, "ACCOUNT_LOCKED", "잠시 후 다시 시도해 주세요.");
            }
            throw AuthException.credentials();
        }
        repository.clearFailures(user.id());
    }

    @Transactional
    public void logout(AuthenticatedUser user) {
        repository.revoke(user.tokenHash(), now());
    }

    @Transactional
    public UserMe rename(AuthenticatedUser user, String nickname) {
        requireMember(user.userId());
        nickname(nickname);
        try {
            repository.rename(user.userId(), nickname, now());
        } catch (DuplicateKeyException exception) {
            throw duplicate(exception);
        }
        return me(user.userId());
    }

    @Transactional
    public void changePassword(AuthenticatedUser user, String current, String replacement) {
        requireMember(user.userId());
        var account = account(user.userId(), true);
        if (account.passwordHash() == null) {
            throw new AuthException(400, "PASSWORD_REQUIRED", "변경할 비밀번호가 없습니다.");
        }
        if (current == null || !matches(current, account.passwordHash())) {
            throw AuthException.credentials();
        }
        password(replacement);
        repository.changePassword(user.userId(), encoder.encode(replacement), now());
        revokeAll(user.userId(), user.tokenHash());
    }

    @Transactional
    public void delete(AuthenticatedUser user, String password, String verifiedKakaoId) {
        requireMember(user.userId());
        var account = account(user.userId(), true);
        if (account.passwordHash() == null) {
            if (verifiedKakaoId == null || !verifiedKakaoId.equals(account.kakaoId())) throw deletionProofRequired();
        } else if (password == null || !matches(password, account.passwordHash())) {
            throw AuthException.credentials();
        }
        repository.delete(user.userId(), now());
        revokeAll(user.userId(), null);
    }

    private void revokeAll(long id, String keep) {
        repository.revokeAll(id, keep, now());
    }
}

