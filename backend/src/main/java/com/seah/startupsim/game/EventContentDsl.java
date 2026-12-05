package com.seah.startupsim.game;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** 이미 검증되어 게시된 버전과 기존 사건 payload용 DSL 해석기. 과거 문법과 실행 의미를 보존한다. */
final class EventContentDsl {
    private EventContentDsl() {}

    static EventDsl.Condition condition(JsonNode node) {
        if (node.isEmpty()) return new EventDsl.Always();
        if (node.has("all") || node.has("any")) {
            boolean all = node.has("all");
            List<EventDsl.Condition> children = new ArrayList<>();
            node.get(all ? "all" : "any").forEach(child -> children.add(condition(child)));
            return new EventDsl.Group(all, children);
        }
        if (node.has("not")) return new EventDsl.Negation(condition(node.get("not")));
        return new EventDsl.Comparison(node.get("var").asString(), node.get("op").asString(), literal(node.get("value")));
    }

    private static Object literal(JsonNode value) {
        if (value.isNumber()) return value.decimalValue();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isString()) return value.asString();
        if (value.isArray()) {
            List<Object> literals = new ArrayList<>();
            value.forEach(element -> literals.add(literal(element)));
            return List.copyOf(literals);
        }
        throw new IllegalStateException("알 수 없는 콘텐츠 조건 값입니다.");
    }

    static EventDsl.Formula formula(JsonNode node) {
        List<EventDsl.StatBonus> bonuses = new ArrayList<>();
        if (node.has("statBonus")) node.get("statBonus").forEach(item -> bonuses.add(
                new EventDsl.StatBonus(item.get("stat").asString(), item.get("per10").doubleValue())));
        return new EventDsl.Formula(node.get("base").doubleValue(), bonuses,
                node.get("min").doubleValue(), node.get("max").doubleValue());
    }

    /** 전환점 정의의 발생 확률 필드를 공식 노드로 모은다. 엔진과 게시 검증이 같은 함수를 쓴다. */
    static JsonNode fireFormula(JsonNode data) {
        var formula = JsonNodeFactory.instance.objectNode();
        formula.set("base", data.get("baseProbability"));
        formula.set("statBonus", data.get("statBonus"));
        formula.set("min", data.get("probMin"));
        formula.set("max", data.get("probMax"));
        return formula;
    }

    static List<EventDsl.Effect> effects(JsonNode nodes) {
        List<EventDsl.Effect> effects = new ArrayList<>();
        for (JsonNode node : nodes) {
            effects.add(switch (node.get("type").asString()) {
                case "CASH" -> new EventDsl.Cash(node.get("amount").longValue(), node.get("memo").asString());
                case "STAT" -> new EventDsl.Stat(node.get("stat").asString(), node.get("delta").intValue());
                case "MODIFIER" -> new EventDsl.ModifierEffect(node.get("target").asString(), node.get("mode").asString(),
                        node.get("value").doubleValue(), node.get("quarters").intValue(), node.get("label").asString());
                case "FLAG" -> new EventDsl.Flag(node.get("flag").asString(), node.get("value").booleanValue());
                case "SHOP_COUNT" -> new EventDsl.ShopCount(node.get("delta").intValue());
                case "RIVAL_ADD" -> new EventDsl.RivalAdd(node.get("count").intValue(), node.get("franchise").booleanValue());
                case "TEXT" -> new EventDsl.Text(node.get("text").asString());
                default -> throw new IllegalStateException("알 수 없는 콘텐츠 효과입니다.");
            });
        }
        return List.copyOf(effects);
    }
}
