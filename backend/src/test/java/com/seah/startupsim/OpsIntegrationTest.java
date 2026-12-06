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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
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
        void fail() { throw new IllegalStateException("password=synthetic-marker"); }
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
                .andExpect(content().string(not(containsString("synthetic-marker"))));
        String log = bytes.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains("ops-fixture")).findFirst().orElseThrow();
        assertTrue(log.startsWith("{"));
        assertTrue(log.contains("\"requestId\":\"ops-fixture\""));
        assertTrue(log.contains("\"httpStatus\":500"));
        assertTrue(log.contains("\"errorMessage\":\"****"));
        assertFalse(log.contains("synthetic-marker"));
        assertFalse(log.contains("synthetic-query"));
        assertFalse(log.contains("secret-path"));
        String generated = fetch(environment.getRequiredProperty("local.server.port"), "/api/health/db")
                .headers().firstValue("X-Request-Id").orElseThrow();
        assertDoesNotThrow(() -> UUID.fromString(generated));
    }

    @Test void cleanupBatchesOnlyPastCutoffAndSkipsWhenLocked() throws Exception {
        long owner = jdbc.queryForObject("INSERT INTO users(nickname) VALUES ('ops-fixture') RETURNING id", Long.class);
        long game = jdbc.queryForObject("""
                INSERT INTO games(user_id,seed,start_quarter,last_quarter,cash,initial_capital,settings)
                VALUES (?,1,'20261','20264',1,1,'{}') RETURNING id
                """, Long.class, owner);
        long ended = jdbc.queryForObject("""
                INSERT INTO games(user_id,seed,start_quarter,last_quarter,cash,initial_capital,settings,status,ending_type)
                VALUES (?,2,'20261','20264',1,1,'{}','ENDED','SOLD') RETURNING id
                """, Long.class, owner);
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
        assertEquals(new Counts(true, 2, 5001), job.cleanup());
        assertEquals(new Counts(true, 0, 0), job.cleanup());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE user_id=?", Integer.class, owner));
        assertEquals(java.util.List.of("advance", "choice", "new"), jdbc.queryForList("SELECT key FROM idempotency_keys WHERE game_id=? ORDER BY key", String.class, game));
        assertEquals("new", jdbc.queryForObject("SELECT key FROM idempotency_keys WHERE game_id=?", String.class, ended));
        assertEquals("PLAYING", jdbc.queryForObject("SELECT status FROM games WHERE id=?", String.class, game));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE game_id=?", Integer.class, game));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users WHERE id=?", Integer.class, owner));
        jdbc.update("UPDATE games SET status='ENDED', ending_type='SOLD' WHERE id=?", game);
        assertEquals(new Counts(true, 0, 2), job.cleanup());
        assertEquals("new", jdbc.queryForObject("SELECT key FROM idempotency_keys WHERE game_id=?", String.class, game));
    }

    private HttpResponse<String> fetch(String port, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
