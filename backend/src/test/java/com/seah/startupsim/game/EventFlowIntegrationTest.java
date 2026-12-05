package com.seah.startupsim.game;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** V8 시드 콘텐츠를 켠 상태에서 8분기 재현성, 반응·순간 형식, 정의 추가에 대한 판정 불변을 검증한다. */
@Testcontainers
@SpringBootTest
class EventFlowIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));
    private static final String GOLDEN = "game/events-on-eight-quarters.json";
    private static final List<String> QUARTERS = List.of("20231", "20232", "20233", "20234", "20241", "20242",
            "20243", "20244", "20251");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    /** 골든 한 분기: 게임 ID처럼 실행마다 달라지는 값은 넣지 않는다. */
    record Quarter(QuarterOutcome result, String turningPoint, List<Integer> successRates, String chosen,
            Boolean success, String resultText, List<EventEffectService.EffectView> effects, long cash,
            long version, int shopCount, Map<String, Integer> stats) {}

    @Autowired JdbcTemplate jdbc;
    @Autowired GuestAuth auth;
    @Autowired GameService games;
    @Autowired GameRepository repository;
    @Autowired AdvanceService advance;
    @Autowired TurningPointService points;
    @Autowired ChallengeService challenges;
    @Autowired EndingService ending;
    @Autowired GameRecordRepository records;
    @Autowired EventDefinitionRepository definitions;
    @Autowired EventDefinitionValidator validator;
    @Autowired ContentVersions versions;
    @Autowired WeeklyService weekly;
    @Autowired org.springframework.web.context.WebApplicationContext webContext;
    @Autowired ObjectMapper json;
    @Autowired EventContextFactory eventContexts;
    long user;

    @BeforeEach
    void fixture() {
        jdbc.execute("TRUNCATE users, trade_areas, data_versions, stores CASCADE");
        // 8분기 골든은 V10 밸런스 조정 전 설정으로 만들었다. 엔진 재현성 검증을 밸런스 값과 분리한다.
        GoldenSettings.pin(jdbc, json);
        // 같은 이유로 이벤트 정의도 V8 시드 그대로 되돌린다(V12 빈도 조정·반응 조사 문법과 분리).
        GoldenEvents.pin(jdbc);
        versions.publish();
        user = auth.create().userId();
        jdbc.update("INSERT INTO data_versions (id, source, status) VALUES (100, 'fixture', 'ACTIVE')");
        jdbc.update("""
                INSERT INTO trade_areas (area_code, name, district_code, geom, centroid, version_id, area_m2, area_type_name)
                VALUES ('A', '테스트 상권', '11440',
                    ST_Multi(ST_GeomFromText('POLYGON((126 37,128 37,128 39,126 39,126 37))',4326)),
                    ST_SetSRID(ST_MakePoint(127,38),4326), 100, 1000000, '골목상권')
                """);
        for (int index = 0; index < QUARTERS.size(); index++) {
            jdbc.update("""
                    INSERT INTO area_sales_q (quarter, area_code, service_code, sales_amount, version_id)
                    VALUES (?, 'A', 'CS100010', ?, 100)
                    """, QUARTERS.get(index), 900000000L + index * 60000000L);
            jdbc.update("""
                    INSERT INTO area_stores_q (quarter, area_code, service_code, store_count, franchise_count,
                                               opening_count, closing_count, opening_rate, closing_rate, version_id)
                    VALUES (?, 'A', 'CS100010', ?, 2, ?, ?, ?, ?, 100)
                    """, QUARTERS.get(index), 10 + index % 3, 1 + index % 3, index % 2, 10 + index, 5 + index * 2);
        }
        jdbc.update("""
                INSERT INTO stores (store_id, name, small_code, geom, snapshot, version_id)
                VALUES ('S', '실제사실표시상호', 'I21201', ST_SetSRID(ST_MakePoint(127,38),4326), '20231', 100)
                """);
    }

    private long game(long seed) {
        long id = games.create(user, new GameTypes.Create("사장", GameTypes.Background.OFFICE_WORKER, "c1", seed,
                List.of("service"), "20231")).gameId();
        games.shop(id, user, new GameTypes.Shop("A", "CS100010", 127, 38, "가상 가게"));
        return id;
    }

    /** 같은 시드·같은 선택 규칙(분기 번호로 선택지 순번 결정)으로 8분기를 진행한다. */
    private List<Quarter> play(long id, String prefix) {
        return play(id, user, prefix);
    }

    private List<Quarter> play(long id, long player, String prefix) {
        List<Quarter> quarters = new ArrayList<>();
        for (int turn = repository.state(id, player).currentTurn(); turn < 8; turn++) {
            var state = repository.state(id, player);
            games.decision(id, player, turn, new GameTypes.Decision(turn % 3 == 0 ? GameTypes.Price.HIGH : GameTypes.Price.NORMAL,
                    9 + turn % 5, 2, 1000000L * (turn % 4), GameTypes.Activity.values()[turn % 4]));
            var settled = advance.advance(id, player, prefix + "-advance-" + turn, state.version());
            var view = points.view(id, player);
            if (view == null) {
                quarters.add(new Quarter(settled.result(), null, null, null, null, null, null,
                        settled.game().cash(), settled.game().version(), shopCount(id), settled.game().owner().stats()));
                continue;
            }
            var option = view.options().get(turn % view.options().size());
            var chosen = points.choose(id, player, prefix + "-choice-" + turn, option.optionId());
            quarters.add(new Quarter(settled.result(), view.code(),
                    view.options().stream().map(TurningPointService.OptionView::successRatePct).toList(), option.label(),
                    chosen.success(), chosen.resultText(), chosen.effects(), chosen.game().cash(),
                    chosen.game().version(), shopCount(id), chosen.game().owner().stats()));
        }
        return quarters;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    @DisplayName("원본과 도전은 라이브 점포·설정 변경 뒤에도 동일한 8분기 결산·사건·엔딩을 기록한다")
    void challengeReplaysOriginal() throws Exception {
        long original = game(20261118);
        var start = repository.state(original, user);
        var initialRivals = initialRivals(original);
        assertFalse(initialRivals.isEmpty());
        var originalTurns = play(original, "original");
        assertTrue(originalTurns.stream().anyMatch(q -> q.turningPoint() != null));
        ending.sell(original, user, "sale", repository.state(original, user).version());

        var disabled = definitions.turningPoints().stream().filter(p -> p.code().equals(originalTurns.stream()
                .map(Quarter::turningPoint).filter(java.util.Objects::nonNull).findFirst().orElseThrow())).findFirst().orElseThrow();
        editPublishedContent(disabled, otherMajor(disabled));
        jdbc.update("DELETE FROM stores");
        jdbc.update("UPDATE game_settings SET value = '42'::jsonb WHERE key = 'initialCapital'");
        jdbc.update("UPDATE trade_areas SET area_type_name = '관광특구' WHERE area_code = 'A'");
        jdbc.update("UPDATE service_industries SET category = 'SERVICE' WHERE service_code = 'CS100010'");
        // 원본의 초기 경쟁점이 진행 중 닫힌 경우에도 도전은 열린 상태에서 시작한다.
        jdbc.update("UPDATE rivals SET closed_turn = 7 WHERE game_id = ? AND opened_turn = 0", original);
        long challenger = auth.create().userId();
        var challenge = challenges.create(original, challenger, "replay", null, " ");
        long id = challenge.gameId();
        assertEquals(challenger, jdbc.queryForObject("SELECT user_id FROM games WHERE id = ?", Long.class, id));
        assertEquals(start.owner(), challenge.owner());
        assertEquals(start.shop(), challenge.shop());
        assertEquals(start.cash(), challenge.cash());
        assertEquals(start.currentTurn(), challenge.currentTurn());
        assertEquals(start.version(), challenge.version());
        assertEquals(start.mission(), challenge.mission());
        assertEquals(start.startQuarter(), challenge.startQuarter());
        assertEquals(start.lastQuarter(), challenge.lastQuarter());
        assertEquals(repository.game(original, user, false).seed(), repository.game(id, challenger, false).seed());
        assertEquals(repository.game(original, user, false).settings(), repository.game(id, challenger, false).settings());
        assertEquals(contentVersion(original), contentVersion(id));
        assertEquals(initialRivals, initialRivals(id));
        String pins = "SELECT source, version_id FROM game_data_pins WHERE game_id = ? ORDER BY source, version_id";
        assertEquals(jdbc.queryForList(pins, original), jdbc.queryForList(pins, id));
        assertEquals(originalTurns, play(id, challenger, "challenge"));
        var first = repository.turns(id, challenger).getFirst();
        var variables = eventContexts.variables(new GameContext(id, challenger, 20261118, 0, first.quarter(), null), first);
        assertEquals("골목상권", variables.get("area.areaType"));
        assertEquals("FOOD", variables.get("industryCategory"));
        String turns = "SELECT to_jsonb(t) - 'game_id' FROM turn_results t WHERE game_id = ? ORDER BY turn";
        assertEquals(jdbc.queryForList(turns, original), jdbc.queryForList(turns, id));
        String events = "SELECT to_jsonb(t) - 'game_id' - 'id' - 'resolved_at' - 'created_at' FROM game_turning_points t WHERE game_id = ? ORDER BY turn";
        assertEquals(jdbc.queryForList(events, original), jdbc.queryForList(events, id));
        ending.sell(id, challenger, "sale", repository.state(id, challenger).version());
        String outcome = "SELECT ending_type, survived_quarters, total_profit, best_quarter_profit, shop_count, sale_value, mission_achieved FROM game_records WHERE game_id = ?";
        assertEquals(jdbc.queryForMap(outcome, original), jdbc.queryForMap(outcome, id));
        assertEquals(ChallengeRecord.Result.TIE, records.summary(id).challengeComparison().result());
        assertEquals(original, records.summary(id).challenge().sourceGameId());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    @DisplayName("주간 도전 A를 끝낸 뒤 전환점·반응·순간을 관리자 편집해도 같은 주 B는 A와 같은 8분기를 기록하고, 새 일반 게임은 새 버전을 쓴다")
    void weeklyKeepsOriginalContentAcrossAdminChanges() throws Exception {
        var first = definitions.turningPoints().stream().filter(point -> point.data().get("options").size() == 3)
                .filter(point -> EventEngine.tier(point).equals("MAJOR")).findFirst().orElseThrow();
        var second = otherMajor(first);
        jdbc.update("UPDATE turning_points SET enabled = (id IN (?, ?))", first.id(), second.id());
        jdbc.update("""
                UPDATE turning_points SET condition_expr = '{}', min_turn = 0, base_probability = 1,
                    stat_bonus = '[]', prob_min = 0, prob_max = 1, max_fires = 1,
                    priority = CASE WHEN id = ? THEN 999 ELSE 998 END
                WHERE id IN (?, ?)
                """, first.id(), first.id(), second.id());
        jdbc.update("""
                INSERT INTO game_settings (key, value) VALUES ('event.fire.minTurn', '0'), ('event.fire.globalGap', '0')
                ON CONFLICT (key) DO UPDATE SET value = excluded.value
                """);
        long frozenVersion = versions.publish();
        var week = weekly.currentWeek();
        // 생성(REPEATABLE READ)을 테스트 트랜잭션 안에서 수행해 픽스처·둘째 게임의 상태를 같이 롤백한다.
        jdbc.execute("TRUNCATE weekly_challenges CASCADE");
        long a = weekly.create(user, "weekly-a", week, null, null).gameId();
        assertEquals(frozenVersion, contentVersion(a));

        // 편집 전에 A를 끝까지 진행하고 매각한다.
        var playedA = play(a, user, "weekly-a");
        ending.sell(a, user, "weekly-sale-a", repository.state(a, user).version());
        assertEquals(first.code(), playedA.getFirst().turningPoint());
        assertTrue(playedA.stream().anyMatch(q -> second.code().equals(q.turningPoint())));
        assertTrue(playedA.stream().anyMatch(q -> q.result().moment() != null), "A에 순간이 한 번은 있어야 편집이 의미 있다");
        assertTrue(playedA.stream().anyMatch(q -> q.result().reactions() != null && !q.result().reactions().isEmpty()));

        // 관리자 API로 전환점 끄기·확률 0, 선택지 삭제, 모든 반응·순간 문구 변경.
        editPublishedContent(first, second);
        var live = (tools.jackson.databind.node.ObjectNode) definitions.raw(EventDefinitionRepository.Kind.TURNING_POINT, first.id()).data();
        ((tools.jackson.databind.node.ArrayNode) live.get("options")).remove(2);
        saveThroughAdmin("turning-points", first.id(), live);
        for (var reaction : definitions.reactions()) {
            var data = (tools.jackson.databind.node.ObjectNode) reaction.data();
            data.put("text", data.get("text").asString() + " (편집)");
            saveThroughAdmin("reactions", reaction.id(), data);
        }
        for (var moment : definitions.moments()) {
            var data = (tools.jackson.databind.node.ObjectNode) moment.data();
            data.put("successText", data.get("successText").asString() + " (편집)");
            data.put("failText", data.get("failText").asString() + " (편집)");
            saveThroughAdmin("moments", moment.id(), data);
        }
        long edited = jdbc.queryForObject("SELECT latest_content_version_id()", Long.class);
        assertTrue(edited > frozenVersion);

        long otherUser = auth.create().userId();
        long b = weekly.create(otherUser, "weekly-b", week, null, null).gameId();
        assertEquals(frozenVersion, contentVersion(b));
        var playedB = play(b, otherUser, "weekly-b");
        ending.sell(b, otherUser, "weekly-sale-b", repository.state(b, otherUser).version());
        // 분기 결산(반응·순간 문구 포함)·사건·선택 결과·엔딩이 모두 같다.
        assertEquals(playedA, playedB);
        assertEquals(repository.turns(a, user), repository.turns(b, otherUser));
        String fired = "SELECT turn, definition_rev, payload::text, chosen_option_id, success FROM game_turning_points WHERE game_id = ? ORDER BY turn";
        assertEquals(jdbc.queryForList(fired, a), jdbc.queryForList(fired, b));
        String outcome = "SELECT ending_type, survived_quarters, total_profit, best_quarter_profit, shop_count, sale_value, mission_achieved FROM game_records WHERE game_id = ?";
        assertEquals(jdbc.queryForMap(outcome, a), jdbc.queryForMap(outcome, b));

        // 편집 뒤 새 일반 게임은 새 버전을 쓴다: 꺼진 사건이 없고 편집한 문구가 들어 있다.
        long fresh = game(20261118);
        assertEquals(edited, contentVersion(fresh));
        var content = versions.get(contentVersion(fresh));
        assertTrue(content.turningPoints().stream().noneMatch(p -> p.code().equals(first.code())));
        assertTrue(content.reactions().stream().allMatch(r -> r.data().get("text").asString().endsWith(" (편집)")));
        assertTrue(content.moments().stream().allMatch(m -> m.data().get("successText").asString().endsWith(" (편집)")));
        assertNull(advanceFirst(fresh, user, "fresh"));
    }
    private TurningPointService.View advanceFirst(long id, long player, String key) {
        var state = repository.state(id, player);
        games.decision(id, player, 0, new GameTypes.Decision(GameTypes.Price.HIGH, 9, 2, 0, GameTypes.Activity.values()[0]));
        advance.advance(id, player, key + "-advance-0", state.version());
        return points.view(id, player);
    }

    private long contentVersion(long id) {
        return jdbc.queryForObject("SELECT content_version_id FROM games WHERE id = ?", Long.class, id);
    }

    private EventDefinitionRepository.Definition otherMajor(EventDefinitionRepository.Definition first) {
        return definitions.turningPoints().stream().filter(point -> point.id() != first.id())
                .filter(point -> EventEngine.tier(point).equals("MAJOR")).findFirst().orElseThrow();
    }

    private org.springframework.test.web.servlet.MockMvc adminMvc() {
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
    }

    private void editPublishedContent(EventDefinitionRepository.Definition first,
            EventDefinitionRepository.Definition second) throws Exception {
        adminMvc().perform(post("/admin/turning-points/{id}/toggle", first.id()).with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        var current = (tools.jackson.databind.node.ObjectNode) definitions.raw(EventDefinitionRepository.Kind.TURNING_POINT, second.id()).data();
        current.put("baseProbability", 0);
        current.put("probMin", 0);
        current.put("probMax", 0);
        saveThroughAdmin("turning-points", second.id(), current);
    }

    private void saveThroughAdmin(String path, long id, tools.jackson.databind.JsonNode definition) throws Exception {
        adminMvc().perform(post("/admin/{path}/{id}", path, id).param("definition", json.writeValueAsString(definition))
                .with(user("admin").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
    }

    private List<Map<String, Object>> initialRivals(long id) {
        return jdbc.queryForList("""
                SELECT sbiz_store_id, is_virtual, service_code, ST_AsText(geom), is_franchise, opened_turn, closed_turn
                FROM rivals WHERE game_id = ? AND opened_turn = 0 ORDER BY rivals.id
                """, id);
    }

    @Test
    void dataVariablesUsePinnedQuartersAndNeverFallback() {
        long id = game(123);
        var values = new java.util.HashMap<String, Object>();
        var factory = new EventContextFactory(repository, null, jdbc);
        factory.dataVariables(id, repository.shop(id), "20232", values);
        assertEquals("2023년 2분기", values.get("area.quarterLabel"));
        assertEquals(1L, ((Number) values.get("area.storeChange")).longValue());
        assertEquals(2L, ((Number) values.get("area.openings")).longValue());
        assertEquals(6.666666, ((Number) values.get("area.salesChangePct")).doubleValue(), 0.00001);
        assertFalse(values.containsKey("area.floatingPopChangePct"));
        jdbc.update("DELETE FROM game_data_pins WHERE game_id = ?", id);
        values.clear();
        factory.dataVariables(id, repository.shop(id), "20232", values);
        assertEquals(Map.of("area.quarterLabel", "2023년 2분기"), values);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void minorDataPointFreezesActualTextAndSource() {
        long id = game(456);
        Long definitionId = jdbc.queryForObject("SELECT min(id) FROM turning_points", Long.class);
        jdbc.update("UPDATE turning_points SET enabled = (id = ?)", definitionId);
        jdbc.update("""
                UPDATE turning_points SET tier = 'MINOR', source = 'DATA', min_turn = 0,
                    condition_expr = '{"var":"area.openings","op":">=","value":1}'::jsonb,
                    base_probability = 1, prob_min = 0, prob_max = 1,
                    description = '{area.quarterLabel} 같은 업종 개업 {area.openings}곳'
                WHERE id = ?
                """, definitionId);
        jdbc.update("""
                UPDATE games SET settings = settings ||
                    '{"event.fire.minTurn":0,"event.minor.enabled":1,"event.minor.rate":1}'::jsonb WHERE id = ?
                """, id);
        jdbc.update("UPDATE games SET content_version_id = ? WHERE id = ?", versions.publish(), id);
        var state = repository.state(id, user);
        games.decision(id, user, 0, new GameTypes.Decision(GameTypes.Price.NORMAL, 10, 1, 0, GameTypes.Activity.REST));
        var settled = advance.advance(id, user, "minor-data", state.version());
        assertTrue(settled.game().pendingTurningPoint());
        var view = points.view(id, user);
        assertEquals("MINOR", view.tier());
        assertEquals("DATA", view.source());
        assertEquals("서울시 상권분석서비스 2023년 1분기 실제 값", view.dataNote());
        assertEquals("2023년 1분기 같은 업종 개업 +1곳", view.description());
        jdbc.update("UPDATE area_stores_q SET opening_count = 999 WHERE version_id = 100");
        assertEquals(view.description(), points.view(id, user).description());
        jdbc.update("UPDATE turning_points SET enabled = false, tier = 'MAJOR', source = 'STORY' WHERE id = ?", definitionId);
        var history = eventContexts.variables(new GameContext(id, user, 456, 0, "20231", null), settled.result());
        assertEquals(1, history.get("history.dataFires"));
        assertEquals(999, history.get("history.majorQuartersSince"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void allMissionStatesPersistOnceAndReachEndingRecord() {
        for (Mission mission : Mission.values()) {
            long id = game(789);
            jdbc.update("UPDATE games SET mission_code = ?, shop_count = 2 WHERE id = ?", mission.name(), id);
            assertEquals(mission.name(), repository.state(id, user).mission().code());
            for (int turn = 0; turn < 12; turn++) {
                jdbc.update("""
                        INSERT INTO turn_results(game_id,turn,market_size,share,revenue,visitors,cost,profit,area_rank,stat_changes,response)
                        VALUES (?,?,1,1,10000000,1,0,10000000,3,'[]','{}')
                        """, id, turn);
            }
            var event = MissionRepository.evaluate(jdbc, id, 11);
            assertNotNull(event);
            assertEquals(mission.name(), event.code());
            assertNull(MissionRepository.evaluate(jdbc, id, 12));
            jdbc.update("UPDATE turn_results SET profit = -1, area_rank = 10 WHERE game_id = ?", id);
            assertTrue(repository.state(id, user).mission().achieved());
            assertEquals(11, repository.state(id, user).mission().achievedTurn());
            var records = new GameRecordRepository(jdbc);
            records.insert(id, "LONG_RUNNING", null, java.time.Instant.now());
            assertTrue(records.summary(id).mission().achieved());
            assertEquals(mission.name(), records.summary(id).mission().code());
            assertEquals(11, records.summary(id).mission().achievedTurn());
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void selectedMissionAchievesInsideSettlementAndIsCached() {
        long id = game(1000);
        jdbc.update("UPDATE games SET mission_code = 'SECOND_SHOP', shop_count = 2 WHERE id = ?", id);
        var state = repository.state(id, user);
        games.decision(id, user, 0, new GameTypes.Decision(GameTypes.Price.NORMAL, 10, 1, 0, GameTypes.Activity.REST));
        var settled = advance.advance(id, user, "mission-settle", state.version());
        assertEquals("SECOND_SHOP", settled.result().missionEvent().code());
        assertTrue(settled.game().mission().achieved());
        assertEquals(0, settled.game().mission().achievedTurn());
        assertEquals(settled, advance.advance(id, user, "mission-settle", state.version()));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void adminTierAndSourcePersistAndInvalidEnumsAreRejected() {
        var definition = definitions.turningPoints().getFirst();
        var data = (tools.jackson.databind.node.ObjectNode) definition.data().deepCopy();
        data.put("source", "DATA");
        assertInvalidDefinition("tier:", () -> validator.turningPoint(data));
        data.put("tier", "MINOR");
        assertInvalidDefinition("conditionExpr:", () -> validator.turningPoint(data));
        data.set("conditionExpr", json.readTree("""
                {"all":[{"not":{"var":"area.salesChangePct","op":">","value":0}}]}
                """));
        data.put("description", "{area.quarterLabel} {area.salesChangePct}%");
        var firstOption = (tools.jackson.databind.node.ObjectNode) data.get("options").get(0);
        String successText = firstOption.get("successText").asString();
        firstOption.put("successText", "{area.openings}곳");
        assertInvalidDefinition("options[0].successText:", () -> validator.turningPoint(data));
        firstOption.put("successText", successText);
        validator.turningPoint(data);
        definitions.update(EventDefinitionRepository.Kind.TURNING_POINT, definition, data);
        var saved = definitions.raw(EventDefinitionRepository.Kind.TURNING_POINT, definition.id());
        assertEquals("MINOR", saved.data().get("tier").asString());
        assertEquals("DATA", saved.data().get("source").asString());
        data.put("tier", "INVALID");
        org.junit.jupiter.api.Assertions.assertThrows(GameException.class, () -> validator.turningPoint(data));
    }

    @Test
    void reactionAndMomentCannotUseDataTokens() {
        var reaction = (tools.jackson.databind.node.ObjectNode) definitions.reactions().getFirst().data().deepCopy();
        reaction.put("text", "자료: {area.quarterLabel}");
        assertInvalidDefinition("text:", () -> validator.reaction(reaction));
        var moment = (tools.jackson.databind.node.ObjectNode) definitions.moments().getFirst().data().deepCopy();
        moment.put("successText", "매출 {area.salesChangePct}%");
        assertInvalidDefinition("successText:", () -> validator.moment(moment));
    }

    private void assertInvalidDefinition(String path, Runnable validation) {
        var error = org.junit.jupiter.api.Assertions.assertThrows(GameException.class, validation::run);
        assertEquals("INVALID_EXPRESSION", error.code);
        assertTrue(error.getMessage().startsWith(path), error.getMessage());
    }

    private int shopCount(long id) {
        return jdbc.queryForObject("SELECT shop_count FROM games WHERE id = ?", Integer.class, id);
    }

    @Test
    @DisplayName("이벤트를 켠 고정 시드 8분기는 두 번 진행해도 바이트가 같고 골든 파일과 일치한다")
    void eightQuarterGolden() throws Exception {
        long first = game(20261118);
        long second = game(20261118);
        byte[] firstBytes = json.writeValueAsString(play(first, "a")).getBytes(StandardCharsets.UTF_8);
        List<Quarter> quarters = play(second, "b");
        byte[] secondBytes = json.writeValueAsString(quarters).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(firstBytes, secondBytes);
        writeDemo(quarters);
        if ("1".equals(System.getenv("WRITE_EVENT_GOLDEN"))) {
            Files.write(Path.of("src/test/resources", GOLDEN), secondBytes);
        }
        try (var golden = getClass().getResourceAsStream("/" + GOLDEN)) {
            assertNotNull(golden);
            assertArrayEquals(golden.readAllBytes(), secondBytes);
        }
        assertTrue(quarters.stream().anyMatch(quarter -> quarter.turningPoint() != null));
        assertTrue(quarters.stream().anyMatch(quarter -> quarter.result().moment() != null));
        for (Quarter quarter : quarters) {
            List<Object> reactions = quarter.result().reactions();
            assertTrue(reactions.size() >= 2 && reactions.size() <= 3, "반응은 2~3개");
            String text = json.writeValueAsString(reactions);
            assertFalse(text.contains("{shopName}") || text.contains("{areaName}") || text.contains("{serviceName}"));
            assertFalse(text.contains("실제사실표시상호"));
            assertTrue(text.contains("\"kind\":\"REVIEW\""), "첫 반응은 리뷰 풀에서 뽑는다");
        }
        assertEquals(jdbc.queryForObject("SELECT cash FROM games WHERE id = ?", Long.class, second),
                jdbc.queryForObject("""
                        SELECT initial_capital + (SELECT sum(amount) FROM ledger_entries WHERE game_id = ?)
                        FROM games WHERE id = ?
                        """, Long.class, second, second));
        assertEquals(8, jdbc.queryForObject("""
                SELECT count(*) FROM turn_results WHERE game_id = ? AND reactions = response -> 'reactions'
                    AND moment IS NOT DISTINCT FROM CASE WHEN response -> 'moment' = 'null'::jsonb THEN NULL ELSE response -> 'moment' END
                """, Integer.class, second));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM ledger_entries WHERE game_id = ? AND type = 'EVENT'
                    AND turn NOT IN (SELECT turn FROM game_turning_points WHERE game_id = ?)
                """, Integer.class, second, second), "순간은 현금 원장을 만들지 않는다");
    }

    /** 데모 표는 빌드 산출물로만 남기고 PROGRESS에 옮겨 적는다. */
    private void writeDemo(List<Quarter> quarters) throws Exception {
        StringBuilder table = new StringBuilder("| 분기 | 순이익 | 전환점 | 선택 | 결과 | 반응 수 | 순간 |\n|---|---:|---|---|---|---:|---|\n");
        for (Quarter quarter : quarters) {
            Object moment = quarter.result().moment();
            table.append("| %s | %,d | %s | %s | %s | %d | %s |\n".formatted(quarter.result().quarter(),
                    quarter.result().profit(), quarter.turningPoint() == null ? "-" : quarter.turningPoint(),
                    quarter.chosen() == null ? "-" : quarter.chosen(),
                    quarter.success() == null ? "-" : quarter.success() ? "성공" : "실패",
                    quarter.result().reactions().size(),
                    moment == null ? "-" : ((Map<?, ?>) moment).get("title") + (Boolean.TRUE.equals(((Map<?, ?>) moment).get("success")) ? " (성공)" : " (실패)")));
        }
        Files.createDirectories(Path.of("build/reports"));
        Files.writeString(Path.of("build/reports/events-demo.md"), table.toString());
    }

    @Test
    @DisplayName("전환점 정의를 추가하거나 순서를 바꿔도 기존 정의의 발생 판정은 그대로다")
    void addingDefinitionKeepsOtherJudgements() {
        var seeded = definitions.turningPoints();
        assertEquals(12, seeded.size());
        var extra = new EventDefinitionRepository.Definition(999, 1, json.readTree("""
                {"code":"ZZ_NEW_EVENT","title":"새 전환점","description":"","conditionExpr":{},
                 "baseProbability":0.9,"statBonus":[],"probMin":0,"probMax":1,"cooldownQuarters":0,
                 "maxFires":10,"minTurn":0,"priority":1000,"enabled":true,"options":[]}
                """));
        List<EventDefinitionRepository.Definition> extended = new ArrayList<>(List.of(extra));
        extended.addAll(seeded.reversed());
        var engine = new EventEngine(null, null, null, null, null, null);
        Map<String, Integer> stats = Map.of("cooking", 50, "service", 55, "management", 45, "marketing", 60,
                "stamina", 30, "network", 50);
        int fired = 0;
        for (long seed = 1; seed <= 20; seed++) {
            for (int turn = 1; turn <= 8; turn++) {
                var context = new GameContext(1, 1, seed, turn, "20232", null);
                var original = engine.judge(context, variables(turn), stats, seeded);
                var changed = engine.judge(context, variables(turn), stats, extended);
                for (var entry : original.entrySet()) {
                    assertEquals(entry.getValue(), changed.get(entry.getKey()), entry.getKey());
                    fired += entry.getValue() ? 1 : 0;
                }
            }
        }
        assertTrue(fired > 0, "비교가 의미 있도록 최소 한 번은 발생해야 한다");
    }

    private Map<String, Object> variables(int turn) {
        Map<String, Object> values = new java.util.HashMap<>(Map.ofEntries(
                Map.entry("quartersOperated", turn + 1), Map.entry("negativeQuarters", turn % 3 == 0 ? 1 : 0),
                Map.entry("quarterOfYear", turn % 4 + 1), Map.entry("cash", 30000000L - turn * 4000000L),
                Map.entry("cumulativeProfit", turn * 5000000L), Map.entry("lastProfit", turn % 2 == 0 ? 8000000L : -2000000L),
                Map.entry("lastRevenue", 50000000L), Map.entry("areaRank", 2), Map.entry("areaRankTotal", 11),
                Map.entry("areaRankPct", 2 / 11.0), Map.entry("staff", 2), Map.entry("openHours", 13),
                Map.entry("marketingBudget", 2000000L), Map.entry("priceLevel", "NORMAL"),
                Map.entry("industryCategory", "FOOD"), Map.entry("serviceCode", "CS100010"), Map.entry("shopCount", 1),
                Map.entry("rivalCount", 3), Map.entry("area.storeCount", 10), Map.entry("area.closingCount", 2),
                Map.entry("area.closingRateDelta", 3), Map.entry("area.salesTrendPct", 0.12)));
        for (String stat : OwnerCandidates.STATS) {
            values.put("stat." + stat, 50);
        }
        return values;
    }
}
