package com.seah.startupsim.common;

import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MaintenanceCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(MaintenanceCleanupJob.class);
    // 임의 지정: 유지보수 전용 잠금 키. 기존 랭킹·콘텐츠 잠금과 별개다.
    public static final long LOCK_KEY = 2_026_120_603L;
    private static final int BATCH_SIZE = 5_000; // 임의 지정
    private static final int RETENTION_DAYS = 7; // 임의 지정
    private static final String SESSIONS = """
            DELETE FROM auth_sessions WHERE id IN (
                SELECT id FROM auth_sessions WHERE expires_at < ? OR revoked_at < ?
                LIMIT ? FOR UPDATE SKIP LOCKED
            )
            """;
    // 진행 중 게임은 오래된 재전송도 중복 처리하지 않도록 모든 키를 보존한다.
    private static final String KEYS = """
            DELETE FROM idempotency_keys WHERE (game_id, key) IN (
                SELECT k.game_id, k.key FROM idempotency_keys k JOIN games g ON g.id = k.game_id
                JOIN game_records r ON r.game_id = g.id
                WHERE r.ended_at < ? AND g.status <> 'PLAYING'
                LIMIT ? FOR UPDATE OF k SKIP LOCKED
            )
            """;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public MaintenanceCleanupJob(DataSource dataSource, JdbcTemplate jdbc, Clock clock) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.maintenance.cleanup-cron:-}", zone = "Asia/Seoul")
    public void run() {
        try {
            Counts counts = cleanup();
            log.atInfo().addKeyValue("executed", counts.executed()).addKeyValue("authSessionsDeleted", counts.sessions())
                    .addKeyValue("idempotencyKeysDeleted", counts.keys()).log("운영 데이터 정리");
        } catch (RuntimeException | SQLException e) {
            log.atError().addKeyValue("exceptionType", e.getClass().getSimpleName()).log("운영 데이터 정리 실패");
        }
    }

    public Counts cleanup() throws SQLException {
        var cutoff = OffsetDateTime.ofInstant(clock.instant().minus(RETENTION_DAYS, ChronoUnit.DAYS), ZoneOffset.UTC);
        // 전용 연결의 트랜잭션은 잠금만 소유한다. 별도 JdbcTemplate 연결에서 각 DELETE를 커밋한다.
        try (var guard = dataSource.getConnection()) {
            guard.setAutoCommit(false);
            try {
                try (var statement = guard.prepareStatement("SELECT pg_try_advisory_xact_lock(?)")) {
                    statement.setLong(1, LOCK_KEY);
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next() || !rows.getBoolean(1)) return new Counts(false, 0, 0);
                    }
                }
                return new Counts(true, drain(SESSIONS, cutoff, cutoff, BATCH_SIZE), drain(KEYS, cutoff, BATCH_SIZE));
            } finally {
                guard.rollback();
            }
        }
    }

    private long drain(String sql, Object... parameters) {
        long total = 0;
        int deleted;
        do {
            deleted = jdbc.update(sql, parameters);
            total += deleted;
        } while (deleted == BATCH_SIZE);
        return total;
    }

    public record Counts(boolean executed, long sessions, long keys) {}
}
