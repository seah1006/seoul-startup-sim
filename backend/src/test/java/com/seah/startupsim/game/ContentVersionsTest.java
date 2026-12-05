package com.seah.startupsim.game;

import com.seah.startupsim.game.ContentVersions.Document;
import com.seah.startupsim.game.ContentVersions.Entry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ContentVersionsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SQL = "SELECT snapshot::text FROM content_versions WHERE id = ?";
    private static final String POINT = """
            {"code":"P","enabled":true,"conditionExpr":{},"baseProbability":0.5,"statBonus":[],"probMin":0,"probMax":1,
             "minTurn":0,"maxFires":1,"cooldownQuarters":0,"priority":1,
             "options":[{"orderNo":1,"label":"가","successFormula":{"base":0.5,"min":0,"max":1},
                         "onSuccess":[{"type":"CASH","amount":1,"memo":"m"}],"onFail":[],"successText":"s","failText":"f"}]}
            """;

    @Test
    void cachedVersionLoadsOnceAndCallersGetPrivateCopies() {
        var jdbc = mock(JdbcTemplate.class);
        var authoring = mock(EventDefinitionRepository.class);
        var versions = new ContentVersions(jdbc, JSON, authoring);
        when(jdbc.queryForObject(SQL, String.class, 15L)).thenReturn("""
                {"turningPoints":[{"definition":{"id":7,"rev":2,"data":%s,"optionIds":{"1":70}},"playable":true}],
                 "reactions":[],"moments":[]}
                """.formatted(POINT));
        var first = versions.get(15L);
        // 한 게임이 받은 트리를 바꿔도 캐시와 다른 게임의 판정에는 영향이 없어야 한다.
        ((ObjectNode) first.turningPoints().getFirst().data()).put("baseProbability", 0);
        var second = versions.get(15L);
        assertNotSame(first.turningPoints().getFirst().data(), second.turningPoints().getFirst().data());
        assertEquals(0.5, second.turningPoints().getFirst().data().get("baseProbability").doubleValue());
        assertEquals(Map.of(1, 70L), second.turningPoints().getFirst().optionIds());
        assertThrows(UnsupportedOperationException.class, () -> second.turningPoints().clear());
        verify(jdbc, times(1)).queryForObject(SQL, String.class, 15L);
        verifyNoInteractions(authoring);
        assertThrows(ContentVersions.NotBootstrapped.class, () -> versions.get(null));
    }

    @Test
    void cacheKeepsSixteenMostRecentVersions() {
        var jdbc = mock(JdbcTemplate.class);
        var versions = new ContentVersions(jdbc, JSON, mock(EventDefinitionRepository.class));
        for (long id = 1; id <= 17; id++) {
            when(jdbc.queryForObject(SQL, String.class, id)).thenReturn("{\"turningPoints\":[],\"reactions\":[],\"moments\":[]}");
        }
        for (long id = 1; id <= 17; id++) versions.get(id);
        for (long id = 2; id <= 17; id++) versions.get(id);
        versions.get(1L);
        verify(jdbc, times(2)).queryForObject(SQL, String.class, 1L);
        verify(jdbc, times(1)).queryForObject(SQL, String.class, 17L);
        assertEquals(16, ContentVersions.CACHE_SIZE);
    }

    @Test
    void checksumIgnoresKeyOrderButNotValues() {
        String a = ContentVersions.canonical(JSON.readTree("{\"b\":1,\"a\":{\"y\":[2,1],\"x\":true}}"));
        String b = ContentVersions.canonical(JSON.readTree("{\"a\":{\"x\":true,\"y\":[2,1]},\"b\":1}"));
        String c = ContentVersions.canonical(JSON.readTree("{\"a\":{\"x\":true,\"y\":[1,2]},\"b\":1}"));
        assertEquals(a, b);
        assertEquals(ContentVersions.sha256(a), ContentVersions.sha256(b));
        assertTrue(!ContentVersions.sha256(a).equals(ContentVersions.sha256(c)));
    }

    @Test
    void publishRejectsPlayableDefinitionTheEngineCannotRun() {
        var good = new EventDefinitionRepository.Definition(7, 1, JSON.readTree(POINT), Map.of(1, 70L));
        ContentVersions.verifyExecutable(new Document(List.of(new Entry(good, true)), List.of(), List.of()));

        var unknownEffect = (ObjectNode) JSON.readTree(POINT);
        ((ObjectNode) unknownEffect.get("options").get(0)).set("onFail", JSON.readTree("[{\"type\":\"TELEPORT\"}]"));
        var broken = new EventDefinitionRepository.Definition(8, 1, unknownEffect, Map.of(1, 80L));
        var missingOption = new EventDefinitionRepository.Definition(9, 1, JSON.readTree(POINT), Map.of());
        var exception = assertThrows(GameException.class, () -> ContentVersions.verifyExecutable(
                new Document(List.of(new Entry(broken, true), new Entry(missingOption, true)), List.of(), List.of())));
        assertEquals("CONTENT_NOT_EXECUTABLE", exception.code);
        // 사용 불가(끔·검증 실패) 정의는 엔진이 실행하지 않으므로 게시를 막지 않는다.
        ContentVersions.verifyExecutable(new Document(List.of(new Entry(broken, false)), List.of(), List.of()));
    }
}
