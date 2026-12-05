package com.seah.startupsim.game;

import com.seah.startupsim.game.EventDefinitionRepository.Definition;
import com.seah.startupsim.game.EventDefinitionRepository.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

/** 편집용 원본 전체와 게시 당시 사용 가능 여부를 콘텐츠 문서 한 행에 고정한다. */
@Repository
public class ContentVersions {
    private static final int CACHE_SIZE = 4; // 임의 지정: 1GB 서버에서 최근 사용 4개만 보존.

    record Entry(Definition definition, boolean playable) {}
    record Document(List<Entry> turningPoints, List<Entry> reactions, List<Entry> moments) {
        Snapshot playable() {
            return new Snapshot(active(turningPoints), active(reactions), active(moments));
        }

        private static List<Definition> active(List<Entry> entries) {
            return entries.stream().filter(Entry::playable).map(Entry::definition).toList();
        }
    }
    record Snapshot(List<Definition> turningPoints, List<Definition> reactions, List<Definition> moments) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EventDefinitionRepository definitions;
    private final LinkedHashMap<Long, Snapshot> cache = new LinkedHashMap<>(CACHE_SIZE, 0.75f, true);

    public ContentVersions(JdbcTemplate jdbc, ObjectMapper json, EventDefinitionRepository definitions) {
        this.jdbc = jdbc;
        this.json = json;
        this.definitions = definitions;
    }

    /** 관리자 쓰기 트랜잭션의 첫 DB 작업. 다른 저장과 최신 버전 번호 부여를 직렬화한다. */
    public void lockPublishing() {
        jdbc.execute("LOCK TABLE content_versions IN SHARE ROW EXCLUSIVE MODE");
    }

    /** 호출자가 트랜잭션과 저장 직렬화를 보장한다. 읽을 때에는 새 관리 규칙으로 다시 걸러내지 않는다. */
    public long publish() {
        Document document = new Document(entries(Kind.TURNING_POINT), entries(Kind.REACTION), entries(Kind.MOMENT));
        return jdbc.queryForObject("INSERT INTO content_versions (snapshot) VALUES (?::jsonb) RETURNING id",
                Long.class, json.writeValueAsString(document));
    }

    private List<Entry> entries(Kind kind) {
        return definitions.raw(kind).stream().map(definition -> new Entry(definition,
                definition.data().get("enabled").booleanValue() && definitions.valid(kind, definition))).toList();
    }

    Snapshot get(long id) {
        synchronized (cache) {
            Snapshot found = cache.get(id);
            if (found != null) return found;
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
        return loaded;
    }

    private void remember(long id, Snapshot snapshot) {
        synchronized (cache) {
            cache.put(id, snapshot);
            if (cache.size() > CACHE_SIZE) cache.pollFirstEntry();
        }
    }
}
