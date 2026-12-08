package com.seah.startupsim;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import com.seah.startupsim.common.MaintenanceCleanupJob;
import com.seah.startupsim.common.MaintenanceCleanupJob.Counts;
import com.seah.startupsim.common.RequestObservabilityFilter;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

@Testcontainers
@ActiveProfiles("serve")
@Import(OpsIntegrationTest.FailureProbe.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"management.server.port=0", "KAKAO_REST_API_KEY=synthetic-configured-marker"})
class OpsIntegrationTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired Environment environment;
    @Autowired WebApplicationContext context;
    @Autowired RequestObservabilityFilter observations;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired MaintenanceCleanupJob job;

    @RestController
    static class FailureProbe {
        @GetMapping("/api/ops-fixture/{id}")
        void fail() {
            throw new IllegalStateException("ops diagnostic: password=synthetic-marker Authorization: Bearer synthetic-bearer"
                    + " https://example.invalid/?code=synthetic-code&state=synthetic-state configured=synthetic-configured-marker",
                    new IllegalArgumentException("nested: {\"refresh_token\":\"synthetic-refresh\"}"));
        }
    }

    @Test void actuatorHealthIncludesDbOnlyOnManagementListener() throws Exception {
        String appPort = environment.getRequiredProperty("local.server.port");
        String managementPort = environment.getRequiredProperty("local.management.port");
        assertNotEquals(appPort, managementPort);
        assertEquals(200, fetch(appPort, "/api/health/db").statusCode());
        assertEquals(404, fetch(appPort, "/actuator/health").statusCode());
        var health = fetch(managementPort, "/actuator/health");
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"db\":{\"status\":\"UP\"}"));
        assertFalse(health.body().contains("details"));
        var liveness = fetch(managementPort, "/actuator/health/liveness");
        assertEquals(200, liveness.statusCode());
        assertTrue(liveness.body().contains("\"status\":\"UP\""));
        assertFalse(liveness.body().contains("\"db\""));
        assertEquals(404, fetch(appPort, "/actuator/health/liveness").statusCode());
        assertEquals(404, fetch(managementPort, "/actuator").statusCode());
        assertEquals(404, fetch(managementPort, "/actuator/metrics").statusCode());
    }

    @Test void jsonLogAndAdminViewCorrelateWithoutStoringSecrets() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(RequestObservabilityFilter.class);
        var bytes = new ByteArrayOutputStream();
        var encoder = new StructuredLogEncoder();
        encoder.setContext(logger.getLoggerContext());
        encoder.setFormat(environment.getRequiredProperty("logging.structured.format.console"));
        encoder.start();
        var appender = new OutputStreamAppender<ILoggingEvent>();
        appender.setContext(logger.getLoggerContext());
        appender.setEncoder(encoder);
        appender.setOutputStream(bytes);
        appender.start();
        logger.addAppender(appender);
        try {
            verifyCorrelatedError(bytes);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            encoder.stop();
        }
    }

    private void verifyCorrelatedError(ByteArrayOutputStream bytes) throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(observations).apply(springSecurity()).build();
        var response = mvc.perform(get("/api/ops-fixture/secret-path?code=synthetic-query").header("X-Request-Id", "ops-fixture"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(header().string("X-Request-Id", "ops-fixture")).andReturn().getResponse();
        assertFalse(response.getContentAsString().contains("synthetic-marker"));
        mvc.perform(get("/admin/errors")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/admin/errors").with(user("admin").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(content().string(containsString("/api/ops-fixture/{id}")))
                .andExpect(content().string(containsString("ops-fixture")))
                .andExpect(content().string(containsString("IllegalStateException")))
                .andExpect(content().string(containsString("****")))
                .andExpect(content().string(not(containsString("synthetic-marker"))))
                .andExpect(content().string(not(containsString("ops diagnostic"))));
        String log = bytes.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains("ops-fixture")).findFirst().orElseThrow();
        assertTrue(log.startsWith("{"));
        assertTrue(log.contains("\"requestId\":\"ops-fixture\""));
        assertTrue(log.contains("\"httpStatus\":500"));
        assertTrue(log.contains("\"errorMessage\":\"****"));
        assertTrue(log.contains("\"level\":\"ERROR\""));
        assertTrue(log.contains("\"stackTrace\":\"java.lang.IllegalStateException: ops diagnostic"));
        assertTrue(log.contains("password=****"));
        assertTrue(log.contains("FailureProbe.fail(OpsIntegrationTest.java:"));
        assertTrue(log.contains("Caused by: java.lang.IllegalArgumentException: nested"));
        for (String marker : java.util.List.of("synthetic-marker", "synthetic-bearer", "synthetic-code",
                "synthetic-state", "synthetic-refresh", "synthetic-configured-marker")) {
            assertFalse(log.contains(marker), "비밀값은 로그에 나타나면 안 된다");
        }
        assertFalse(log.contains("synthetic-query"));
        assertFalse(log.contains("secret-path"));
        String generated = fetch(environment.getRequiredProperty("local.server.port"), "/api/health/db")
                .headers().firstValue("X-Request-Id").orElseThrow();
        assertDoesNotThrow(() -> UUID.fromString(generated));
    }

    @Test void cleanupBatchesOnlyPastCutoffAndSkipsWhenLocked() throws Exception {
        long owner = jdbc.queryForObject("INSERT INTO users(nickname) VALUES ('ops-fixture') RETURNING id", Long.class);
        long game = fixtureGame(owner, true);
        long ended = fixtureGame(owner, false);
        long endedToday = fixtureGame(owner, false);
        long endedWithoutRecord = fixtureGame(owner, false);
        recordEnding(ended, owner, 8);
        recordEnding(endedToday, owner, 0);
        jdbc.update("""
                INSERT INTO auth_sessions(user_id,token_hash,kind,expires_at,revoked_at) VALUES
                (?, 'ops-expired', 'GUEST', now() - interval '8 days', null),
                (?, 'ops-revoked', 'GUEST', now() + interval '10 days', now() - interval '8 days'),
                (?, 'ops-recent-expiry', 'GUEST', now() - interval '6 days', null),
                (?, 'ops-recent-revoke', 'GUEST', now() + interval '10 days', now() - interval '6 days'),
                (?, 'ops-active', 'GUEST', now() + interval '2 days', null)
                """, owner, owner, owner, owner, owner);
        jdbc.update("""
                INSERT INTO idempotency_keys(game_id,key,response,created_at)
                SELECT ?, 'old-' || n, '{}', now() - interval '8 days' FROM generate_series(1,5001) n
                """, ended);
        jdbc.update("INSERT INTO idempotency_keys(game_id,key,response) VALUES (?, 'new', '{}')", game);
        jdbc.update("""
                INSERT INTO idempotency_keys(game_id,key,endpoint,response,created_at)
                VALUES (?, 'choice', 'turning-point-choice', '{}', now() - interval '8 days'),
                       (?, 'advance', 'advance', '{}', now() - interval '8 days')
                """, game, game);
        jdbc.update("INSERT INTO idempotency_keys(game_id,key,response) VALUES (?, 'new', '{}')", ended);
        jdbc.update("""
                INSERT INTO idempotency_keys(game_id,key,response,created_at) VALUES
                    (?, 'old-playing-then-ended-today', '{}', now() - interval '40 days'),
                    (?, 'old-missing-ending', '{}', now() - interval '40 days')
                """, endedToday, endedWithoutRecord);
        jdbc.update("INSERT INTO ledger_entries(game_id,turn,amount,type) VALUES (?,1,1,'FIXTURE')", game);
        try (var guard = dataSource.getConnection()) {
            guard.setAutoCommit(false);
            try (var lock = guard.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                lock.setLong(1, MaintenanceCleanupJob.LOCK_KEY);
                lock.execute();
                assertEquals(new Counts(false, 0, 0), job.cleanup());
            } finally {
                guard.rollback();
            }
        }
        assertEquals(new Counts(true, 2, 5002), job.cleanup());
        assertEquals(new Counts(true, 0, 0), job.cleanup());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE user_id=?", Integer.class, owner));
        assertEquals(java.util.List.of("advance", "choice", "new"), jdbc.queryForList("SELECT key FROM idempotency_keys WHERE game_id=? ORDER BY key", String.class, game));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id=?", Integer.class, ended));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id=?", Integer.class, endedToday));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id=?", Integer.class, endedWithoutRecord));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM game_records WHERE user_id=?", Integer.class, owner));
        assertEquals("PLAYING", jdbc.queryForObject("SELECT status FROM games WHERE id=?", String.class, game));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE game_id=?", Integer.class, game));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, owner));
        jdbc.update("UPDATE games SET status='ENDED', ending_type='SOLD' WHERE id=?", game);
        recordEnding(game, owner, 0);
        assertEquals(new Counts(true, 0, 0), job.cleanup());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id=?", Integer.class, game));
    }

    private long fixtureGame(long owner, boolean playing) {
        return jdbc.queryForObject("""
                INSERT INTO games(user_id,seed,start_quarter,last_quarter,cash,initial_capital,settings,status,ending_type)
                VALUES (?,1,'20261','20264',1,1,'{}',?,?) RETURNING id
                """, Long.class, owner, playing ? "PLAYING" : "ENDED", playing ? null : "SOLD");
    }

    private void recordEnding(long game, long owner, int daysAgo) {
        jdbc.update("""
                INSERT INTO game_records(game_id,user_id,nickname,ending_type,survived_quarters,total_profit,
                    best_quarter_profit,shop_count,sale_value,area_code,area_name,service_code,service_name,
                    shop_name,owner_name,ended_at,ranking_date)
                VALUES (?, ?, 'fixture', 'SOLD', 1, 0, 0, 1, 1, 'a', 'Area', 's', 'Service',
                        'shop', 'owner', now() - make_interval(days => ?), current_date - ?)
                """, game, owner, daysAgo, daysAgo);
    }

    private HttpResponse<String> fetch(String port, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
