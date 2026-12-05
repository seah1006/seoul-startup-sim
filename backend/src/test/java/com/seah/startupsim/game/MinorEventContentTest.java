package com.seah.startupsim.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** V14_1 작은 사건 콘텐츠: 검증기 통과, 개수, 체인, 효과 범위, DATA 결측, 초반 후보 수를 실제 마이그레이션으로 확인한다. */
@Testcontainers
class MinorEventContentTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));
    private static final List<String> SERVICES = List.of("CS100001", "CS100002", "CS100003", "CS100004", "CS100005",
            "CS100006", "CS100007", "CS100008", "CS100009", "CS100010");
    private static final Pattern FLAG = Pattern.compile("flag\\.(MI_F_[A-Z0-9_]+)");
    private static final Pattern SINCE = Pattern.compile("history\\.quartersSince\\.([A-Z0-9_]+)");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final EventDefinitionValidator VALIDATOR = new EventDefinitionValidator();
    private static final EventEngine ENGINE = new EventEngine(null, null, null, null, null, JSON);
    private static List<EventDefinitionRepository.Definition> minors;
    private static int minorRows;
    private static long unplayed;
    private static long settled;
    private static JdbcTemplate jdbc;
    private static final java.time.LocalDate LEGACY_WEEK = java.time.LocalDate.of(2026, 11, 30);
    private static long legacyWeeklyGame;
    private static String legacyGameState;
    private static String legacyTurnState;
    private static ContentVersions.Snapshot v16Playable;
    private static List<Long> legacyGames;

    /** 앱 기동과 같은 부트스트랩을 새 인스턴스(캐시 없음)로 만든다. 호출할 때마다 "재기동"이다. */
    private static ContentBootstrap bootstrap() {
        var definitions = new EventDefinitionRepository(jdbc, JSON, VALIDATOR);
        return new ContentBootstrap(new ContentVersions(jdbc, JSON, definitions), jdbc,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
    }

    @BeforeAll
    static void migrate() {
        var flyway = Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())
                .locations("classpath:db/migration");
        flyway.target("13").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()));
        seedLegacyRecord();
        flyway.target("14.2").load().migrate();
        seedPostV14Records();
        flyway.target("14.3").load().migrate();
        seedBeforeV15();
        flyway.target("15").load().migrate();
        // V15 백필을 실제로 적용한 뒤 현재 복사 경로에 필요한 스키마를 적용한다.
        flyway.target("16").load().migrate();
        seedV16Week();
        var definitions = new EventDefinitionRepository(jdbc, JSON, VALIDATOR);
        v16Playable = new ContentVersions.Snapshot(definitions.turningPoints(), definitions.reactions(), definitions.moments());
        legacyGameState = gameState(legacyWeeklyGame);
        legacyTurnState = turnState(legacyWeeklyGame);
        flyway.target("17").load().migrate();
        // V17은 테이블·컬럼만 만든다. 고정은 기동 부트스트랩이 한다.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM games WHERE content_version_id IS NOT NULL", Integer.class)).isZero();
        legacyGames = jdbc.queryForList("SELECT id FROM games ORDER BY id", Long.class);
        var pinned = bootstrap().run();
        assertThat(pinned.pinnedGames()).isEqualTo(legacyGames.size());
        assertThat(pinned.pinnedWeeks()).isEqualTo(1);
        minorRows = jdbc.queryForObject("SELECT count(*) FROM turning_points WHERE tier = 'MINOR'", Integer.class);
        // 저장소는 검증기를 통과한 정의만 돌려준다. 하나라도 빠지면 아래 개수 비교가 실패한다.
        minors = new EventDefinitionRepository(jdbc, JSON, VALIDATOR).turningPoints().stream()
                .filter(point -> EventEngine.tier(point).equals("MINOR")).toList();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM turning_points WHERE tier = 'MAJOR'", Integer.class))
                .isEqualTo(12);
    }

    private static void seedV16Week() {
        jdbc.update("""
                INSERT INTO weekly_challenges (week_start, seed, start_quarter, last_quarter, initial_capital, settings,
                    area_code, area_name, service_code, service_name, geom, event_area_type, challenge_owner_stats, mission_code)
                VALUES (?, 123, '20231', '20234', 50000000, '{"initialCapital":50000000}',
                    'UPGRADE', '이전 상권', 'CS100010', '업종', ST_SetSRID(ST_MakePoint(127,38),4326),
                    '"골목상권"', '{}', 'AREA_TOP3')
                """, LEGACY_WEEK);
        long player = jdbc.queryForObject("SELECT user_id FROM games WHERE id = ?", Long.class, unplayed);
        legacyWeeklyGame = seedV14Game(player);
        seedSettlement(legacyWeeklyGame);
        jdbc.update("""
                UPDATE games SET status = 'PLAYING', ending_type = NULL, weekly_of = ?, weekly_market_of = ? WHERE id = ?
                """, LEGACY_WEEK, LEGACY_WEEK, legacyWeeklyGame);
    }

    private static String gameState(long id) {
        return jdbc.queryForObject("SELECT (to_jsonb(g) - 'content_version_id')::text FROM games g WHERE id = ?", String.class, id);
    }

    private static String turnState(long id) {
        return jdbc.queryForObject("SELECT to_jsonb(t)::text FROM turn_results t WHERE game_id = ?", String.class, id);
    }

    @Test
    void v17BootstrapPinsV16GamesAndWeeklyConditionsAndRepublishesOnlyChangedContent() throws Exception {
        long initial = jdbc.queryForObject("SELECT min(id) FROM content_versions", Long.class);
        assertThat(pinnedVersions(legacyGames)).containsExactly(initial);
        assertThat(jdbc.queryForObject("SELECT content_version_id FROM weekly_challenges WHERE week_start = ?", Long.class, LEGACY_WEEK))
                .isEqualTo(initial);
        assertThat(gameState(legacyWeeklyGame)).isEqualTo(legacyGameState);
        assertThat(turnState(legacyWeeklyGame)).isEqualTo(legacyTurnState);
        var definitions = new EventDefinitionRepository(jdbc, JSON, VALIDATOR);
        var content = new ContentVersions(jdbc, JSON, definitions).get(initial);
        assertThat(content).isEqualTo(v16Playable);
        var stats = Map.of("cooking", 42, "service", 42, "management", 42, "marketing", 42, "stamina", 42, "network", 42);
        var context = new GameContext(legacyWeeklyGame, 1, 123, 1, "20232", null);
        var input = new HashMap<String, Object>();
        input.put("quartersOperated", 2);
        assertThat(ENGINE.judge(context, new HashMap<>(input), stats, content.turningPoints()))
                .isEqualTo(ENGINE.judge(context, new HashMap<>(input), stats, v16Playable.turningPoints()));

        // 재기동: 라이브 내용이 같으면 새 버전을 만들지 않는다.
        int versionsBefore = versionCount();
        var restarted = bootstrap().run();
        assertThat(restarted.latestVersion()).isEqualTo(jdbc.queryForObject("SELECT max(id) FROM content_versions", Long.class));
        assertThat(restarted.pinnedGames()).isZero();
        assertThat(versionCount()).isEqualTo(versionsBefore);

        // SQL 마이그레이션처럼 라이브 테이블을 바꾼 뒤 두 인스턴스가 동시에 기동하면 새 버전은 정확히 1개다.
        String code = jdbc.queryForObject("SELECT min(code) FROM reaction_templates WHERE enabled", String.class);
        String body = jdbc.queryForObject("SELECT body FROM reaction_templates WHERE code = ?", String.class, code);
        jdbc.update("UPDATE reaction_templates SET body = body || ' (SQL 수정)' WHERE code = ?", code);
        try {
            var start = new java.util.concurrent.CountDownLatch(1);
            var results = new ArrayList<java.util.concurrent.Future<ContentBootstrap.Result>>();
            try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                for (int index = 0; index < 2; index++) {
                    results.add(executor.submit(() -> {
                        start.await();
                        return bootstrap().run();
                    }));
                }
                start.countDown();
                long latest = results.getFirst().get(30, java.util.concurrent.TimeUnit.SECONDS).latestVersion();
                assertThat(results.getLast().get(30, java.util.concurrent.TimeUnit.SECONDS).latestVersion()).isEqualTo(latest);
                assertThat(versionCount()).isEqualTo(versionsBefore + 1);
                assertThat(latest).isGreaterThan(initial);
                var republished = bootstrap().run();
                assertThat(republished.latestVersion()).isEqualTo(latest);
                assertThat(new ContentVersions(jdbc, JSON, definitions).get(latest).reactions())
                        .anyMatch(reaction -> reaction.data().get("text").asString().endsWith("(SQL 수정)"));
                // 기존 게임 고정은 그대로이고, 남은 NULL 행은 최신이 아니라 첫 버전에 고정된다.
                assertThat(pinnedVersions(legacyGames)).containsExactly(initial);
                jdbc.update("UPDATE games SET content_version_id = NULL WHERE id = ?", legacyWeeklyGame);
                assertThat(bootstrap().run().pinnedGames()).isEqualTo(1);
                assertThat(pinnedVersions(List.of(legacyWeeklyGame))).containsExactly(initial);
                assertThat(versionCount()).isEqualTo(versionsBefore + 1);
            }
        } finally {
            jdbc.update("UPDATE reaction_templates SET body = ? WHERE code = ?", body, code);
        }
    }

    private static int versionCount() {
        return jdbc.queryForObject("SELECT count(*) FROM content_versions", Integer.class);
    }

    private static List<Long> pinnedVersions(List<Long> games) {
        String ids = String.join(",", games.stream().map(String::valueOf).toList());
        return jdbc.queryForList("SELECT DISTINCT content_version_id FROM games WHERE id IN (" + ids + ")", Long.class);
    }

    private static void seedLegacyRecord() {
        long user = jdbc.queryForObject("INSERT INTO users (nickname) VALUES ('테스트') RETURNING id", Long.class);
        jdbc.update("""
                INSERT INTO games (id, user_id, seed, start_quarter, last_quarter, cash, initial_capital, settings)
                VALUES (1001, ?, 1, '20231', '20231', 0, 1, '{}'),
                       (1002, ?, 1, '20231', '20231', 0, 1, '{}'),
                       (1003, ?, 1, '20231', '20231', 0, 1, '{"event.minor.enabled":false}')
                """, user, user, user);
        seedRecord(1001, "2000-01-01");
    }

    private static void seedPostV14Records() {
        seedRecord(1002, "2100-01-01");
        seedRecord(1003, "2000-01-01"); // 설정 스냅샷은 비활성 값도 키 존재로 구분한다.
        jdbc.update("UPDATE game_records SET mission_code = 'SECOND_SHOP', mission_achieved = true, mission_achieved_turn = 3 WHERE game_id = 1003");
    }

    private static void seedRecord(long id, String endedAt) {
        jdbc.update("""
                INSERT INTO game_records (game_id, user_id, nickname, ending_type, survived_quarters, total_profit,
                    best_quarter_profit, shop_count, area_code, area_name, service_code, service_name, shop_name,
                    owner_name, ended_at, ranking_date)
                SELECT id, user_id, '테스트', 'CLOSED', 1, 0, 0, 1, 'A', '상권', 'CS100010', '업종', '가게', '사장', ?::date, ?::date
                FROM games WHERE id = ?
                """, endedAt, endedAt, id);
    }

    private static void seedBeforeV15() {
        long user = jdbc.queryForObject("INSERT INTO users (nickname) VALUES ('이전 사용자') RETURNING id", Long.class);
        long version = jdbc.queryForObject("INSERT INTO data_versions (source, status) VALUES ('migration-fixture', 'ACTIVE') RETURNING id", Long.class);
        jdbc.update("""
                INSERT INTO trade_areas (area_code, name, area_type_name, geom, centroid, version_id)
                VALUES ('UPGRADE', '이전 상권', '골목상권',
                        ST_Multi(ST_GeomFromText('POLYGON((126 37,128 37,128 39,126 39,126 37))',4326)),
                        ST_SetSRID(ST_MakePoint(127,38),4326), ?)
                """, version);
        unplayed = seedV14Game(user);
        settled = seedV14Game(user);
        seedSettlement(settled);
        seedRecord(settled, "2026-12-01");
    }

    private static void seedSettlement(long id) {
        jdbc.update("""
                INSERT INTO turn_results (game_id, turn, market_size, share, revenue, visitors,
                    cost, profit, area_rank, stat_changes, response)
                VALUES (?, 0, 1000, 0.1, 100, 10, 50, 50, 1, '[]', '{}')
                """, id);
        jdbc.update("UPDATE games SET current_turn = 1, status = 'ENDED', ending_type = 'CLOSED' WHERE id = ?", id);
    }

    private static long seedV14Game(long user) {
        long id = jdbc.queryForObject("""
                INSERT INTO games (user_id, seed, start_quarter, last_quarter, cash, initial_capital, settings)
                VALUES (?, 123, '20231', '20234', 50000000, 50000000, '{"initialCapital":50000000}') RETURNING id
                """, Long.class, user);
        jdbc.update("""
                INSERT INTO owners (game_id, name, background, cooking, service, management, marketing,
                    stamina, network, focus_stat_1)
                VALUES (?, '사장', 'LOCAL', 12, 22, 32, 42, 52, 62, 'service')
                """, id);
        jdbc.update("""
                INSERT INTO shops (game_id, area_code, area_name, service_code, service_name, name, geom, capital)
                VALUES (?, 'UPGRADE', '이전 상권', 'CS100010', '업종', '가게', ST_SetSRID(ST_MakePoint(127,38),4326), 50000000)
                """, id);
        return id;
    }

    @Test
    void v15BackfillsOnlyGamesThatHaveNotSettled() {
        var repository = new GameRepository(jdbc, JSON);
        var challenges = new ChallengeService(repository, new ChallengeCopy(repository));
        var records = new GameRecordRepository(jdbc);
        var originalOwner = jdbc.queryForObject("SELECT user_id FROM games WHERE id = ?", Long.class, unplayed);
        var starter = repository.owner(unplayed);
        assertThat(jdbc.queryForObject("SELECT event_area_type #>> '{}' FROM shops WHERE game_id = ?", String.class, unplayed))
                .isEqualTo("골목상권");
        assertThat(jdbc.queryForObject("SELECT event_area_type FROM shops WHERE game_id = ?", String.class, settled)).isNull();
        assertThat(challenges.preview(settled).replayable()).isFalse();
        assertThat(records.summary(settled).challengeable()).isFalse();
        assertThatThrownBy(() -> challenges.create(settled, originalOwner, "old-settled", null, null))
                .isInstanceOfSatisfying(GameException.class, error -> {
                    assertThat(error.status).isEqualTo(409);
                    assertThat(error.code).isEqualTo("CHALLENGE_UNAVAILABLE");
                });

        // V15 적용 뒤 정산과 능력치 변화를 겪고 종료해도, 도전은 마이그레이션 당시 시작값을 쓴다.
        jdbc.update("UPDATE owners SET cooking = 99 WHERE game_id = ?", unplayed);
        seedSettlement(unplayed);
        records.insert(unplayed, "CLOSED", null, java.time.Instant.parse("2026-12-02T00:00:00Z"));
        assertThat(challenges.preview(unplayed).replayable()).isTrue();
        assertThat(records.summary(unplayed).challengeable()).isTrue();
        var replay = challenges.create(unplayed, originalOwner, "old-unplayed", null, null);
        assertThat(replay.owner()).isEqualTo(starter);
        assertThat(jdbc.queryForObject("SELECT event_area_type #>> '{}' FROM shops WHERE game_id = ?", String.class, replay.gameId()))
                .isEqualTo("골목상권");
    }

    @Test
    void upgradesOnlyRecordsEndedBeforeMissions() {
        assertThat(jdbc.queryForObject("SELECT mission_code FROM game_records WHERE game_id = 1001", String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT mission_code FROM game_records WHERE game_id = 1002", String.class)).isEqualTo("SURVIVE_3Y");
        assertThat(jdbc.queryForObject("SELECT mission_code FROM game_records WHERE game_id = 1003", String.class)).isEqualTo("SECOND_SHOP");
    }

    @Test
    void everyStorySeedPassesValidator() {
        var rows = new EventDefinitionRepository(jdbc, JSON, VALIDATOR).raw(EventDefinitionRepository.Kind.TURNING_POINT)
                .stream().filter(row -> row.data().get("source").asString().equals("STORY")).toList();
        assertThat(rows).isNotEmpty();
        rows.forEach(row -> VALIDATOR.turningPoint(row.data()));
    }

    @Test
    void storyRejectsDataTokensInEveryTextField() {
        var raw = new EventDefinitionRepository(jdbc, JSON, VALIDATOR).raw(EventDefinitionRepository.Kind.TURNING_POINT);
        var story = raw.stream().filter(row -> row.code().equals("RENT_HIKE")).findFirst().orElseThrow().data();
        for (String field : List.of("title", "description", "label", "successText", "failText")) {
            var node = (tools.jackson.databind.node.ObjectNode) story.deepCopy();
            boolean topLevel = field.equals("title") || field.equals("description");
            var target = topLevel ? node : (tools.jackson.databind.node.ObjectNode) node.get("options").get(0);
            target.put(field, topLevel ? "{area.quarterLabel}" : "{area.openings}");
            assertThatThrownBy(() -> VALIDATOR.turningPoint(node)).isInstanceOf(GameException.class)
                    .hasMessageStartingWith((topLevel ? "" : "options[0].") + field + ":");
        }
    }

    @Test
    void everyMinorDefinitionPassesValidator() {
        assertThat(minors).hasSize(minorRows);
        for (var point : minors) {
            VALIDATOR.turningPoint(point.data());
        }
    }

    @Test
    void countsCodesAndChains() {
        var story = minors.stream().filter(point -> EventEngine.source(point).equals("STORY")).toList();
        var data = minors.stream().filter(point -> EventEngine.source(point).equals("DATA")).toList();
        var followUps = story.stream().filter(point -> FLAG.matcher(point.data().get("conditionExpr").toString()).find()).toList();
        assertThat(story).allMatch(point -> point.code().startsWith("MI_"));
        assertThat(data).allMatch(point -> point.code().startsWith("MD_"));
        assertThat(story.size() - followUps.size()).isGreaterThanOrEqualTo(24);
        assertThat(followUps).hasSizeGreaterThanOrEqualTo(6);
        assertThat(data).hasSize(9);

        Map<String, Set<String>> setters = new HashMap<>();
        for (var point : minors) {
            for (JsonNode option : point.data().get("options")) {
                for (String key : List.of("onSuccess", "onFail")) {
                    for (JsonNode effect : option.get(key)) {
                        if (effect.get("type").asString().equals("FLAG") && effect.get("value").booleanValue()) {
                            setters.computeIfAbsent(effect.get("flag").asString(), flag -> new HashSet<>()).add(point.code());
                        }
                    }
                }
            }
        }
        for (var point : followUps) {
            String condition = point.data().get("conditionExpr").toString();
            Matcher flag = FLAG.matcher(condition);
            Matcher since = SINCE.matcher(condition);
            assertThat(flag.find() && since.find()).as(point.code()).isTrue();
            assertThat(setters.get(flag.group(1))).as(point.code()).containsExactly(since.group(1));
            assertThat(point.data().get("maxFires").intValue()).as(point.code()).isEqualTo(1);
            assertThat(point.data().get("priority").intValue()).as(point.code()).isGreaterThan(50);
        }
    }

    @Test
    void reviewFixesKeepCreditCopyInSyncAndChargeForTwoSafeOptions() {
        var credit = minor("MI_CREDIT_TAB").data();
        assertThat(credit.get("description").asString()).doesNotContain("80만");
        assertThat(credit.get("options").get(0).get("onSuccess").get(0).get("amount").longValue()).isEqualTo(-200_000);
        assertThat(credit.get("options").get(1).get("onSuccess").get(0).get("amount").longValue()).isEqualTo(-125_000);
        assertThat(credit.get("options").get(1).get("label").asString()).doesNotContain("절반");
        var dinner = minor("MI_OFFICE_DINNER").data().get("options").get(2);
        var traffic = minor("MD_FOOT_TRAFFIC_DOWN").data().get("options").get(1);
        assertThat(VALIDATOR.effects(dinner.get("onSuccess"), false, "onSuccess"))
                .contains(new EventDsl.Stat("network", -1), new EventDsl.Stat("stamina", 1));
        assertThat(VALIDATOR.effects(traffic.get("onSuccess"), false, "onSuccess"))
                .contains(new EventDsl.Cash(-125_000, "단골 서비스 준비비"), new EventDsl.Stat("service", 1));
    }

    private static EventDefinitionRepository.Definition minor(String code) {
        return minors.stream().filter(point -> point.code().equals(code)).findFirst().orElseThrow();
    }

    @Test
    void effectsStaySmall() {
        for (var point : minors) {
            for (JsonNode option : point.data().get("options")) {
                for (String key : List.of("onSuccess", "onFail")) {
                    for (JsonNode effect : option.get(key)) {
                        String where = point.code() + "." + key;
                        switch (effect.get("type").asString()) {
                            case "CASH" -> assertThat(Math.abs(effect.get("amount").longValue())).as(where)
                                    .isBetween(125_000L, 1_250_000L);
                            case "STAT" -> assertThat(Math.abs(effect.get("delta").intValue())).as(where).isBetween(1, 3);
                            case "MODIFIER" -> {
                                assertThat(effect.get("quarters").intValue()).as(where).isBetween(1, 3);
                                if (effect.get("mode").asString().equals("MULTIPLY")) {
                                    assertThat(effect.get("value").doubleValue()).as(where).isBetween(0.85, 1.15);
                                }
                            }
                            case "FLAG" -> {}
                            default -> throw new AssertionError(where + ": 작은 사건에 허용하지 않는 효과");
                        }
                    }
                }
            }
        }
    }

    @Test
    void dataEventsNeedRealValuesAndRenderThem() {
        Shop shop = new Shop("A", "가상 상권", "D", "CS100010", "커피-음료", "작은 가게", 0, 0, 0, 1);
        Map<String, Object> actual = new HashMap<>(Map.of("area.quarterLabel", "2023년 2분기",
                "area.salesChangePct", -12.4, "area.storeChange", -1, "area.openings", 2, "area.closings", 3,
                "area.floatingPopChangePct", 9.1));
        for (var point : minors) {
            JsonNode condition = point.data().get("conditionExpr");
            if (EventEngine.source(point).equals("DATA")) {
                assertThat(condition.toString()).as(point.code()).contains("\"area.");
                Map<String, Object> missing = early("CS100010", 2);
                assertThat(VALIDATOR.condition(condition, EventDefinitionValidator.Scope.TURNING_POINT).matches(missing))
                        .as(point.code()).isFalse();
            }
            List<String> texts = new ArrayList<>(List.of(point.data().get("title").asString(),
                    point.data().get("description").asString()));
            for (JsonNode option : point.data().get("options")) {
                texts.add(option.get("label").asString());
                texts.add(option.get("successText").asString());
                texts.add(option.get("failText").asString());
            }
            for (String text : texts) {
                String rendered = EventText.render(text, shop, actual);
                assertThat(rendered).as(point.code()).doesNotContain("{", "}", "자료 없음");
            }
            assertThat(point.data().get("description").asString().codePointCount(0,
                    point.data().get("description").asString().length())).as(point.code()).isBetween(60, 170);
        }
    }

    @Test
    void earlyQuartersAlwaysHaveSeveralStoryCandidates() {
        for (String service : SERVICES) {
            for (int quarter = 1; quarter <= 4; quarter++) {
                Map<String, Object> variables = early(service, quarter);
                long eligible = minors.stream()
                        .filter(point -> EventEngine.source(point).equals("STORY"))
                        .filter(point -> point.data().get("minTurn").intValue() <= 1)
                        .filter(point -> {
                            EventContextFactory.defaults(point.data().get("conditionExpr"), variables);
                            return VALIDATOR.condition(point.data().get("conditionExpr"),
                                    EventDefinitionValidator.Scope.TURNING_POINT).matches(variables);
                        }).count();
                assertThat(eligible).as(service + " Q" + quarter).isGreaterThanOrEqualTo(8);
            }
        }
    }

    @Test
    void pickerSpreadsStoriesAndPrefersDueFollowUp() {
        Map<String, Double> settings = Map.of("event.minor.enabled", 1d, "event.minor.rate", 1d,
                "event.minor.dataFirst", 1d, "event.minor.dataMax", 4d);
        Map<String, Integer> stats = Map.of("cooking", 40, "service", 40, "management", 40, "marketing", 40,
                "stamina", 40, "network", 40);
        Set<String> picked = new HashSet<>();
        for (String service : SERVICES) {
            for (long seed = 1; seed <= 30; seed++) {
                var point = ENGINE.pickMinor(new GameContext(1, 1, seed, 1, "20232", null), early(service, 2), stats,
                        minors, settings);
                assertThat(point).as(service + " seed " + seed).isNotNull();
                assertThat(EventEngine.source(point)).isEqualTo("STORY");
                picked.add(point.code());
            }
        }
        assertThat(picked).hasSizeGreaterThanOrEqualTo(15);

        Map<String, Object> due = early("CS100009", 1);
        due.put("quartersOperated", 5);
        due.put("flag.MI_F_CREDIT_OPEN", true);
        due.put("history.timesFired.MI_CREDIT_TAB", 1);
        due.put("history.quartersSince.MI_CREDIT_TAB", 2);
        assertThat(ENGINE.pickMinor(new GameContext(1, 1, 7, 4, "20241", null), due, stats, minors, settings).code())
                .isEqualTo("MI_CREDIT_RETURN");

        Map<String, Object> slump = early("CS100009", 1);
        slump.put("area.salesChangePct", -15.0);
        assertThat(ENGINE.pickMinor(new GameContext(1, 1, 7, 1, "20241", null), slump, stats, minors, settings).code())
                .isEqualTo("MD_SALES_SLUMP");
    }

    /** 2분기째(turn 1) 표준 정책 게임의 조건 변수. DATA 변수는 넣지 않는다(결측). */
    private static Map<String, Object> early(String service, int quarterOfYear) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String stat : List.of("cooking", "service", "management", "marketing", "stamina", "network")) {
            values.put("stat." + stat, 40);
        }
        values.put("quartersOperated", 2);
        values.put("negativeQuarters", 0);
        values.put("quarterOfYear", quarterOfYear);
        values.put("cash", 30_000_000L);
        values.put("cumulativeProfit", 2_000_000L);
        values.put("lastProfit", 1_000_000L);
        values.put("staff", 2);
        values.put("openHours", 11);
        values.put("marketingBudget", 500_000L);
        values.put("priceLevel", "NORMAL");
        values.put("serviceCode", service);
        values.put("industryCategory", "FOOD");
        values.put("shopCount", 1);
        values.put("area.quarterLabel", "2023년 2분기");
        return values;
    }
}
