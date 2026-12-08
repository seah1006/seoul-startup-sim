package com.seah.startupsim;

import com.seah.startupsim.auth.AuthException;
import com.seah.startupsim.auth.AuthService;
import com.seah.startupsim.auth.KakaoClient;
import com.seah.startupsim.common.IpRateLimitFilter;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 실제 보안 체인과 주입 시계로 계정 HTTP 계약과 경계 조건을 검증한다. */
@Testcontainers
@SpringBootTest
class AuthWebIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));

    private static final String TEST_AUDIENCE = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("KAKAO_REST_API_KEY", () -> TEST_AUDIENCE);
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired
    WebApplicationContext context;
    @Autowired
    AuthService service;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;
    @Autowired
    IpRateLimitFilter limiter;
    @MockitoBean
    Clock clock;
    @MockitoBean
    KakaoClient kakao;
    MockMvc mvc;
    final Instant start = Instant.parse("2026-11-18T10:00:00Z");

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(start);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).addFilters(limiter).build();
    }

    String id() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    String secret() {
        return UUID.randomUUID().toString() + "a1";
    }

    MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Map<String, ?> fields) {
        return request.contentType("application/json").content(json.writeValueAsString(fields));
    }

    @Test
    void missingAndInvalidAuthenticationPrecedeBodyValidation() throws Exception {
        for (var request : new MockHttpServletRequestBuilder[] {
                get("/api/auth/me"), patch("/api/auth/me"), put("/api/auth/me/password"),
                delete("/api/auth/me"), post("/api/auth/logout")}) {
            mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void guestNicknameIsShortAndUnique() {
        var names = new java.util.HashSet<String>();
        for (int i = 0; i < 20; i++) {
            var guest = service.createGuest();
            org.junit.jupiter.api.Assertions.assertTrue(guest.nickname().matches("손님-[0-9a-f]{6}"), guest.nickname());
            org.junit.jupiter.api.Assertions.assertTrue(names.add(guest.nickname()));
        }
    }
    @Test
    void fullAccountHttpLifecycleAndHeaderPriority() throws Exception {
        var guest = service.createGuest();
        String login = id();
        String password = secret();
        var response = mvc.perform(body(post("/api/auth/signup"), Map.of("loginId", login,
                        "password", password, "nickname", id(), "agreeTerms", true)).header("X-Guest-Token", guest.guestToken()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.user.userId").value(guest.userId()))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(response).path("token").asText();
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)
                        .header("X-Guest-Token", "invalid")).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MEMBER")).andExpect(jsonPath("$.password").doesNotExist());
        mvc.perform(get("/api/auth/me").header("X-Guest-Token", guest.guestToken())).andExpect(status().isUnauthorized());
        mvc.perform(body(patch("/api/auth/me"), Map.of("nickname", id())).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        String replacement = secret();
        mvc.perform(body(put("/api/auth/me/password"), Map.of("currentPassword", password, "newPassword", replacement))
                .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
        mvc.perform(body(delete("/api/auth/me"), Map.of("password", replacement))
                .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }

    @Test
    void guestCannotModifyMemberProfileAndLongUtf8PasswordIsRejected() throws Exception {
        var guest = service.createGuest();
        mvc.perform(body(patch("/api/auth/me"), Map.of("nickname", id())).header("X-Guest-Token", guest.guestToken()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MEMBER_REQUIRED"));
        mvc.perform(body(post("/api/auth/signup"), Map.of("loginId", id(), "password", "가".repeat(25) + "a1", "nickname", id(), "agreeTerms", true)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void loginLogoutAndUniformFailureMessages() throws Exception {
        String login = id();
        String password = secret();
        service.signup(login, password, id(), null, true);
        String wrong = secret();
        String known = mvc.perform(body(post("/api/auth/login"), Map.of("loginId", login, "password", wrong)))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(body(post("/api/auth/login"), Map.of("loginId", id(), "password", wrong)))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        assertEquals(json.readTree(known).path("message").asText(), json.readTree(unknown).path("message").asText());
        assertFalse(known.contains(wrong));
        mvc.perform(body(post("/api/auth/login"), Map.of("loginId", login, "password", "가".repeat(25) + "a1")))
                .andExpect(status().isBadRequest());
        String result = mvc.perform(body(post("/api/auth/login"), Map.of("loginId", login, "password", password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = json.readTree(result).path("token").asText();
        mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }

    @Test
    void tokenExpiresAndMemberUseExtendsExpiry() {
        var guest = service.createGuest();
        var member = service.signup(id(), secret(), id(), null, true);
        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(13)));
        service.authenticate(member.token());
        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(15)));
        service.authenticate(member.token());
        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(31)));
        assertEquals(401, assertThrows(AuthException.class, () -> service.authenticate(guest.guestToken())).status);
        assertEquals(401, assertThrows(AuthException.class, () -> service.authenticate(member.token())).status);
    }

    @Test
    void concurrentFailuresAreCountedExactlyAndLockExpires() throws Exception {
        String login = id();
        String password = secret();
        var member = service.signup(login, password, id(), null, true);
        try (var executor = Executors.newFixedThreadPool(10)) {
            var calls = new ArrayList<Callable<Integer>>();
            for (int index = 0; index < 10; index++) {
                calls.add(() -> assertThrows(AuthException.class, () -> service.login(login, secret())).status);
            }
            for (var result : executor.invokeAll(calls)) {
                assertTrue(result.get() == 401 || result.get() == 423);
            }
        }
        assertEquals(10, jdbc.queryForObject("SELECT failed_login_count FROM users WHERE id = ?", Integer.class, member.user().userId()));
        assertEquals(423, assertThrows(AuthException.class, () -> service.login(login, password)).status);
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(16)));
        assertEquals(member.user().userId(), service.login(login, password).user().userId());
    }

    @Test
    void authenticationIpLimitReturns429() throws Exception {
        String ip = "198.51.100.73";
        for (int index = 0; index < 20; index++) {
            mvc.perform(body(post("/api/auth/login"), Map.of("loginId", id(), "password", secret()))
                    .with(request -> { request.setRemoteAddr(ip); return request; }))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(body(post("/api/auth/login"), Map.of("loginId", id(), "password", secret()))
                .with(request -> { request.setRemoteAddr(ip); return request; }))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void flywayAppliesIngestBeforeAuth() {
        var versions = jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank", String.class);
        assertTrue(versions.indexOf("7.1") >= 0);
        assertTrue(versions.indexOf("7.1") < versions.indexOf("7.2"));
    }
    String authorize(String mode, String token) throws Exception {
        return authorize(mode, token, null);
    }

    String authorize(String mode, String token, String currentPassword) throws Exception {
        when(kakao.enabled()).thenReturn(true);
        when(kakao.authorizeUrl(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.nullable(String.class)))
                .thenAnswer(call -> "https://example.invalid/authorize?state=" + call.getArgument(0)
                        + (call.getArgument(1) == null ? "" : "&nonce=" + call.getArgument(1)));
        Map<String, ?> payload = currentPassword == null ? Map.of("mode", mode) : Map.of("mode", mode, "currentPassword", currentPassword);
        return authorizeUrl(payload, token).split("&", 2)[0].substring("state=".length());
    }

    private String authorizeUrl(Map<String, ?> payload, String token) throws Exception {
        return URI.create(json.readTree(mvc.perform(kakaoRequest("authorize", payload, token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("url").asText()).getQuery();
    }

    private String authorizeReauth(String session, String code, String memberId) throws Exception {
        String[] params = authorizeUrl(Map.of("mode", "reauth"), session).split("&", 2);
        String nonce = params[1].substring("nonce=".length());
        long now = clock.instant().getEpochSecond();
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString(json.writeValueAsBytes(Map.of("alg", "RS256")));
        String claims = encoder.encodeToString(json.writeValueAsBytes(Map.of("iss", "https://kauth.kakao.com",
                "aud", TEST_AUDIENCE, "nonce", nonce, "sub", memberId, "auth_time", now, "exp", now + 60)));
        when(kakao.exchange(code)).thenReturn(new KakaoClient.Exchange(memberId, header + "." + claims + ".AA"));
        return params[0].substring("state=".length());
    }

    MockHttpServletRequestBuilder kakaoRequest(String endpoint, Map<String, ?> payload, String token) {
        var request = body(post("/api/auth/kakao/" + endpoint), payload)
                .with(value -> { value.setRemoteAddr(UUID.randomUUID().toString()); return value; });
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    MockHttpServletRequestBuilder callback(String state, String code, boolean agree, String token) {
        return kakaoRequest("callback", Map.of("code", code, "state", state, "agreeTerms", agree), token);
    }

    @Test
    void kakaoRequiresConsentConvertsGuestAndDoesNotExchangeTwice() throws Exception {
        var guest = service.createGuest();
        long game = jdbc.queryForObject("""
                INSERT INTO games (user_id, seed, start_quarter, last_quarter, cash, initial_capital, settings)
                VALUES (?, 1, 1, 1, 1000, 1000, '{}'::jsonb) RETURNING id
                """, Long.class, guest.userId());
        String state = authorize("login", guest.guestToken());
        String code = id();
        when(kakao.memberId(code)).thenReturn("500001");
        mvc.perform(callback(state, code, false, guest.guestToken())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
        mvc.perform(callback(state, id(), true, guest.guestToken())).andExpect(status().isBadRequest());
        mvc.perform(callback(state, code, true, guest.guestToken())).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.userId").value(guest.userId()))
                .andExpect(jsonPath("$.user.nickname").value(guest.nickname()))
                .andExpect(jsonPath("$.user.kakaoLinked").value(true))
                .andExpect(jsonPath("$.user.hasPassword").value(false));
        org.mockito.Mockito.verify(kakao).memberId(code);
        assertEquals(guest.userId(), jdbc.queryForObject("SELECT user_id FROM games WHERE id = ?", Long.class, game));
        assertNotNull(jdbc.queryForObject("SELECT terms_agreed_at FROM users WHERE id = ?", java.sql.Timestamp.class, guest.userId()));
        assertEquals("2026-12-06", jdbc.queryForObject("SELECT terms_version FROM users WHERE id = ?", String.class, guest.userId()));
        assertThrows(AuthException.class, () -> service.authenticate(guest.guestToken()));
    }

    @Test
    void kakaoLinksOnlyIntendedMemberAndRequiresPasswordForUnlink() throws Exception {
        String firstPassword = secret();
        String secondPassword = secret();
        var first = service.signup(id(), firstPassword, id(), null, true);
        var second = service.signup(id(), secondPassword, id(), null, true);
        String code = id();
        when(kakao.memberId(code)).thenReturn("500002");
        String state = authorize("link", first.token(), firstPassword);
        mvc.perform(callback(state, code, false, second.token())).andExpect(status().isBadRequest());
        mvc.perform(callback(state, code, false, first.token())).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.kakaoLinked").value(true));
        mvc.perform(callback(authorize("link", second.token(), secondPassword), code, false, second.token()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KAKAO_ALREADY_LINKED"));
        var guest = service.createGuest();
        var kakaoSession = json.readTree(mvc.perform(callback(authorize("login", guest.guestToken()), code, false, guest.guestToken()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.userId").value(first.user().userId()))
                .andReturn().getResponse().getContentAsString()).path("token").asText();
        var passwordSession = service.login(first.user().loginId(), firstPassword);
        assertEquals("GUEST", service.authenticate(guest.guestToken()).role());
        mvc.perform(delete("/api/auth/me/kakao").header("Authorization", "Bearer " + first.token()))
                .andExpect(status().isNoContent());
        assertFalse(service.authenticate(first.token()).tokenHash().isBlank());
        assertFalse(service.me(first.user().userId()).kakaoLinked());
        assertThrows(AuthException.class, () -> service.authenticate(kakaoSession));
        assertThrows(AuthException.class, () -> service.authenticate(passwordSession.token()));
        mvc.perform(callback(state, code, false, first.token())).andExpect(status().isBadRequest());
    }

    @Test
    void kakaoOnlyWithdrawalFreesKakaoIdAndDoesNotAllowUnlinkOrPasswordChange() throws Exception {
        String code = id();
        when(kakao.memberId(code)).thenReturn("500003");
        String state = authorize("login", null);
        var result = json.readTree(mvc.perform(callback(state, code, true, null)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String header = "Bearer " + result.path("token").asText();
        long userId = result.path("user").path("userId").asLong();
        mvc.perform(callback(state, code, true, null)).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/auth/me/kakao").header("Authorization", header))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PASSWORD_REQUIRED"));
        mvc.perform(body(put("/api/auth/me/password"), Map.of("newPassword", secret())).header("Authorization", header))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PASSWORD_REQUIRED"));
        String session = result.path("token").asText();
        mvc.perform(body(delete("/api/auth/me"), Map.of("confirmNickname", result.path("user").path("nickname").asText()))
                .header("Authorization", header)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("KAKAO_REAUTH_REQUIRED"));
        String wrongCode = id();
        mvc.perform(callback(authorizeReauth(session, wrongCode, "500004"), wrongCode, false, session))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("KAKAO_ACCOUNT_MISMATCH"));
        String otherSession = json.readTree(mvc.perform(callback(authorize("login", null), code, false, null))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("token").asText();
        String expired = deletionToken(code, session);
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(5)));
        mvc.perform(deletion(session, expired)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("KAKAO_REAUTH_REQUIRED"));
        String proof = deletionToken(code, session);
        mvc.perform(deletion(otherSession, proof)).andExpect(status().isBadRequest());
        var results = new ArrayList<Integer>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var attempts = java.util.List.<Callable<Integer>>of(
                    () -> mvc.perform(deletion(session, proof)).andReturn().getResponse().getStatus(),
                    () -> mvc.perform(deletion(session, proof)).andReturn().getResponse().getStatus());
            for (var attempt : executor.invokeAll(attempts)) results.add(attempt.get());
        }
        assertEquals(1, results.stream().filter(status -> status == 204).count());
        assertTrue(results.stream().allMatch(status -> status == 204 || status == 400 || status == 401));
        assertNull(jdbc.queryForObject("SELECT kakao_id FROM users WHERE id = ?", String.class, userId));
        mvc.perform(get("/api/auth/me").header("Authorization", header)).andExpect(status().isUnauthorized());
        String again = mvc.perform(callback(authorize("login", null), code, true, null))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertNotEquals(userId, json.readTree(again).path("user").path("userId").asLong());
    }

    @Test
    void kakaoRejectsExpiredAndForgedStateBeforeProviderCall() throws Exception {
        String state = authorize("login", null);
        mvc.perform(callback(UUID.randomUUID().toString(), id(), true, null)).andExpect(status().isBadRequest());
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(10)));
        mvc.perform(callback(state, id(), true, null)).andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(kakao, org.mockito.Mockito.never()).memberId(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void disabledKakaoAndMissingSignupAgreement() throws Exception {
        mvc.perform(get("/api/public-config")).andExpect(status().isOk()).andExpect(jsonPath("$.kakaoEnabled").value(false));
        mvc.perform(kakaoRequest("authorize", Map.of("mode", "login"), null))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("KAKAO_DISABLED"));
        mvc.perform(body(post("/api/auth/signup"), Map.of("loginId", id(), "password", secret(), "nickname", id()))
                .with(value -> { value.setRemoteAddr("192.0.2.12"); return value; }))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));
    }

    private MockHttpServletRequestBuilder deletion(String session, String token) {
        return body(delete("/api/auth/me"), Map.of("deletionToken", token)).header("Authorization", "Bearer " + session);
    }

    private String deletionToken(String code, String session) throws Exception {
        String state = authorizeReauth(session, code, "500003");
        var response = mvc.perform(callback(state, code, false, session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isEmpty())
                .andExpect(jsonPath("$.deletionToken").isNotEmpty()).andReturn().getResponse().getContentAsString();
        mvc.perform(callback(state, code, false, session)).andExpect(status().isBadRequest());
        return json.readTree(response).path("deletionToken").asText();
    }

    @Test
    void kakaoLinkPasswordSharesExistingPasswordLockAndNeedsFreshAttemptAfterUnlock() throws Exception {
        String login = id();
        String password = secret();
        var member = service.signup(login, password, id(), null, true);
        when(kakao.enabled()).thenReturn(true);
        for (int i = 0; i < 4; i++) {
            mvc.perform(kakaoRequest("authorize", Map.of("mode", "link", "currentPassword", secret()), member.token()))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        assertEquals("ACCOUNT_LOCKED", assertThrows(AuthException.class, () -> service.login(login, secret())).code);
        mvc.perform(kakaoRequest("authorize", Map.of("mode", "link", "currentPassword", password), member.token()))
                .andExpect(status().isLocked()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        org.mockito.Mockito.verify(kakao, org.mockito.Mockito.never()).authorizeUrl(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.nullable(String.class));
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(16)));
        assertNotNull(authorize("link", member.token(), password));
    }

    @Test
    void existingMemberUsingUnlinkedKakaoGetsConflictBeforeConsent() throws Exception {
        var member = service.signup(id(), secret(), id(), null, true);
        String code = id();
        when(kakao.memberId(code)).thenReturn("500009");
        mvc.perform(callback(authorize("login", member.token()), code, false, member.token()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
    }
}
