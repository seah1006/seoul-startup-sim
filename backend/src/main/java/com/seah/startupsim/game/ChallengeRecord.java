package com.seah.startupsim.game;

import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 공개 원본과 결과 비교는 엔딩 기록의 값만 사용한다. */
public final class ChallengeRecord {
    public record Reference(long sourceGameId, String nickname, String ownerName, String shopName,
            int survivedQuarters, long totalProfit, String endingType, boolean missionAchieved, long bestQuarterProfit, int shopCount) {}
    public record Preview(Reference challenge, String areaName, String serviceName, String startQuarter,
            Mission.Ending mission, boolean replayable) {}
    public enum Result { WIN, LOSS, TIE }
    public record Comparison(int survivedQuarters, long totalProfit, Result result) {}

    /** 공개 기록을 games g로 조인한 조회에서 동일한 도전 가능 판정을 쓴다. */
    public static final String CHALLENGEABLE = "(g.status = 'ENDED' AND g.challenge_owner_stats IS NOT NULL)";

    private ChallengeRecord() {}

    public static Preview preview(JdbcTemplate jdbc, long sourceId) {
        var rows = jdbc.query("""
                SELECT r.*, %s AS display_nickname, g.start_quarter, %s AS replayable
                FROM game_records r JOIN games g ON g.id = r.game_id JOIN users u ON u.id = r.user_id
                WHERE r.game_id = ? AND g.status = 'ENDED'
                """.formatted(GameRecordRepository.DISPLAY_NICKNAME, CHALLENGEABLE), (row, index) -> new Preview(reference(row),
                row.getString("area_name"), row.getString("service_name"), row.getString("start_quarter"),
                MissionRepository.ending(row.getString("mission_code"), row.getBoolean("mission_achieved"),
                        (Integer) row.getObject("mission_achieved_turn")), row.getBoolean("replayable")), sourceId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    static Preview required(JdbcTemplate jdbc, long sourceId) {
        Preview preview = preview(jdbc, sourceId);
        if (preview == null) throw new GameException(404, "NOT_FOUND", "도전할 기록을 찾을 수 없습니다.");
        return preview;
    }

    static Reference reference(ResultSet row) throws SQLException {
        return new Reference(row.getLong("game_id"), row.getString("display_nickname"), row.getString("owner_name"),
                row.getString("shop_name"), row.getInt("survived_quarters"), row.getLong("total_profit"),
                row.getString("ending_type"), row.getBoolean("mission_achieved"), row.getLong("best_quarter_profit"), row.getInt("shop_count"));
    }

    static Result compare(int turns, long profit, long best, int shops,
            int sourceTurns, long sourceProfit, long sourceBest, int sourceShops) {
        int order = Integer.compare(turns, sourceTurns);
        if (order == 0) order = Long.compare(profit, sourceProfit);
        if (order == 0) order = Long.compare(best, sourceBest);
        if (order == 0) order = Integer.compare(shops, sourceShops);
        return order > 0 ? Result.WIN : order < 0 ? Result.LOSS : Result.TIE;
    }
}
