package com.seah.startupsim.game;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 편집용 최신 정의와 통계를 읽고, 게시할 정의를 검증한다. 게임은 콘텐츠 버전을 읽는다. */
@Repository
public class EventDefinitionRepository {
    private static final Logger LOG = LoggerFactory.getLogger(EventDefinitionRepository.class);
    private static final String TURNING_POINTS = """
            SELECT p.id, p.rev, jsonb_build_object(
                'code', p.code, 'title', p.title, 'description', p.description,
                'tier', p.tier, 'source', p.source,
                'conditionExpr', p.condition_expr, 'baseProbability', p.base_probability,
                'statBonus', p.stat_bonus, 'probMin', p.prob_min, 'probMax', p.prob_max,
                'cooldownQuarters', p.cooldown_quarters, 'maxFires', p.max_fires,
                'minTurn', p.min_turn, 'priority', p.priority, 'enabled', p.enabled,
                'options', (SELECT jsonb_agg(jsonb_build_object(
                    'orderNo', o.order_no, 'label', o.label, 'successFormula', o.success_formula,
                    'onSuccess', o.on_success, 'onFail', o.on_fail,
                    'successText', o.success_text, 'failText', o.fail_text) ORDER BY o.order_no)
                    FROM turning_point_options o WHERE o.turning_point_id = p.id))::text AS definition,
                coalesce((SELECT jsonb_object_agg(o.order_no, o.id) FROM turning_point_options o
                    WHERE o.turning_point_id = p.id), '{}'::jsonb)::text AS option_ids
            FROM turning_points p WHERE (NOT ? OR p.enabled) ORDER BY p.priority DESC, p.code
            """;
    private static final String REACTIONS = """
            SELECT id, rev, jsonb_build_object('code', code, 'kind', kind, 'author', author,
                'rating', rating, 'weight', weight, 'enabled', enabled,
                'conditionExpr', condition_expr, 'text', body)::text AS definition, '{}' AS option_ids
            FROM reaction_templates WHERE (NOT ? OR enabled) ORDER BY code
            """;
    private static final String MOMENTS = """
            SELECT id, rev, jsonb_build_object('code', code, 'title', title, 'stat', stat,
                'difficulty', difficulty, 'weight', weight, 'enabled', enabled,
                'conditionExpr', condition_expr, 'successText', success_text,
                'failText', fail_text, 'onSuccess', on_success, 'onFail', on_fail)::text AS definition, '{}' AS option_ids
            FROM moment_templates WHERE (NOT ? OR enabled) ORDER BY code
            """;

    public record Definition(long id, int rev, JsonNode data, Map<Integer, Long> optionIds) {
        public Definition {
            optionIds = Map.copyOf(optionIds);
        }

        public Definition(long id, int rev, JsonNode data) {
            this(id, rev, data, Map.of());
        }
        public String code() {
            return data.get("code").asString();
        }
    }

    /** 관리자 화면이 다루는 정의 종류. 테이블 이름은 고정 목록에서만 고른다. */
    public enum Kind {
        TURNING_POINT("turning_points", TURNING_POINTS),
        REACTION("reaction_templates", REACTIONS),
        MOMENT("moment_templates", MOMENTS);

        private final String table;
        private final String select;

        Kind(String table, String select) {
            this.table = table;
            this.select = select;
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EventDefinitionValidator validator;

    public EventDefinitionRepository(JdbcTemplate jdbc, ObjectMapper json, EventDefinitionValidator validator) {
        this.jdbc = jdbc;
        this.json = json;
        this.validator = validator;
    }

    public List<Definition> turningPoints() {
        return enabledValid(Kind.TURNING_POINT);
    }

    public List<Definition> reactions() {
        return enabledValid(Kind.REACTION);
    }

    public List<Definition> moments() {
        return enabledValid(Kind.MOMENT);
    }

    private List<Definition> enabledValid(Kind kind) {
        return raw(kind).stream().filter(definition -> definition.data().get("enabled").booleanValue())
                .filter(definition -> valid(kind, definition)).toList();
    }

    /** 부팅 때 편집 원본만 진단한다. 게시된 콘텐츠를 재검증하거나 변경하지 않는다. */
    @EventListener(ApplicationReadyEvent.class)
    public void validateAll() {
        for (Kind kind : Kind.values()) raw(kind).forEach(definition -> valid(kind, definition));
    }

    boolean valid(Kind kind, Definition definition) {
        try {
            switch (kind) {
                case TURNING_POINT -> validator.turningPoint(definition.data());
                case REACTION -> validator.reaction(definition.data());
                case MOMENT -> validator.moment(definition.data());
            }
            return true;
        } catch (GameException exception) {
            LOG.error("이벤트 정의 검증 실패: table={}, id={}, error={}", kind.table, definition.id(), exception.getMessage());
            return false;
        }
    }

    /** 관리자 목록과 콘텐츠 게시에 사용한다. 비활성·오류 정의까지 모두 읽는다. */
    public List<Definition> raw(Kind kind) {
        return jdbc.query(kind.select, (row, index) -> {
            Map<Integer, Long> ids = new LinkedHashMap<>();
            json.readTree(row.getString("option_ids")).properties().forEach(entry ->
                    ids.put(Integer.parseInt(entry.getKey()), entry.getValue().longValue()));
            return new Definition(row.getLong("id"), row.getInt("rev"), json.readTree(row.getString("definition")), ids);
        }, false);
    }

    public Definition raw(Kind kind, long id) {
        return raw(kind).stream().filter(definition -> definition.id() == id).findFirst()
                .orElseThrow(() -> new GameException(404, "NOT_FOUND", "정의를 찾을 수 없습니다."));
    }

    /** 최근 30일 전환점별 발생 수. */
    public Map<Long, Long> recentFires() {
        Map<Long, Long> counts = new LinkedHashMap<>();
        jdbc.query("""
                SELECT turning_point_id, count(*) AS fires FROM game_turning_points
                WHERE created_at > now() - interval '30 days' GROUP BY turning_point_id
                """, row -> {
                    counts.put(row.getLong("turning_point_id"), row.getLong("fires"));
                });
        return counts;
    }

    /** 활성 여부를 뒤집고 리비전을 올린다. 대기 중인 전환점 스냅샷은 그대로다. */
    public void toggle(Kind kind, long id) {
        int updated = jdbc.update("UPDATE " + kind.table + " SET enabled = NOT enabled, rev = rev + 1, updated_at = now() WHERE id = ?", id);
        if (updated == 0) {
            throw new GameException(404, "NOT_FOUND", "정의를 찾을 수 없습니다.");
        }
    }

    /** 호출자가 검증을 끝낸 정의를 저장한다. code는 바꿀 수 없고 리비전은 1 오른다. */
    public void update(Kind kind, Definition current, JsonNode data) {
        long id = current.id();
        if (!current.code().equals(data.get("code").asString())) {
            throw new GameException(400, "INVALID_EXPRESSION", "code: 코드는 바꿀 수 없습니다.");
        }
        boolean enabled = data.has("enabled") ? data.get("enabled").booleanValue() : current.data().get("enabled").booleanValue();
        switch (kind) {
            case TURNING_POINT -> updateTurningPoint(id, data, enabled);
            case REACTION -> jdbc.update("""
                    UPDATE reaction_templates SET kind = ?, author = ?, rating = ?, weight = ?, condition_expr = ?::jsonb,
                        body = ?, enabled = ?, rev = rev + 1, updated_at = now() WHERE id = ?
                    """, data.get("kind").asString(), data.get("author").asString(),
                    data.has("rating") && !data.get("rating").isNull() ? data.get("rating").intValue() : null,
                    integer(data, "weight", 10), json.writeValueAsString(data.get("conditionExpr")),
                    data.get("text").asString(), enabled, id);
            case MOMENT -> jdbc.update("""
                    UPDATE moment_templates SET title = ?, stat = ?, difficulty = ?, weight = ?, condition_expr = ?::jsonb,
                        success_text = ?, fail_text = ?, on_success = ?::jsonb, on_fail = ?::jsonb, enabled = ?,
                        rev = rev + 1, updated_at = now() WHERE id = ?
                    """, data.get("title").asString(), data.get("stat").asString(), data.get("difficulty").intValue(),
                    integer(data, "weight", 10), json.writeValueAsString(data.get("conditionExpr")),
                    data.get("successText").asString(), data.get("failText").asString(),
                    json.writeValueAsString(data.get("onSuccess")), json.writeValueAsString(data.get("onFail")), enabled, id);
        }
    }

    private void updateTurningPoint(long id, JsonNode data, boolean enabled) {
        jdbc.update("""
                UPDATE turning_points SET title = ?, description = ?, condition_expr = ?::jsonb, base_probability = ?,
                    stat_bonus = ?::jsonb, prob_min = ?, prob_max = ?, cooldown_quarters = ?, max_fires = ?,
                    min_turn = ?, priority = ?, enabled = ?, tier = ?, source = ?, rev = rev + 1, updated_at = now() WHERE id = ?
                """, data.get("title").asString(), data.has("description") ? data.get("description").asString() : "",
                json.writeValueAsString(data.get("conditionExpr")), data.get("baseProbability").doubleValue(),
                data.has("statBonus") ? json.writeValueAsString(data.get("statBonus")) : "[]",
                data.has("probMin") ? data.get("probMin").doubleValue() : 0,
                data.has("probMax") ? data.get("probMax").doubleValue() : 1,
                integer(data, "cooldownQuarters", 4), integer(data, "maxFires", 1), integer(data, "minTurn", 0),
                integer(data, "priority", 50), enabled,
                data.get("tier").asString(), data.get("source").asString(), id);
        List<Integer> orders = new ArrayList<>();
        for (JsonNode option : data.get("options")) {
            orders.add(option.get("orderNo").intValue());
            jdbc.update("""
                    INSERT INTO turning_point_options
                        (turning_point_id, order_no, label, success_formula, on_success, on_fail, success_text, fail_text)
                    VALUES (?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?)
                    ON CONFLICT (turning_point_id, order_no) DO UPDATE SET label = excluded.label,
                        success_formula = excluded.success_formula, on_success = excluded.on_success,
                        on_fail = excluded.on_fail, success_text = excluded.success_text, fail_text = excluded.fail_text
                    """, id, option.get("orderNo").intValue(), option.get("label").asString(),
                    json.writeValueAsString(option.get("successFormula")), json.writeValueAsString(option.get("onSuccess")),
                    json.writeValueAsString(option.get("onFail")), option.get("successText").asString(),
                    option.get("failText").asString());
        }
        for (int order = 1; order <= 3; order++) {
            if (!orders.contains(order)) {
                jdbc.update("DELETE FROM turning_point_options WHERE turning_point_id = ? AND order_no = ?", id, order);
            }
        }
    }

    private static int integer(JsonNode data, String key, int fallback) {
        return data.has(key) && !data.get(key).isNull() ? data.get(key).intValue() : fallback;
    }

}
