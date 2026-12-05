package com.seah.startupsim.game;

import com.seah.startupsim.game.EventDefinitionRepository.Definition;
import com.seah.startupsim.game.EventDefinitionRepository.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * 편집용 원본 전체와 게시 당시 사용 가능 여부를 콘텐츠 문서 한 행에 고정한다.
 *
 * <p>게시 경로는 관리자 저장·토글과 기동 부트스트랩({@link ContentBootstrap}) 둘뿐이며, 둘 다 같은 advisory lock과
 * 같은 정규화·체크섬 함수를 쓴다. 최신 버전과 내용이 같으면 새 버전을 만들지 않는다.
 */
@Repository
public class ContentVersions {
    private static final Logger LOG = LoggerFactory.getLogger(ContentVersions.class);
    /** 임의 지정: 1GB 서버(앱 힙 256MB)에서 최근 사용 16개 버전만 메모리에 보존한다. */
    static final int CACHE_SIZE = 16;
    /** 임의 지정: 콘텐츠 게시를 직렬화하는 PostgreSQL advisory lock 키. */
    static final long PUBLISH_LOCK = 0x5353_0017L;

    record Entry(Definition definition, boolean playable) {}
    record Document(List<Entry> turningPoints, List<Entry> reactions, List<Entry> moments) {
        Snapshot playable() {
            return new Snapshot(active(turningPoints), active(reactions), active(moments));
        }

        private static List<Definition> active(List<Entry> entries) {
            return entries.stream().filter(Entry::playable).map(Entry::definition).toList();
        }
    }
    record Snapshot(List<Definition> turningPoints, List<Definition> reactions, List<Definition> moments) {
        /** 캐시 원본을 호출자와 공유하지 않도록 JSON 트리를 깊은 복사한다. 목록·선택지 맵은 이미 불변이다. */
        Snapshot copy() {
            return new Snapshot(copy(turningPoints), copy(reactions), copy(moments));
        }

        private static List<Definition> copy(List<Definition> definitions) {
            return definitions.stream().map(definition -> new Definition(definition.id(), definition.rev(),
                    definition.data().deepCopy(), definition.optionIds())).toList();
        }
    }

    /** 게임이나 주간 조건에 콘텐츠 버전이 없을 때. 기동 부트스트랩이 끝나지 않은 상태에서만 생긴다. */
    public static class NotBootstrapped extends IllegalStateException {
        NotBootstrapped(String what) {
            super("콘텐츠 버전 부트스트랩이 끝나지 않았습니다(" + what + "의 content_version_id가 NULL). "
                    + "라이브 정의로 대신 진행하지 않습니다.");
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EventDefinitionRepository definitions;
    // 값은 외부에 내보내지 않는다. get()은 항상 깊은 복사본을 돌려준다.
    private final LinkedHashMap<Long, Snapshot> cache = new LinkedHashMap<>(CACHE_SIZE, 0.75f, true);

    public ContentVersions(JdbcTemplate jdbc, ObjectMapper json, EventDefinitionRepository definitions) {
        this.jdbc = jdbc;
        this.json = json;
        this.definitions = definitions;
    }

    /** 트랜잭션 범위 advisory lock. 관리자 저장, 기동 부트스트랩, 다른 인스턴스의 게시를 서로 직렬화한다. */
    public void lockPublishing() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", PUBLISH_LOCK);
    }

    /**
     * 라이브 정의의 정규화 사본이 최신 버전과 다르면 새 버전을 게시하고, 같으면 최신 버전 id를 그대로 돌려준다.
     * 엔진 해석기로 실행할 수 없는 정의가 사용 가능으로 표시되면 게시하지 않고 {@link GameException}을 던진다.
     */
    @Transactional
    public long publish() {
        lockPublishing();
        Document document = new Document(entries(Kind.TURNING_POINT), entries(Kind.REACTION), entries(Kind.MOMENT));
        String canonical = canonical(json.valueToTree(document));
        String checksum = sha256(canonical);
        var latest = jdbc.queryForList("SELECT id, checksum FROM content_versions ORDER BY id DESC LIMIT 1");
        if (!latest.isEmpty() && checksum.equals(latest.getFirst().get("checksum"))) {
            return ((Number) latest.getFirst().get("id")).longValue();
        }
        verifyExecutable(document);
        long id = jdbc.queryForObject("INSERT INTO content_versions (checksum, snapshot) VALUES (?, ?::jsonb) RETURNING id",
                Long.class, checksum, canonical);
        LOG.info("콘텐츠 버전 게시: id={}, checksum={}", id, checksum);
        return id;
    }

    private List<Entry> entries(Kind kind) {
        return definitions.raw(kind).stream().map(definition -> new Entry(definition,
                definition.data().get("enabled").booleanValue() && definitions.valid(kind, definition))).toList();
    }

    /** 키를 재귀적으로 정렬한 압축 JSON. 배열 순서(우선순위·코드 정렬)는 의미가 있으므로 유지한다. */
    static String canonical(JsonNode node) {
        return sorted(node).toString();
    }

    private static JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            var keys = new TreeMap<String, JsonNode>();
            node.properties().forEach(entry -> keys.put(entry.getKey(), sorted(entry.getValue())));
            var copy = JsonNodeFactory.instance.objectNode();
            keys.forEach(copy::set);
            return copy;
        }
        if (node.isArray()) {
            var copy = JsonNodeFactory.instance.arrayNode();
            node.forEach(element -> copy.add(sorted(element)));
            return copy;
        }
        return node;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 엔진이 실제로 쓰는 해석기(EventContentDsl)와 필드 접근으로 사용 가능 정의를 한 번씩 해석해 본다. */
    static void verifyExecutable(Document document) {
        List<String> failures = new ArrayList<>();
        check(document.turningPoints(), failures, ContentVersions::turningPoint);
        check(document.reactions(), failures, definition -> {
            EventContentDsl.condition(definition.data().get("conditionExpr"));
            number(definition.data(), "weight");
        });
        check(document.moments(), failures, definition -> {
            JsonNode data = definition.data();
            EventContentDsl.condition(data.get("conditionExpr"));
            EventContentDsl.effects(data.get("onSuccess"));
            EventContentDsl.effects(data.get("onFail"));
            number(data, "weight");
            number(data, "difficulty");
        });
        if (!failures.isEmpty()) {
            throw new GameException(400, "CONTENT_NOT_EXECUTABLE",
                    "엔진에서 실행할 수 없는 정의가 있어 게시하지 않았습니다: " + String.join(", ", failures));
        }
    }

    private static void turningPoint(Definition definition) {
        JsonNode data = definition.data();
        EventContentDsl.condition(data.get("conditionExpr"));
        EventContentDsl.formula(EventContentDsl.fireFormula(data));
        for (String field : List.of("minTurn", "maxFires", "cooldownQuarters", "priority")) number(data, field);
        for (JsonNode option : data.get("options")) {
            int order = number(option, "orderNo").intValue();
            if (definition.optionIds().get(order) == null) throw new IllegalStateException("선택지 id 없음 #" + order);
            EventContentDsl.formula(option.get("successFormula"));
            EventContentDsl.effects(option.get("onSuccess"));
            EventContentDsl.effects(option.get("onFail"));
        }
    }

    private static JsonNode number(JsonNode data, String field) {
        JsonNode value = data.get(field);
        if (value == null || !value.isNumber()) throw new IllegalStateException(field + " 숫자 아님");
        return value;
    }

    private static void check(List<Entry> entries, List<String> failures, java.util.function.Consumer<Definition> parse) {
        for (Entry entry : entries) {
            if (!entry.playable()) continue;
            try {
                parse.accept(entry.definition());
            } catch (RuntimeException exception) {
                failures.add(entry.definition().code() + "(" + exception.getClass().getSimpleName() + ": "
                        + exception.getMessage() + ")");
            }
        }
    }

    /** 게임에 고정된 버전을 읽는다. NULL이면 라이브 정의로 대신하지 않고 실패한다. */
    Snapshot get(Long id) {
        if (id == null) throw new NotBootstrapped("게임");
        synchronized (cache) {
            Snapshot found = cache.get(id);
            if (found != null) return found.copy();
        }
        // JDBC를 호출하는 동안 JVM 잠금을 잡지 않는다. 동시 미스는 중복 로드를 허용한다.
        String stored = jdbc.queryForObject("SELECT snapshot::text FROM content_versions WHERE id = ?", String.class, id);
        Snapshot loaded = json.readValue(stored, Document.class).playable();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 같은 트랜잭션이 게시한 행을 읽었더라도 롤백된 값을 전역 캐시에 남기지 않는다.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { remember(id, loaded); }
            });
        } else {
            remember(id, loaded);
        }
        return loaded.copy();
    }

    private void remember(long id, Snapshot snapshot) {
        synchronized (cache) {
            cache.put(id, snapshot);
            if (cache.size() > CACHE_SIZE) cache.pollFirstEntry();
        }
    }

}
