package com.seah.startupsim.game;

import com.seah.startupsim.ranking.RankingBatch;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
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
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 엔딩이 나는 모든 경로가 같은 트랜잭션에서 game_records를 정확히 1행 남기는지 검증한다. */
@Testcontainers
@SpringBootTest
class EndingIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired com.seah.startupsim.game.ContentVersions contentVersions;
    @Autowired GuestAuth auth;
    @Autowired GameService games;
    @Autowired WeeklyService weekly;
    @Autowired WeeklyConditions conditions;
    @Autowired ChallengeCopy copy;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.seah.startupsim.ingest.DataVersionPurgeService purge;
    @Autowired GameRecordRepository gameRecords;
    @Autowired com.seah.startupsim.ranking.RankingRepository rankings;
    @Autowired GameRepository repository;
    @Autowired AdvanceService advance;
    @Autowired EndingService sell;
    @Autowired RankingBatch rankingBatch;
    @Autowired TurningPointService points;
    @Autowired WebApplicationContext context;
    @Autowired tools.jackson.databind.ObjectMapper json;
    long user;
    String token;

    @BeforeEach
    void fixture() {
        jdbc.execute("TRUNCATE turning_points, turning_point_options, reaction_templates, moment_templates CASCADE");
        contentVersions.publish();
        jdbc.execute("TRUNCATE users, trade_areas, data_versions, stores, weekly_challenges CASCADE");
        var guest = auth.create();
        user = guest.userId();
        token = guest.guestToken();
        jdbc.update("INSERT INTO data_versions (id, source, status) VALUES (100, 'seoul-area-meta', 'ACTIVE')");
        jdbc.update("""
                INSERT INTO trade_areas (area_code, name, district_code, geom, centroid, version_id, area_m2)
                VALUES ('A', '테스트 상권', '11440',
                    ST_Multi(ST_GeomFromText('POLYGON((126 37,128 37,128 39,126 39,126 37))',4326)),
                    ST_SetSRID(ST_MakePoint(127,38),4326), 100, 1000000)
                """);
        var quarters = List.of("20231", "20232", "20233", "20234", "20241", "20242");
        for (int i = 0; i < quarters.size(); i++) {
            String quarter = quarters.get(i);
            jdbc.update("""
                    INSERT INTO data_versions (id, source, period, status)
                    VALUES (?, 'seoul-area-sales', ?, 'ACTIVE'), (?, 'seoul-area-stores', ?, 'ACTIVE')
                    """, 101 + i, quarter, 201 + i, quarter);
            jdbc.update("""
                    INSERT INTO area_sales_q (quarter, area_code, service_code, sales_amount, version_id)
                    VALUES (?, 'A', 'CS100010', 1000000000, ?)
                    """, quarter, 101 + i);
            jdbc.update("""
                    INSERT INTO area_stores_q (quarter, area_code, service_code, store_count,
                                               opening_count, closing_count, version_id)
                    VALUES (?, 'A', 'CS100010', 10, 2, 1, ?)
                    """, quarter, 201 + i);
        }
    }

    long game() { return game(null); }

    long game(String missionCode) {
        long id = games.create(user, new GameTypes.Create("김사장", GameTypes.Background.OFFICE_WORKER,
                "c1", 123, List.of("service"), "20231", missionCode)).gameId();
        games.shop(id, user, new GameTypes.Shop("A", "CS100010", 127, 38, "가상 가게"));
        return id;
    }

    GameResponses.Advanced next(long id, String key) {
        var state = repository.state(id, user);
        games.decision(id, user, state.currentTurn(), new GameTypes.Decision(GameTypes.Price.NORMAL,
                10, 2, 1000000, GameTypes.Activity.MENU_DEV));
        return advance.advance(id, user, key, state.version());
    }

    int records(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM game_records WHERE game_id = ?", Integer.class, id);
    }

    @Test
    @DisplayName("LONG_RUNNING 엔딩은 결산 이력과 엔딩 시점 스냅샷으로 기록 1행을 남기고 재시도해도 늘지 않는다")
    void longRunningRecord() {
        long id = game();
        jdbc.update("UPDATE games SET last_quarter = '20232' WHERE id = ?", id);
        next(id, "q0");
        assertEquals(0, records(id));
        var ended = next(id, "q1");
        assertEquals("LONG_RUNNING", ended.game().endingType());
        assertEquals(ended, advance.advance(id, user, "q1", ended.game().version() - 1));
        assertEquals(1, records(id));
        var row = jdbc.queryForMap("SELECT * FROM game_records WHERE game_id = ?", id);
        assertEquals(user, row.get("user_id"));
        assertEquals(jdbc.queryForObject("SELECT nickname FROM users WHERE id = ?", String.class, user), row.get("nickname"));
        assertEquals("LONG_RUNNING", row.get("ending_type"));
        assertEquals(2, row.get("survived_quarters"));
        assertEquals(jdbc.queryForObject("SELECT sum(profit) FROM turn_results WHERE game_id = ?", Long.class, id),
                row.get("total_profit"));
        assertEquals(jdbc.queryForObject("SELECT max(profit) FROM turn_results WHERE game_id = ?", Long.class, id),
                row.get("best_quarter_profit"));
        assertEquals(1, row.get("shop_count"));
        assertNull(row.get("sale_value"));
        assertEquals(List.of("A", "테스트 상권", "CS100010", "커피-음료", "가상 가게", "김사장"),
                List.of(row.get("area_code"), row.get("area_name"), row.get("service_code"), row.get("service_name"),
                        row.get("shop_name"), row.get("owner_name")));
        Instant endedAt = ((java.sql.Timestamp) row.get("ended_at")).toInstant();
        assertEquals(GameRecordRepository.rankingDate(endedAt), ((java.sql.Date) row.get("ranking_date")).toLocalDate());
    }

    @Test
    @DisplayName("CLOSED 엔딩은 2분기 연속 음수 잔액에서 기록 1행을 남긴다")
    void closedRecord() {
        long id = game();
        jdbc.update("UPDATE games SET cash = -100000000000 WHERE id = ?", id);
        next(id, "c0");
        var ended = next(id, "c1");
        assertEquals("CLOSED", ended.game().endingType());
        assertEquals(1, records(id));
        assertEquals("CLOSED", jdbc.queryForObject("SELECT ending_type FROM game_records WHERE game_id = ?", String.class, id));
    }

    @Test
    void missionsHttpContractAndInvalidCode() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        var response = mvc.perform(get("/api/missions")).andExpect(status().isOk())
                .andExpect(jsonPath("$[2].targetLabel").value("5위 이내"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(json.valueToTree(Mission.definitions()), json.readTree(response));
        mvc.perform(post("/api/games").header("X-Guest-Token", token).contentType("application/json").content("""
                {"ownerName":"목표 확인","background":"OFFICE_WORKER","candidateId":"c1","candidateSeed":123,
                 "focusStats":["service"],"startQuarter":"20231","missionCode":"UNKNOWN"}
                """))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void openingSecondShopCountsBeforeImmediateSale() {
        long id = game("SECOND_SHOP");
        playQuarters(id, 4);
        var chosen = openSecondShop(id);
        assertTrue(chosen.game().mission().achieved());
        assertEquals("SECOND_SHOP", chosen.missionEvent().code());
        assertTrue(chosen.missionEvent().text().contains("목표 달성"));
        assertEquals(3, chosen.game().mission().achievedTurn());
        sell.sell(id, user, "branch-sale", chosen.game().version());
        assertRecordedSecondShop(id, "SOLD");
    }

    @Test
    void branchAchievementSurvivesClosure() {
        long id = game("SECOND_SHOP");
        playQuarters(id, 4);
        openSecondShop(id);
        jdbc.update("UPDATE games SET cash = -100000000000 WHERE id = ?", id);
        next(id, "branch-closed-1");
        next(id, "branch-closed-2");
        assertRecordedSecondShop(id, "CLOSED");
    }

    private TurningPointService.Chosen openSecondShop(long id) {
        return openSecondShop(id, 3);
    }

    @Test
    void alreadyAchievedBranchDoesNotNotifyAgain() {
        long id = game("SECOND_SHOP");
        playQuarters(id, 4);
        assertEquals("SECOND_SHOP", openSecondShop(id).missionEvent().code());
        next(id, "after-first-branch");
        var chosen = openSecondShop(id, 4);
        assertNull(chosen.missionEvent());
        assertEquals(3, chosen.game().mission().achievedTurn());
    }

    private TurningPointService.Chosen openSecondShop(long id, int branchTurn) {
        long definition = jdbc.queryForObject("""
                INSERT INTO turning_points (code, title, base_probability, min_turn)
                VALUES (?, '2호점', 1, 0) RETURNING id
                """, Long.class, "SECOND_BRANCH_" + branchTurn);
        jdbc.update("""
                INSERT INTO turning_point_options
                    (turning_point_id, order_no, label, success_formula, on_success, on_fail, success_text, fail_text)
                VALUES (?, 1, '오픈', '{"base":1,"min":1,"max":1}', '[{"type":"SHOP_COUNT","delta":1}]', '[]', '열었습니다.', '-'),
                       (?, 2, '유지', '{"base":1,"min":1,"max":1}', '[]', '[]', '유지했습니다.', '-')
                """, definition, definition);
        long option = jdbc.queryForObject("SELECT id FROM turning_point_options WHERE turning_point_id = ? AND order_no = 1",
                Long.class, definition);
        jdbc.update("""
                INSERT INTO game_turning_points (game_id, turn, turning_point_id, definition_rev, payload)
                VALUES (?, ?, ?, 1, ?::jsonb)
                """, id, branchTurn, definition, """
                {"code":"SECOND_BRANCH","title":"2호점","description":"2호점을 엽니다.","options":[
                  {"optionId":%d,"orderNo":1,"label":"오픈","probability":1,"successRatePct":100,"onSuccess":"매장 수 +1",
                   "onFail":"변화 없음","successEffects":[{"type":"SHOP_COUNT","delta":1}],"failEffects":[],
                   "successText":"열었습니다.","failText":"-"}]}
                """.formatted(option));
        return points.choose(id, user, "open-branch-" + branchTurn, option);
    }

    private void assertRecordedSecondShop(long id, String endingType) {
        var record = jdbc.queryForMap("SELECT * FROM game_records WHERE game_id = ?", id);
        assertEquals(endingType, record.get("ending_type"));
        assertEquals("SECOND_SHOP", record.get("mission_code"));
        assertEquals(true, record.get("mission_achieved"));
        assertEquals(3, record.get("mission_achieved_turn"));
    }

    void playQuarters(long id, int count) {
        for (int turn = 0; turn < count; turn++) {
            next(id, "p" + turn);
        }
    }

    long expectedSaleValue(long id) {
        long sum = jdbc.queryForObject("""
                SELECT sum(profit) FROM (SELECT profit FROM turn_results WHERE game_id = ? ORDER BY turn DESC LIMIT 4) recent
                """, Long.class, id);
        return Math.max(0, Math.round(sum / 4.0 * 4));
    }

    @Test
    @DisplayName("매각은 최근 4분기 평균×설정 분기 수를 SALE 원장과 잔액에 더하고 같은 키 재요청은 1회만 정산한다")
    void soldRecordAndIdempotency() {
        long id = game();
        playQuarters(id, 4);
        var before = repository.state(id, user);
        long value = expectedSaleValue(id);
        assertTrue(value > 0, "픽스처는 흑자여야 매각 가치 검증이 의미 있다");
        var sold = sell.sell(id, user, "sell-1", before.version());
        assertEquals("ENDED", sold.status());
        assertEquals("SOLD", sold.endingType());
        assertEquals(before.cash() + value, sold.cash());
        assertEquals(before.version() + 1, sold.version());
        assertEquals(sold, sell.sell(id, user, "sell-1", before.version()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE game_id = ? AND type = 'SALE'", Integer.class, id));
        assertEquals(value, jdbc.queryForObject("SELECT amount FROM ledger_entries WHERE game_id = ? AND type = 'SALE'", Long.class, id));
        assertEquals(sold.cash(), jdbc.queryForObject("""
                SELECT initial_capital + (SELECT sum(amount) FROM ledger_entries WHERE game_id = ?) FROM games WHERE id = ?
                """, Long.class, id, id));
        assertEquals(1, records(id));
        var row = jdbc.queryForMap("SELECT ending_type, sale_value, survived_quarters FROM game_records WHERE game_id = ?", id);
        assertEquals(List.of("SOLD", value, 4), List.of(row.get("ending_type"), row.get("sale_value"), row.get("survived_quarters")));
        assertEquals("GAME_ENDED", assertThrows(GameException.class, () -> sell.sell(id, user, "sell-2", sold.version())).code);
        assertEquals("IDEMPOTENCY_KEY_REUSED", assertThrows(GameException.class,
                () -> advance.advance(id, user, "sell-1", sold.version())).code);
    }

    @Test
    @DisplayName("매각 거절: 4분기 미만 400, 버전 불일치 409, 전환점 대기 409, 평균 음수면 0원")
    void sellRejectionsAndZeroValue() {
        long id = game();
        playQuarters(id, 3);
        long version = repository.state(id, user).version();
        var early = assertThrows(GameException.class, () -> sell.sell(id, user, "early", version));
        assertEquals(400, early.status);
        assertEquals("VALIDATION_FAILED", early.code);
        next(id, "p3");
        long ready = repository.state(id, user).version();
        assertEquals("GAME_VERSION_CONFLICT", assertThrows(GameException.class, () -> sell.sell(id, user, "stale", ready - 1)).code);
        jdbc.update("INSERT INTO turning_points (code, title, base_probability, min_turn) VALUES ('SELL_TEST', '테스트', 1, 0)");
        jdbc.update("""
                INSERT INTO game_turning_points (game_id, turn, turning_point_id, definition_rev, payload)
                SELECT ?, 3, id, 1, '{}' FROM turning_points WHERE code = 'SELL_TEST'
                """, id);
        assertEquals("TURNING_POINT_PENDING", assertThrows(GameException.class, () -> sell.sell(id, user, "pending", ready)).code);
        jdbc.update("DELETE FROM game_turning_points WHERE game_id = ?", id);
        jdbc.update("UPDATE turn_results SET profit = -5000000 WHERE game_id = ?", id);
        long cash = repository.state(id, user).cash();
        var sold = sell.sell(id, user, "zero", ready);
        assertEquals(cash, sold.cash());
        assertEquals(0L, jdbc.queryForObject("SELECT sale_value FROM game_records WHERE game_id = ?", Long.class, id));
        assertEquals(0L, jdbc.queryForObject("SELECT amount FROM ledger_entries WHERE game_id = ? AND type = 'SALE'", Long.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id = ? AND key IN ('early','stale','pending')", Integer.class, id));
    }

    @Test
    @DisplayName("매각 가치는 원 단위 반올림이며 음수·0 평균은 0원")
    void saleValueRounding() {
        assertEquals(41, EndingService.saleValue(List.of(10L, 11L, 10L, 10L, 999L), 4));
        assertEquals(2, EndingService.saleValue(List.of(3L, 0L, 0L, 0L), 2));
        assertEquals(2, EndingService.saleValue(List.of(1L, 2L, 0L, 0L), 3));
        assertEquals(0, EndingService.saleValue(List.of(-10L, 5L, 0L, 0L), 4));
        assertEquals(0, EndingService.saleValue(List.of(0L, 0L, 0L, 0L), 4));
    }

    @Test
    @DisplayName("같은 버전의 동시 매각은 하나만 성공하고 기록도 1행이다")
    void concurrentSell() throws Exception {
        long id = game();
        playQuarters(id, 4);
        long version = repository.state(id, user).version();
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Integer> call = () -> {
                gate.await();
                try {
                    sell.sell(id, user, UUID.randomUUID().toString(), version);
                    return 200;
                } catch (GameException exception) {
                    return exception.status;
                }
            };
            var first = pool.submit(call);
            var second = pool.submit(call);
            gate.countDown();
            assertEquals(List.of(200, 409), Stream.of(first.get(), second.get()).sorted().toList());
        }
        assertEquals(1, records(id));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE game_id = ? AND type = 'SALE'", Integer.class, id));
    }

    @Test
    @DisplayName("매각 HTTP: 게스트 토큰 허용, 키 누락 400, 남의 게임 403, 성공 200 GameState")
    void sellHttpContract() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        long id = game();
        playQuarters(id, 4);
        long version = repository.state(id, user).version();
        String path = "/api/games/" + id + "/sell";
        String body = "{\"expectedVersion\":" + version + "}";
        mvc.perform(post(path).header("X-Guest-Token", token).contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post(path).header("Idempotency-Key", "h").contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        String other = auth.create().guestToken();
        mvc.perform(post(path).header("X-Guest-Token", other).header("Idempotency-Key", "h")
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post(path).header("Authorization", "Bearer " + token).header("Idempotency-Key", "h")
                .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.endingType").value("SOLD")).andExpect(jsonPath("$.version").value(version + 1))
                .andExpect(jsonPath("$.pendingTurningPoint").value(false));
    }
    @Test
    void legacyMissionIsNullInRankingAndSummaryAndHiddenInShare() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        long id = game();
        playQuarters(id, 4);
        sell.sell(id, user, "legacy-mission-sale", repository.state(id, user).version());
        jdbc.update("UPDATE game_records SET mission_code = NULL WHERE game_id = ?", id);
        var now = java.time.Instant.now();
        var date = now.atZone(GameRecordRepository.KST).toLocalDate();
        jdbc.update("UPDATE game_records SET ranking_date = ? WHERE game_id = ?", date, id);
        assertTrue(rankingBatch.refresh(now).executed());
        var ranking = json.readTree(mvc.perform(get("/api/rankings").param("date", date.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var entry = ranking.get("entries").valueStream().filter(e -> e.get("gameId").longValue() == id).findFirst().orElseThrow();
        assertTrue(entry.path("missionCode").isNull());
        assertTrue(entry.path("missionTitle").isNull());
        var summary = json.readTree(mvc.perform(get("/api/games/{id}/summary", id).header("X-Guest-Token", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(summary.path("mission").isNull());
        String html = mvc.perform(get("/share/{id}", id)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(html.contains("가상 가게"));
        assertFalse(html.contains("미달성"));
        assertFalse(html.contains("목표:"));
    }

    @Test
    void challengeHttpContract() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        long id = game();
        String path = "/api/challenges/" + id;
        mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(get("/api/challenges/9223372036854775807")).andExpect(status().isNotFound());
        mvc.perform(post(path).header("X-Guest-Token", token).header("Idempotency-Key", "test")
                .contentType("application/json").content("{}")).andExpect(status().isNotFound());
        playQuarters(id, 4);
        sell.sell(id, user, "source-sale", repository.state(id, user).version());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.replayable").value(true))
                .andExpect(jsonPath("$.challenge.sourceGameId").value(id));
        mvc.perform(post(path).header("Idempotency-Key", "test").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("X-Guest-Token", token).header("Idempotency-Key", "test")
                .contentType("application/json").content(json.writeValueAsString(java.util.Map.of("ownerName", "나".repeat(41)))))
                .andExpect(status().isBadRequest());
        var request = post(path).header("Authorization", "Bearer " + token).header("Idempotency-Key", "test")
                .contentType("application/json").content("{\"ownerName\":\"도전자\"}");
        var first = mvc.perform(request).andExpect(status().isCreated()).andExpect(jsonPath("$.owner.name").value("도전자"))
                .andExpect(jsonPath("$.currentTurn").value(0)).andReturn().getResponse().getContentAsString();
        mvc.perform(request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.gameId").value(json.readTree(first).get("gameId").longValue()));
    }

    @Test
    void challengeComparisonUsesRankingMetricsInOrder() {
        assertEquals(ChallengeRecord.Result.WIN, ChallengeRecord.compare(3, 1, 1, 1, 2, 9, 9, 9));
        assertEquals(ChallengeRecord.Result.LOSS, ChallengeRecord.compare(2, 1, 9, 9, 2, 2, 1, 1));
        assertEquals(ChallengeRecord.Result.WIN, ChallengeRecord.compare(2, 3, 2, 1, 2, 3, 1, 2));
        assertEquals(ChallengeRecord.Result.LOSS, ChallengeRecord.compare(2, 3, 2, 1, 2, 3, 2, 2));
        assertEquals(ChallengeRecord.Result.TIE, ChallengeRecord.compare(2, 3, 2, 1, 2, 3, 2, 1));
    }

    @Test
    @DisplayName("요약: 소유자만, 종료 전 409 GAME_NOT_ENDED, 종료 후 game_records 원본과 계약 필드")
    void summaryContract() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        long id = game();
        String path = "/api/games/" + id + "/summary";
        mvc.perform(get(path).header("X-Guest-Token", token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GAME_NOT_ENDED"));
        playQuarters(id, 4);
        sell.sell(id, user, "summary-sell", repository.state(id, user).version());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("X-Guest-Token", auth.create().guestToken())).andExpect(status().isForbidden());
        mvc.perform(get("/api/games/999999/summary").header("X-Guest-Token", token)).andExpect(status().isNotFound());
        // 요약은 게임·가게 현재 값이 아니라 엔딩 기록을 읽는다.
        jdbc.update("UPDATE shops SET name = '엔딩 뒤 변경' WHERE game_id = ?", id);
        var row = jdbc.queryForMap("SELECT * FROM game_records WHERE game_id = ?", id);
        String body = mvc.perform(get(path).header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.gameId").value(id))
                .andExpect(jsonPath("$.endingType").value("SOLD"))
                .andExpect(jsonPath("$.ownerName").value("김사장"))
                .andExpect(jsonPath("$.shopName").value("가상 가게"))
                .andExpect(jsonPath("$.areaName").value("테스트 상권"))
                .andExpect(jsonPath("$.serviceName").value(row.get("service_name")))
                .andExpect(jsonPath("$.survivedQuarters").value(4))
                .andExpect(jsonPath("$.totalProfit").value(row.get("total_profit")))
                .andExpect(jsonPath("$.bestQuarterProfit").value(row.get("best_quarter_profit")))
                .andExpect(jsonPath("$.shopCount").value(1))
                .andExpect(jsonPath("$.mission.code").value("SURVIVE_3Y"))
                .andExpect(jsonPath("$.mission.achieved").value(false))
                .andExpect(jsonPath("$.challengeable").value(true))
                .andExpect(jsonPath("$.shareUrl").value("/share/" + id))
                .andReturn().getResponse().getContentAsString();
        assertEquals(List.of("gameId", "endingType", "ownerName", "shopName", "areaName", "serviceName", "survivedQuarters",
                "totalProfit", "bestQuarterProfit", "shopCount", "shareUrl", "mission", "challenge", "challengeComparison", "challengeable", "weekly", "weeklyRank"),
                List.copyOf(json.readTree(body).propertyNames()));
    }
    @Test
    @DisplayName("V9 이전 종료 게임: 기록이 없으면 요약 404, V12 백필 SQL은 결산 이력으로 기록을 한 번만 만든다")
    void legacyEndedGame() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        long id = game();
        jdbc.update("UPDATE games SET last_quarter = '20232' WHERE id = ?", id);
        next(id, "legacy-0");
        next(id, "legacy-1");
        // V9 이전에는 game_records 자체가 없었다. 그 상태를 기록 삭제로 만든다.
        jdbc.update("DELETE FROM game_records WHERE game_id = ?", id);
        String path = "/api/games/" + id + "/summary";
        mvc.perform(get(path).header("X-Guest-Token", token))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        String backfill = backfillSql();
        jdbc.execute(backfill);
        jdbc.execute(backfill);
        assertEquals(1, records(id));
        var row = jdbc.queryForMap("SELECT * FROM game_records WHERE game_id = ?", id);
        assertEquals("LONG_RUNNING", row.get("ending_type"));
        assertEquals(2, row.get("survived_quarters"));
        assertEquals(jdbc.queryForObject("SELECT sum(profit) FROM turn_results WHERE game_id = ?", Long.class, id),
                row.get("total_profit"));
        assertEquals(List.of("가상 가게", "김사장"), List.of(row.get("shop_name"), row.get("owner_name")));
        Instant endedAt = ((java.sql.Timestamp) row.get("ended_at")).toInstant();
        assertEquals(GameRecordRepository.rankingDate(endedAt), ((java.sql.Date) row.get("ranking_date")).toLocalDate());
        mvc.perform(get(path).header("X-Guest-Token", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.endingType").value("LONG_RUNNING"));
    }

    /** V12 마이그레이션의 백필 INSERT 문을 그대로 꺼낸다. */
    private static String backfillSql() throws Exception {
        try (var input = EndingIntegrationTest.class.getResourceAsStream("/db/migration/V12__event_tuning.sql")) {
            String sql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            var matcher = java.util.regex.Pattern.compile("INSERT INTO game_records[\\s\\S]*?;").matcher(sql);
            assertTrue(matcher.find(), "V12에 백필 INSERT가 있어야 한다");
            return matcher.group();
        }
    }

    @Test
    @DisplayName("엔딩 기록 실패는 결산·종료 상태까지 함께 롤백한다(같은 트랜잭션)")
    void recordFailureRollsBackEnding() {
        long id = game();
        jdbc.update("UPDATE games SET last_quarter = '20231' WHERE id = ?", id);
        jdbc.update("""
                INSERT INTO game_records (game_id, user_id, nickname, ending_type, survived_quarters, total_profit,
                    best_quarter_profit, shop_count, area_code, area_name, service_code, service_name, shop_name,
                    owner_name, ranking_date)
                VALUES (?, ?, '선점', 'CLOSED', 0, 0, 0, 1, 'A', 'A', 'S', 'S', 'S', 'S', current_date)
                """, id, user);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> next(id, "dup"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM turn_results WHERE game_id = ?", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE game_id = ?", Integer.class, id));
        assertEquals("PLAYING", jdbc.queryForObject("SELECT status FROM games WHERE id = ?", String.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE game_id = ?", Integer.class, id));
    }
    @Test
    @DisplayName("랭킹 날짜는 KST 기준: 23:50은 그날, 00:10은 다음 날")
    void rankingDateUsesKst() {
        assertEquals(LocalDate.parse("2026-11-18"), GameRecordRepository.rankingDate(Instant.parse("2026-11-18T14:50:00Z")));
        assertEquals(LocalDate.parse("2026-11-19"), GameRecordRepository.rankingDate(Instant.parse("2026-11-18T15:10:00Z")));
    }
    @Test
    void weeklyGenerationIsDeterministicAndConcurrentRequestsCreateOneWeek() throws Exception {
        jdbc.update("UPDATE trade_areas SET centroid = ST_SetSRID(ST_MakePoint(129,39),4326)");
        var ready = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = java.util.stream.IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                ready.await();
                weekly.ensure(weekly.currentWeek());
                return weekly.preview();
            })).toList();
            ready.countDown();
            for (var future : futures) assertEquals(futures.getFirst().get(), future.get());
        }
        var week = weekly.currentWeek();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM weekly_challenges", Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT count(*) FROM weekly_data_pins WHERE source = 'seoul-area-sales'", Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT count(*) FROM weekly_data_pins WHERE source = 'seoul-area-stores'", Integer.class));
        assertTrue(jdbc.queryForObject("""
                SELECT ST_Contains(a.geom, w.geom) FROM weekly_challenges w JOIN trade_areas a USING (area_code)
                """, Boolean.class));
        String fingerprint = weeklyFingerprint(week);
        jdbc.execute("TRUNCATE weekly_challenges CASCADE");
        weekly.ensure(week);
        assertEquals(fingerprint, weeklyFingerprint(week));
        weekly.ensure(week.plusWeeks(1));
        assertFalse(fingerprint.equals(weeklyFingerprint(week.plusWeeks(1))));
    }

    private String weeklyFingerprint(LocalDate week) {
        return jdbc.queryForObject("""
                SELECT (to_jsonb(w) - 'created_at' - 'week_start')::text FROM weekly_challenges w WHERE week_start = ?
                """, String.class, week);
    }

    @Test
    void weeklyReplayKeepsCompetitionAreaSettingsAndPinsAfterUpdates() {
        jdbc.update("""
                INSERT INTO stores (store_id, small_code, geom, snapshot)
                SELECT 'weekly-near', sbiz_small_code, ST_SetSRID(ST_MakePoint(127,38),4326), 'fixture'
                FROM industry_mappings WHERE service_code = 'CS100010' AND match_type <> 'NONE' LIMIT 1
                """);
        // 넓이가 같지 않은 이웃 상권의 자치구 평균으로 2분기 매출을 대체한다.
        jdbc.update("""
                INSERT INTO trade_areas (area_code, name, district_code, geom, centroid)
                SELECT 'B', '테스트 인근 상권', district_code, geom, centroid FROM trade_areas WHERE area_code = 'A'
                """);
        jdbc.update("UPDATE area_sales_q SET area_code = 'B' WHERE quarter = '20232'");
        jdbc.update("UPDATE area_stores_q SET area_code = 'B' WHERE quarter = '20232'");
        var first = weekly.create(user, "first", weekly.currentWeek(), null, null);
        assertEquals(1, first.shop().rivalCount());
        var firstResults = new java.util.ArrayList<QuarterOutcome>();
        while (repository.state(first.gameId(), user).status().equals("PLAYING")) {
            firstResults.add(next(first.gameId(), "first-" + firstResults.size()).result());
        }
        jdbc.update("DELETE FROM stores");
        jdbc.update("UPDATE trade_areas SET name = '변경', district_code = '11110', area_type_name = '변경'");
        jdbc.update("UPDATE data_versions SET status = 'READY' WHERE id IN (101, 102)");
        jdbc.update("INSERT INTO data_versions (id, source, period, status) VALUES (301, 'seoul-area-sales', '20231', 'ACTIVE'), (302, 'seoul-area-sales', '20232', 'ACTIVE')");
        jdbc.update("UPDATE game_settings SET value = '1'::jsonb WHERE key = 'initialCapital'");
        try {
            var another = auth.create();
            var second = weekly.create(another.userId(), "second", weekly.currentWeek(), null, null);
            assertEquals(first.owner(), second.owner());
            assertEquals(first.shop(), second.shop());
            assertEquals(first.cash(), second.cash());
            assertEquals(List.of(101L, 102L, 103L, 104L, 105L, 106L, 201L, 202L, 203L, 204L, 205L, 206L),
                    jdbc.queryForList("SELECT version_id FROM game_data_pins WHERE game_id = ? ORDER BY version_id", Long.class, second.gameId()));
            var secondResults = new java.util.ArrayList<QuarterOutcome>();
            while (repository.state(second.gameId(), another.userId()).status().equals("PLAYING")) {
                var state = repository.state(second.gameId(), another.userId());
                games.decision(state.gameId(), another.userId(), state.currentTurn(), new GameTypes.Decision(
                        GameTypes.Price.NORMAL, 10, 2, 1000000, GameTypes.Activity.MENU_DEV));
                secondResults.add(advance.advance(state.gameId(), another.userId(), "second-" + state.currentTurn(), state.version()).result());
            }
            assertTrue(firstResults.size() >= 2, "대체 매출 분기까지 진행해야 한다");
            assertEquals(firstResults, secondResults);
            assertEquals(gameRecords.summary(first.gameId()).totalProfit(), gameRecords.summary(second.gameId()).totalProfit());
            assertEquals(1, gameRecords.summary(second.gameId()).weeklyRank());
        } finally {
            jdbc.update("UPDATE game_settings SET value = '50000000'::jsonb WHERE key = 'initialCapital'");
        }
    }

    @Test
    void weeklyHttpValidatesNamesWeekAndAuthenticationAndReplaysKey() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity()).build();
        String week = weekly.currentWeek().toString();
        String input = json.writeValueAsString(java.util.Map.of("weekStart", week));
        mvc.perform(get("/api/weekly")).andExpect(status().isOk()).andExpect(jsonPath("$.weekStart").value(week));
        mvc.perform(post("/api/weekly").header("Idempotency-Key", "test").contentType("application/json").content(input))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/weekly").header("X-Guest-Token", token).contentType("application/json").content(input))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/weekly").header("X-Guest-Token", token).header("Idempotency-Key", "test")
                .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/weekly").header("X-Guest-Token", token).header("Idempotency-Key", "test")
                .contentType("application/json").content(json.writeValueAsString(java.util.Map.of(
                        "weekStart", week, "shopName", "가".repeat(81))))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/weekly").header("X-Guest-Token", token).header("Idempotency-Key", "test")
                .contentType("application/json").content(json.writeValueAsString(java.util.Map.of(
                        "weekStart", weekly.currentWeek().minusWeeks(1).toString()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WEEK_CHANGED"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM games", Integer.class));
        var request = post("/api/weekly").header("Authorization", "Bearer " + token).header("Idempotency-Key", "test")
                .contentType("application/json").content(input);
        String response = mvc.perform(request).andExpect(status().isCreated()).andExpect(jsonPath("$.weekly.weekStart").value(week))
                .andExpect(jsonPath("$.pendingDecision").value(true)).andReturn().getResponse().getContentAsString();
        var repeated = mvc.perform(request).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        // jsonb는 객체 키 순서를 바꿀 수 있으므로 필드 값을 비교한다.
        assertEquals(json.readTree(response), json.readTree(repeated));
        mvc.perform(get("/api/weekly/rankings")).andExpect(status().isOk()).andExpect(jsonPath("$.entries").isEmpty());
        mvc.perform(get("/api/weekly/rankings").param("week", weekly.currentWeek().minusWeeks(3).toString())).andExpect(status().isOk());
        mvc.perform(get("/api/weekly/rankings").param("week", weekly.currentWeek().minusWeeks(4).toString())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/weekly/rankings").param("week", weekly.currentWeek().plusDays(1).toString())).andExpect(status().isBadRequest());
    }

    @Test
    void weeklyRanksOnlyBestCompletedRecordPerUserWithAllScoreTiebreakers() {
        long low = weeklyRecord(user, 3, 90, 60, 4);
        long best = weeklyRecord(user, 4, 10, 5, 2);
        long bestQuarter = weeklyRecord(auth.create().userId(), 4, 10, 7, 1);
        long profit = weeklyRecord(auth.create().userId(), 4, 11, 4, 1);
        long tie = weeklyRecord(auth.create().userId(), 4, 10, 5, 2);
        long shops = weeklyRecord(auth.create().userId(), 4, 10, 5, 3);
        weekly.create(auth.create().userId(), "not-ended", weekly.currentWeek(), null, null);
        var entries = weekly.rankings(null, null).entries();
        assertEquals(List.of(profit, bestQuarter, shops, best, tie), entries.stream().map(e -> e.gameId()).toList());
        assertEquals(List.of(1, 2, 3, 4, 4), entries.stream().map(e -> e.rank()).toList());
        assertEquals(6, weekly.preview().recordCount());
        assertEquals(profit, weekly.preview().leader().gameId());
        assertNull(gameRecords.summary(low).weeklyRank());
        assertEquals(4, gameRecords.summary(best).weeklyRank());
    }

    private long weeklyRecord(long player, int survival, long profit, long best, int shops) {
        long id = weekly.create(player, UUID.randomUUID().toString(), weekly.currentWeek(), null, null).gameId();
        jdbc.update("UPDATE games SET status = 'ENDED', ending_type = 'SOLD' WHERE id = ?", id);
        gameRecords.insert(id, "SOLD", 0L, Instant.now());
        jdbc.update("""
                UPDATE game_records SET survived_quarters = ?, total_profit = ?, best_quarter_profit = ?, shop_count = ?
                WHERE game_id = ?
                """, survival, profit, best, shops, id);
        return id;
    }

    @Test
    void rankingLinksOnlyExposeActiveRecordPostsInEveryRankingKind() {
        long id = weeklyRecord(user, 4, 10, 5, 1);
        Instant now = Instant.now();
        rankingBatch.refresh(now);
        assertRankingPost(now, id, null);
        long postId = jdbc.queryForObject("""
                INSERT INTO posts (category, title, content, author_id, game_id, ending_type, service_code, service_name,
                        area_code, area_name, shop_name, owner_name, survived_quarters, total_profit)
                SELECT 'RECORD', '공개 후기', '기록을 남겨요.', user_id, game_id, ending_type, service_code, service_name,
                       area_code, area_name, shop_name, owner_name, survived_quarters, total_profit
                FROM game_records WHERE game_id = ? RETURNING id
                """, Long.class, id);
        assertRankingPost(now, id, postId);
        jdbc.update("UPDATE posts SET status = 'HIDDEN', hidden_at = now() WHERE id = ?", postId);
        assertRankingPost(now, id, null);
        jdbc.update("UPDATE posts SET status = 'DELETED', deleted_at = now() WHERE id = ?", postId);
        assertRankingPost(now, id, null);
    }

    private void assertRankingPost(Instant now, long id, Long expected) {
        var date = GameRecordRepository.rankingDate(now);
        var kind = com.seah.startupsim.ranking.RankingKind.class;
        var keys = List.of("", "CS100010", "A");
        for (var value : kind.getEnumConstants()) {
            var entry = rankings.entries(date, value, keys.get(value.ordinal()), 10).getFirst();
            assertEquals(id, entry.gameId());
            assertEquals(expected, entry.recordPostId());
        }
        var entry = weekly.rankings(null, null).entries().getFirst();
        assertEquals(id, entry.gameId());
        assertEquals(expected, entry.recordPostId());
    }
    @Test
    void weeklyOnlyPinsProtectReadyVersionsWhileUnusedDataCanBePurged() {
        weekly.preview();
        jdbc.update("UPDATE data_versions SET status = 'READY' WHERE id = 101");
        jdbc.update("INSERT INTO data_versions (id, source, period, status) VALUES (300, 'seoul-area-sales', '20243', 'READY')");
        jdbc.update("INSERT INTO area_sales_q (quarter, area_code, service_code, sales_amount, version_id) VALUES ('20243','A','CS100010',999,300)");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM game_data_pins", Integer.class));
        assertEquals(List.of(300L), purge.preview().stream().map(row -> row.id()).toList());
        assertEquals(1, purge.purge());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM area_sales_q WHERE version_id=101", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM area_sales_q WHERE version_id=300", Integer.class));
    }

    @Test
    void mondayRejectsSundayPreviewEvenIfPreviousRequestSucceeded() {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        org.mockito.Mockito.when(clock.instant()).thenReturn(Instant.parse("2026-12-06T14:59:59Z"));
        var timed = new WeeklyService(repository, copy, rankings, conditions, clock, transactions);
        var previous = timed.preview().weekStart();
        var original = timed.create(user, "same-key", previous, null, null);
        org.mockito.Mockito.when(clock.instant()).thenReturn(Instant.parse("2026-12-06T15:00:00Z"));
        var conflict = assertThrows(GameException.class, () -> timed.create(user, "same-key", previous, null, null));
        assertEquals("WEEK_CHANGED", conflict.code);
        assertFalse(conditions.exists(previous.plusWeeks(1)));
        var next = timed.create(user, "new-key", timed.preview().weekStart(), null, null);
        assertFalse(original.gameId() == next.gameId());
        assertEquals(previous.plusWeeks(1), next.weekly().weekStart());
    }

    @Test
    void publicPreviewTemporarilyCachesOnlyMissingDataAndRetriesAfterTenMinutes() {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        Instant first = Instant.parse("2026-12-06T14:40:00Z");
        org.mockito.Mockito.when(clock.instant()).thenReturn(first);
        var timed = new WeeklyService(repository, copy, rankings, conditions, clock, transactions);
        jdbc.update("UPDATE data_versions SET status = 'READY' WHERE source = 'seoul-area-sales'");
        assertEquals("WEEKLY_UNAVAILABLE", assertThrows(GameException.class, timed::preview).code);
        jdbc.update("UPDATE data_versions SET status = 'ACTIVE' WHERE source = 'seoul-area-sales'");
        org.mockito.Mockito.when(clock.instant()).thenReturn(first.plusSeconds(599));
        assertEquals("WEEKLY_UNAVAILABLE", assertThrows(GameException.class, timed::preview).code);
        assertTrue(timed.rankings(timed.currentWeek().minusWeeks(1), null).entries().isEmpty());
        org.mockito.Mockito.when(clock.instant()).thenReturn(first.plusSeconds(600));
        assertEquals(timed.currentWeek(), timed.preview().weekStart());
    }

    @Test
    void weeklyMissionCandidatesRespectCalendarBeforeDeterministicSelection() {
        assertEquals(List.of(Mission.PROFIT_100M, Mission.AREA_TOP3), List.of(WeeklyConditions.missionCandidates(3)));
        assertEquals(List.of(Mission.PROFIT_100M, Mission.AREA_TOP3, Mission.BLACK_4), List.of(WeeklyConditions.missionCandidates(6)));
        assertTrue(List.of(WeeklyConditions.missionCandidates(7)).contains(Mission.SECOND_SHOP));
        assertEquals(List.of(Mission.values()), List.of(WeeklyConditions.missionCandidates(12)));
        jdbc.update("UPDATE data_versions SET status = 'READY' WHERE source = 'seoul-area-sales' AND period > '20231'");
        assertTrue(List.of("PROFIT_100M", "AREA_TOP3").contains(weekly.preview().mission().code()));
    }
}
