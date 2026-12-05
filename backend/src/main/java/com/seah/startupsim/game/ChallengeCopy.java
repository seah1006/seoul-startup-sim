package com.seah.startupsim.game;

import com.seah.startupsim.game.GameResponses.State;
import org.springframework.stereotype.Repository;

/** 원본 게임·주간 조건의 창업 스냅샷을 같은 방식으로 새 게임에 복사한다. */
@Repository
class ChallengeCopy {
    enum Source {
        GAME("games", "id", "id", "NULL", "shops", "capital", "opened_turn", "rivals", "game_data_pins",
                "game_id", " AND opened_turn = 0 ORDER BY id", "challenge_requests", "source_game_id"),
        WEEK("weekly_challenges", "week_start", "NULL", "week_start", "weekly_challenges", "initial_capital", "0",
                "weekly_rivals", "weekly_data_pins", "week_start", " ORDER BY sbiz_store_id", "weekly_requests", "week_start");

        final String root, rootKey, challenge, week, shop, capital, opening, rivals, pins, childKey, rivalOrder, requests, requestKey;

        Source(String root, String rootKey, String challenge, String week, String shop, String capital, String opening,
                String rivals, String pins, String childKey, String rivalOrder, String requests, String requestKey) {
            this.root = root;
            this.rootKey = rootKey;
            this.challenge = challenge;
            this.week = week;
            this.shop = shop;
            this.capital = capital;
            this.opening = opening;
            this.rivals = rivals;
            this.pins = pins;
            this.childKey = childKey;
            this.rivalOrder = rivalOrder;
            this.requests = requests;
            this.requestKey = requestKey;
        }
    }

    private final GameRepository games;

    ChallengeCopy(GameRepository games) {
        this.games = games;
    }

    static void validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw GameException.invalid("Idempotency-Key가 필요합니다.");
        }
    }

    State lockAndRead(Source source, Object sourceId, long user, String key) {
        validateKey(key);
        var jdbc = games.jdbc();
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR NO KEY UPDATE", Long.class, user);
        var cached = jdbc.queryForList("SELECT response::text FROM %s WHERE user_id = ? AND %s = ? AND key = ?"
                .formatted(source.requests, source.requestKey), String.class, user, sourceId, key);
        return cached.isEmpty() ? null : games.decode(cached.getFirst(), State.class);
    }

    State create(Source source, Object sourceId, long user, String key, String ownerName, String shopName) {
        var jdbc = games.jdbc();
        // 원본에 콘텐츠 버전이 없으면 NULL을 복사해 라이브 정의로 진행하지 않도록 먼저 실패한다.
        var pinned = jdbc.queryForList("SELECT content_version_id FROM %s WHERE %s = ?".formatted(source.root, source.rootKey),
                Long.class, sourceId);
        if (!pinned.isEmpty() && pinned.getFirst() == null) {
            throw new ContentVersions.NotBootstrapped(source == Source.WEEK ? "주간 조건" : "원본 게임");
        }
        long id = jdbc.queryForObject("""
                INSERT INTO games (user_id, seed, start_quarter, last_quarter, cash, initial_capital, settings,
                                   mission_code, version, challenge_of, weekly_of, weekly_market_of,
                                   challenge_owner_stats, content_version_id)
                SELECT ?, seed, start_quarter, last_quarter, initial_capital, initial_capital, settings,
                       mission_code, 1, %s, %s, %s, challenge_owner_stats, content_version_id
                FROM %s WHERE %s = ? RETURNING id
                """.formatted(source.challenge, source.week, source == Source.WEEK ? "week_start" : "weekly_market_of", source.root, source.rootKey), Long.class, user, sourceId);
        jdbc.update("""
                INSERT INTO owners (game_id, name, background, cooking, service, management, marketing,
                                    stamina, network, focus_stat_1, focus_stat_2)
                SELECT ?, ?, o.background, o.cooking, o.service, o.management, o.marketing, o.stamina, o.network,
                       o.focus_stat_1, o.focus_stat_2
                FROM %s g CROSS JOIN LATERAL jsonb_populate_record(NULL::owners, g.challenge_owner_stats) o
                WHERE g.%s = ?
                """.formatted(source.root, source.rootKey), id, ownerName, sourceId);
        jdbc.update("""
                INSERT INTO shops (game_id, area_code, area_name, district_code, service_code, service_name,
                                   name, geom, capital, area_m2, opened_turn, event_area_type)
                SELECT ?, area_code, area_name, district_code, service_code, service_name, ?, geom, %s, area_m2,
                       %s, event_area_type FROM %s WHERE %s = ?
                """.formatted(source.capital, source.opening, source.shop, source.childKey), id, shopName, sourceId);
        jdbc.update("""
                INSERT INTO rivals (game_id, sbiz_store_id, is_virtual, service_code, geom, is_franchise, opened_turn)
                SELECT ?, sbiz_store_id, is_virtual, service_code, geom, is_franchise, opened_turn
                FROM %s WHERE %s = ?%s
                """.formatted(source.rivals, source.childKey, source.rivalOrder), id, sourceId);
        jdbc.update("""
                INSERT INTO game_data_pins (game_id, source, version_id)
                SELECT ?, source, version_id FROM %s WHERE %s = ?
                """.formatted(source.pins, source.childKey), id, sourceId);
        State response = games.state(id, user);
        jdbc.update("INSERT INTO %s (user_id, %s, key, response) VALUES (?, ?, ?, ?::jsonb)"
                .formatted(source.requests, source.requestKey), user, sourceId, key, games.encode(response));
        return response;
    }

    static String name(String requested, String fallback) {
        return requested == null || requested.isBlank() ? fallback : requested;
    }
}
