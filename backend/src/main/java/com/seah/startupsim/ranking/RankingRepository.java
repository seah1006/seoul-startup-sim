package com.seah.startupsim.ranking;

import com.seah.startupsim.game.ChallengeRecord;
import com.seah.startupsim.game.GameRecordRepository;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 스냅샷 순위와 엔딩 기록을 한 번에 조인해 읽는다. 탈퇴 사용자는 표시 시점에 익명화한다. */
@Repository
public class RankingRepository {
    public record Entry(int rank, long gameId, String nickname, String ownerName, String shopName, String areaName,
            String serviceName, String endingType, int survivedQuarters, long totalProfit, String missionCode, String missionTitle, boolean missionAchieved, boolean challengeable, Long recordPostId) {}
    public record DateCount(LocalDate date, int records, Instant refreshedAt) {}

    private final JdbcTemplate jdbc;

    public RankingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Entry> entries(LocalDate date, RankingKind kind, String key, int limit) {
        return jdbc.query("""
                SELECT s.rank, %s
                FROM ranking_snapshots s
                JOIN game_records r ON r.game_id = s.game_id
                %s
                WHERE s.ranking_date = ? AND s.kind = ? AND s.key = ?
                ORDER BY s.rank, s.game_id
                LIMIT ?
                """.formatted(ENTRY_COLUMNS, ENTRY_JOINS), RankingRepository::entry, Date.valueOf(date), kind.name(), key, limit);
    }

    private static final String ENTRY_COLUMNS = """
            r.game_id, %s AS nickname, r.owner_name, r.shop_name, r.area_name, r.service_name,
            r.ending_type, r.survived_quarters, r.total_profit, r.mission_code, r.mission_achieved,
            %s AS challengeable, p.id AS record_post_id
            """.formatted(GameRecordRepository.DISPLAY_NICKNAME, ChallengeRecord.CHALLENGEABLE);
    private static final String ENTRY_JOINS = """
            JOIN users u ON u.id = r.user_id
            JOIN games g ON g.id = r.game_id
            LEFT JOIN posts p ON p.game_id = r.game_id AND p.category = 'RECORD'
                AND p.status <> 'DELETED' AND p.status = 'ACTIVE'
            """;
    static final String SCORE_ORDER = "survived_quarters DESC, total_profit DESC, best_quarter_profit DESC, shop_count DESC";
    private static final String WEEKLY_RANKED = """
            WITH best AS (
                SELECT DISTINCT ON (user_id) r.* FROM game_records r WHERE r.weekly_of = ?
                ORDER BY user_id, %s, game_id
            ), ranked AS (
                SELECT RANK() OVER (ORDER BY %s) AS rank, best.* FROM best
            )
            """.formatted(SCORE_ORDER, SCORE_ORDER);

    public List<Entry> weeklyEntries(LocalDate week, int limit) {
        return jdbc.query(WEEKLY_RANKED + """
                SELECT r.rank, %s FROM ranked r %s ORDER BY r.rank, r.game_id LIMIT ?
                """.formatted(ENTRY_COLUMNS, ENTRY_JOINS), RankingRepository::entry, week, limit);
    }

    public static Integer weeklyRank(JdbcTemplate jdbc, LocalDate week, long id) {
        return week == null ? null : jdbc.queryForObject(WEEKLY_RANKED + """
                SELECT (SELECT rank::int FROM ranked WHERE game_id = ?)
                """, Integer.class, week, id);
    }

    private static Entry entry(ResultSet row, int index) throws SQLException {
        String mission = row.getString("mission_code");
        return new Entry(row.getInt("rank"), row.getLong("game_id"), row.getString("nickname"), row.getString("owner_name"),
                row.getString("shop_name"), row.getString("area_name"), row.getString("service_name"), row.getString("ending_type"),
                row.getInt("survived_quarters"), row.getLong("total_profit"), mission,
                com.seah.startupsim.game.Mission.recordedTitle(mission), row.getBoolean("mission_achieved"),
                row.getBoolean("challengeable"), (Long) row.getObject("record_post_id"));
    }

    public Instant refreshedAt(LocalDate date) {
        Timestamp value = jdbc.queryForObject("""
                SELECT max(refreshed_at) FROM ranking_snapshots WHERE ranking_date = ?
                """, Timestamp.class, Date.valueOf(date));
        return value == null ? null : value.toInstant();
    }

    /** 관리자 화면용: 날짜별 엔딩 기록 수, 스냅샷 행 수, 갱신 시각. */
    public List<DateCount> recent(LocalDate from, LocalDate to) {
        return jdbc.query("""
                SELECT d::date AS day,
                       (SELECT count(*) FROM game_records r WHERE r.ranking_date = d::date) AS records,
                       (SELECT max(refreshed_at) FROM ranking_snapshots s WHERE s.ranking_date = d::date) AS refreshed_at
                FROM generate_series(?::date, ?::date, interval '1 day') d
                ORDER BY day DESC
                """, (row, index) -> new DateCount(row.getDate("day").toLocalDate(), row.getInt("records"),
                row.getTimestamp("refreshed_at") == null ? null : row.getTimestamp("refreshed_at").toInstant()),
                Date.valueOf(from), Date.valueOf(to));
    }

    public Instant lastRefreshedAt() {
        Timestamp value = jdbc.queryForObject("SELECT max(refreshed_at) FROM ranking_snapshots", Timestamp.class);
        return value == null ? null : value.toInstant();
    }
}
