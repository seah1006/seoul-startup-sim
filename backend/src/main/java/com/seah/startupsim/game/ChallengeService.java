package com.seah.startupsim.game;

import com.seah.startupsim.game.GameResponses.State;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 원본의 시작 시점 입력만 복사한다. 현재 상권 자료·설정이나 진행 이력은 읽지 않는다. */
@Service
public class ChallengeService {
    private final GameRepository games;

    public ChallengeService(GameRepository games) {
        this.games = games;
    }

    public ChallengeRecord.Preview preview(long source) {
        return ChallengeRecord.required(games.jdbc(), source);
    }

    @Transactional
    public State create(long source, long user, String key, String ownerName, String shopName) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw GameException.invalid("Idempotency-Key가 필요합니다.");
        }
        var jdbc = games.jdbc();
        // 같은 사용자의 도전 요청을 직렬화하고 최초 응답을 같은 트랜잭션에 저장한다.
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR NO KEY UPDATE", Long.class, user);
        var cached = jdbc.queryForList("""
                SELECT response::text FROM challenge_requests WHERE user_id = ? AND source_game_id = ? AND key = ?
                """, String.class, user, source, key);
        if (!cached.isEmpty()) return games.decode(cached.getFirst(), State.class);
        var original = preview(source);
        if (!original.replayable()) {
            throw new GameException(409, "CHALLENGE_UNAVAILABLE", "창업 당시 능력치가 없는 기록입니다.");
        }
        long id = jdbc.queryForObject("""
                INSERT INTO games (user_id, seed, start_quarter, last_quarter, cash, initial_capital, settings,
                                   mission_code, version, challenge_of, challenge_owner_stats)
                SELECT ?, seed, start_quarter, last_quarter, initial_capital, initial_capital, settings,
                       mission_code, 1, id, challenge_owner_stats FROM games WHERE id = ? RETURNING id
                """, Long.class, user, source);
        jdbc.update("""
                INSERT INTO owners (game_id, name, background, cooking, service, management, marketing,
                                    stamina, network, focus_stat_1, focus_stat_2)
                SELECT ?, ?, o.background, o.cooking, o.service, o.management, o.marketing, o.stamina, o.network,
                       o.focus_stat_1, o.focus_stat_2
                FROM games g CROSS JOIN LATERAL jsonb_populate_record(NULL::owners, g.challenge_owner_stats) o
                WHERE g.id = ?
                """, id, name(ownerName, original.challenge().ownerName()), source);
        jdbc.update("""
                INSERT INTO shops (game_id, area_code, area_name, district_code, service_code, service_name,
                                   name, geom, capital, area_m2, opened_turn, event_area_type)
                SELECT ?, area_code, area_name, district_code, service_code, service_name, ?, geom, capital, area_m2,
                       opened_turn, event_area_type FROM shops WHERE game_id = ?
                """, id, name(shopName, original.challenge().shopName()), source);
        jdbc.update("""
                INSERT INTO rivals (game_id, sbiz_store_id, is_virtual, service_code, geom, is_franchise, opened_turn)
                SELECT ?, sbiz_store_id, is_virtual, service_code, geom, is_franchise, opened_turn
                FROM rivals WHERE game_id = ? AND opened_turn = 0 ORDER BY id
                """, id, source);
        jdbc.update("""
                INSERT INTO game_data_pins (game_id, source, version_id)
                SELECT ?, source, version_id FROM game_data_pins WHERE game_id = ?
                """, id, source);
        State response = games.state(id, user);
        jdbc.update("""
                INSERT INTO challenge_requests (user_id, source_game_id, key, response) VALUES (?, ?, ?, ?::jsonb)
                """, user, source, key, games.encode(response));
        return response;
    }

    private static String name(String requested, String fallback) {
        return requested == null || requested.isBlank() ? fallback : requested;
    }
}
