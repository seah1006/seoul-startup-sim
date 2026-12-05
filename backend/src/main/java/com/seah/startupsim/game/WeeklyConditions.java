package com.seah.startupsim.game;

import com.seah.startupsim.catalog.IndustryMappingPort;
import com.seah.startupsim.game.GameTypes.Background;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Repository;

/** 한 REPEATABLE READ 스냅샷에서 주간 조건을 생성한다. */
@Repository
class WeeklyConditions {
    private final GameRepository games;
    private final OwnerCandidates candidates;
    private final IndustryMappingPort mapping;

    WeeklyConditions(GameRepository games, OwnerCandidates candidates, IndustryMappingPort mapping) {
        this.games = games;
        this.candidates = candidates;
        this.mapping = mapping;
    }

    boolean exists(LocalDate week) {
        return Boolean.TRUE.equals(games.jdbc().queryForObject("""
                SELECT EXISTS (SELECT 1 FROM weekly_challenges WHERE week_start = ?)
                """, Boolean.class, week));
    }

    void generate(LocalDate week) {
        if (exists(week)) return;
        var jdbc = games.jdbc();
        long seed = hash(week, "seed");
        Background background = choose(Background.values(), week, "background");
        var owner = new LinkedHashMap<String, Object>();
        var options = candidates.generate(background, seed);
        owner.putAll(options.get(index(week, "owner", options.size())).stats());
        owner.put("background", background.name());
        var stats = OwnerCandidates.STATS;
        int focus = index(week, "focus", stats.size());
        owner.put("focus_stat_1", stats.get(focus));
        owner.put("focus_stat_2", stats.get((focus + 1 + index(week, "focus2", stats.size() - 1)) % stats.size()));
        Map<String, Double> settings = new LinkedHashMap<>();
        jdbc.query("SELECT key, value::text FROM game_settings", row -> {
            settings.put(row.getString(1), games.settingNumber(row.getString(1), row.getString(2)));
        });
        games.requireSettings(settings);
        // 임의 지정: 시작은 활성 매출의 첫 분기, 후보는 그 분기에 양수 매출이 있는 곳.
        String start = jdbc.queryForObject("""
                SELECT min(q.quarter) FROM area_sales_q q JOIN data_versions v ON v.id = q.version_id
                WHERE v.status = 'ACTIVE'
                """, String.class);
        if (start == null) throw unavailable();
        var eligible = """
                FROM area_sales_q q JOIN data_versions v ON v.id = q.version_id AND v.status = 'ACTIVE'
                JOIN trade_areas a ON a.area_code = q.area_code
                WHERE q.quarter = ? AND q.sales_amount > 0 AND NOT ST_IsEmpty(a.geom)
                """;
        var industries = jdbc.queryForList("""
                SELECT i.service_code FROM service_industries i WHERE i.category = 'FOOD' AND i.has_sales
                AND EXISTS (SELECT 1 %s AND q.service_code = i.service_code) ORDER BY i.service_code COLLATE "C"
                """.formatted(eligible), String.class, start);
        if (industries.isEmpty()) throw unavailable();
        String service = industries.get(index(week, "service", industries.size()));
        var areas = jdbc.queryForList("SELECT q.area_code " + eligible + """
                AND q.service_code = ? ORDER BY q.area_code COLLATE "C"
                """, String.class, start, service);
        String area = areas.get(index(week, "area", areas.size()));
        int inserted = jdbc.update("""
                INSERT INTO weekly_challenges (week_start, seed, start_quarter, last_quarter, initial_capital, settings,
                    area_code, area_name, district_code, service_code, service_name, geom, area_m2, event_area_type,
                    challenge_owner_stats, mission_code, content_version_id)
                SELECT ?, ?, ?, ?, ?, ?::jsonb, a.area_code, a.name, a.district_code, i.service_code, i.name,
                       CASE WHEN ST_Contains(a.geom, a.centroid) THEN a.centroid ELSE ST_PointOnSurface(a.geom) END,
                       a.area_m2, coalesce(to_jsonb(a.area_type_name), 'null'::jsonb), ?::jsonb, ?, require_content_version_id()
                FROM trade_areas a CROSS JOIN service_industries i WHERE a.area_code = ? AND i.service_code = ?
                ON CONFLICT (week_start) DO NOTHING
                """, week, seed, start, start, settings.get("initialCapital").longValue(), games.encode(settings),
                games.encode(owner), Mission.AREA_TOP3.name(), area, service);
        if (inserted != 0) snapshot(week, start, area, service);
    }

    private void snapshot(LocalDate week, String start, String area, String service) {
        var jdbc = games.jdbc();
        jdbc.update("""
                INSERT INTO weekly_data_pins (week_start, source, version_id)
                SELECT ?, source, id FROM data_versions WHERE status = 'ACTIVE'
                  AND source NOT IN ('sbiz-stores-csv', 'seoul-area-meta', 'seoul-area-shapes')
                """, week);
        for (String code : mapping.smallCodes(service)) {
            jdbc.update("""
                    INSERT INTO weekly_rivals (week_start, sbiz_store_id, service_code, geom)
                    SELECT w.week_start, s.store_id, w.service_code, s.geom FROM weekly_challenges w
                    JOIN stores s ON s.small_code = ?
                    WHERE w.week_start = ?
                      AND s.geom && ST_Envelope(ST_Buffer(w.geom::geography, 300)::geometry)
                      AND ST_DWithin(s.geom::geography, w.geom::geography, 300)
                    """, code, week);
        }
        jdbc.update("""
                INSERT INTO weekly_district_averages (week_start, quarter, average_sales)
                SELECT w.week_start, s.quarter, (sum(s.sales_amount) / nullif(sum(t.store_count), 0))::bigint
                FROM weekly_challenges w JOIN trade_areas a ON a.district_code = w.district_code
                JOIN area_sales_q s ON s.area_code = a.area_code AND s.service_code = w.service_code
                JOIN area_stores_q t ON t.area_code = s.area_code AND t.quarter = s.quarter AND t.service_code = s.service_code
                WHERE w.week_start = ?
                  AND EXISTS (SELECT 1 FROM weekly_data_pins p WHERE p.week_start = w.week_start AND p.version_id = s.version_id)
                  AND EXISTS (SELECT 1 FROM weekly_data_pins p WHERE p.week_start = w.week_start AND p.version_id = t.version_id)
                GROUP BY w.week_start, s.quarter
                """, week);
        // 임의 지정: 고정 자료로 계산 가능한 마지막 연속 분기까지만 운영한다.
        var quarters = Set.copyOf(jdbc.queryForList("""
                SELECT q.quarter FROM area_sales_q q JOIN weekly_data_pins p ON p.version_id = q.version_id
                WHERE p.week_start = ? AND q.area_code = ? AND q.service_code = ? AND q.sales_amount IS NOT NULL
                UNION SELECT quarter FROM weekly_district_averages WHERE week_start = ? AND average_sales IS NOT NULL
                """, String.class, week, area, service, week));
        int offset = 0;
        while (quarters.contains(GameRepository.quarter(start, offset + 1))) offset++;
        Mission mission = choose(missionCandidates(offset + 1), week, "mission");
        jdbc.update("UPDATE weekly_challenges SET last_quarter = ?, mission_code = ? WHERE week_start = ?",
                GameRepository.quarter(start, offset), mission.name(), week);
    }

    static Mission[] missionCandidates(int quarters) {
        return java.util.Arrays.stream(Mission.values()).filter(mission -> quarters >= switch (mission) {
            case SURVIVE_3Y, BLACK_4 -> mission.target;
            // 기본 확장 사건은 6분기 결산 이후에 나올 수 있다. 마지막 분기에는 사건 선택이 없다.
            case SECOND_SHOP -> 7;
            case PROFIT_100M, AREA_TOP3 -> 1;
        }).toArray(Mission[]::new);
    }

    static GameException unavailable() {
        return new GameException(503, "WEEKLY_UNAVAILABLE", "주간 도전 자료를 준비하고 있어요.");
    }

    private static <T> T choose(T[] options, LocalDate week, String label) {
        return options[index(week, label, options.length)];
    }

    private static int index(LocalDate week, String label, int size) {
        return (int) Math.floorMod(hash(week, label), (long) size);
    }

    private static long hash(LocalDate week, String label) {
        try {
            return ByteBuffer.wrap(MessageDigest.getInstance("SHA-256")
                    .digest((week + ":" + label).getBytes(StandardCharsets.UTF_8))).getLong();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256을 읽을 수 없습니다.", error);
        }
    }
}
