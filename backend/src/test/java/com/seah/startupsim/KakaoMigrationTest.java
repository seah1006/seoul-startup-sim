package com.seah.startupsim;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class KakaoMigrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));

    @Test
    void upgradesV17WithoutChangingExistingMemberCredentialsOrConsent() {
        var dataSource = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        var flyway = Flyway.configure().dataSource(dataSource);
        flyway.target("17").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        String storedHash = UUID.randomUUID().toString();
        long legacy = jdbc.queryForObject("""
                INSERT INTO users(login_id, password_hash, nickname, role, is_guest)
                VALUES ('legacy_user', ?, '기존 이용자', 'MEMBER', false) RETURNING id
                """, Long.class, storedHash);
        flyway.target("18").load().migrate();
        assertEquals(storedHash, jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, legacy));
        assertNull(jdbc.queryForObject("SELECT terms_version FROM users WHERE id = ?", String.class, legacy));
        assertNull(jdbc.queryForObject("SELECT terms_agreed_at FROM users WHERE id = ?", java.sql.Timestamp.class, legacy));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO users(nickname, role) VALUES ('인증 없는 회원', 'MEMBER')"));
        assertEquals(1, jdbc.update("INSERT INTO users(nickname, role, kakao_id) VALUES ('카카오 회원', 'MEMBER', '60001')"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO users(nickname, role, kakao_id) VALUES ('중복 카카오', 'MEMBER', '60001')"));
    }
}
