package com.seah.startupsim.web;

import com.seah.startupsim.game.ChallengeRecord;
import com.seah.startupsim.game.GameRecordRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 공유 페이지는 공개 가능한 엔딩 기록 필드만 읽는다. 잔액·결정 기록·토큰은 조회하지 않는다. */
@Repository
public class ShareRepository {
    public record Ending(long gameId, String endingType, String nickname, String ownerName, String shopName,
            String areaName, String serviceName, int survivedQuarters, long totalProfit, long bestQuarterProfit,
            int shopCount, String missionTitle, boolean missionAchieved, String challengeNickname, boolean challengeable) {}

    private final JdbcTemplate jdbc;

    public ShareRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Ending ending(long gameId) {
        var rows = jdbc.query("""
                SELECT r.game_id, r.ending_type, %s AS nickname, r.owner_name, r.shop_name, r.area_name,
                       r.service_name, r.survived_quarters, r.total_profit, r.best_quarter_profit, r.shop_count, r.mission_code, r.mission_achieved,
                       CASE WHEN original.game_id IS NULL THEN NULL WHEN original_user.deleted_at IS NOT NULL
                            THEN '탈퇴한 사장님' ELSE original.nickname END AS challenge_nickname, %s AS challengeable
                FROM game_records r JOIN users u ON u.id = r.user_id
                JOIN games g ON g.id = r.game_id
                LEFT JOIN game_records original ON original.game_id = r.challenge_of
                LEFT JOIN users original_user ON original_user.id = original.user_id
                WHERE r.game_id = ?
                """.formatted(GameRecordRepository.DISPLAY_NICKNAME, ChallengeRecord.CHALLENGEABLE), (row, index) -> new Ending(row.getLong("game_id"),
                row.getString("ending_type"), row.getString("nickname"), row.getString("owner_name"),
                row.getString("shop_name"), row.getString("area_name"), row.getString("service_name"),
                row.getInt("survived_quarters"), row.getLong("total_profit"), row.getLong("best_quarter_profit"),
                row.getInt("shop_count"), com.seah.startupsim.game.Mission.recordedTitle(row.getString("mission_code")),
                row.getBoolean("mission_achieved"), row.getString("challenge_nickname"), row.getBoolean("challengeable")), gameId);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
