package com.seah.startupsim.game;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 기동 시 콘텐츠 버전 부트스트랩. Flyway 마이그레이션이 끝난 뒤, 웹 서버가 요청을 받기 전에 한 번 실행한다.
 *
 * <p>실행 시점: {@link SmartInitializingSingleton#afterSingletonsInstantiated()}는 refresh()의
 * finishBeanFactoryInitialization 단계 끝에서 모든 비지연 싱글턴(Flyway 마이그레이션 초기화 빈 포함)이 만들어진 뒤
 * 호출된다. 내장 웹 서버의 커넥터는 그 다음 finishRefresh 단계의 WebServerStartStopLifecycle.start()에서 열린다.
 * 여기서 예외가 나면 컨텍스트 기동이 실패해 포트를 열지 않는다.
 *
 * <ol>
 *   <li>라이브 정의의 정규화 사본이 최신 버전과 다르거나 버전이 없으면 새 버전을 게시한다(SQL 마이그레이션 콘텐츠 변경 반영).</li>
 *   <li>content_version_id가 NULL인 게임·주간 조건(기능 도입 전 데이터)을 첫 버전(가장 작은 id)에 고정한다.</li>
 * </ol>
 * 두 단계를 한 트랜잭션에서 게시용 advisory lock을 잡고 수행하므로 여러 인스턴스가 동시에 떠도 버전이 중복되지 않는다.
 */
@Component
public class ContentBootstrap implements SmartInitializingSingleton {
    private static final Logger LOG = LoggerFactory.getLogger(ContentBootstrap.class);

    public record Result(long firstVersion, long latestVersion, int pinnedGames, int pinnedWeeks) {}

    private final ContentVersions versions;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public ContentBootstrap(ContentVersions versions, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.versions = versions;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Override
    public void afterSingletonsInstantiated() {
        Result result = run();
        LOG.info("콘텐츠 버전 부트스트랩 완료: first={}, latest={}, pinnedGames={}, pinnedWeeks={}",
                result.firstVersion(), result.latestVersion(), result.pinnedGames(), result.pinnedWeeks());
    }

    public Result run() {
        return transaction.execute(status -> {
            versions.lockPublishing();
            Long existing = jdbc.queryForObject("SELECT min(id) FROM content_versions", Long.class);
            long latest;
            try {
                latest = versions.publish();
            } catch (GameException exception) {
                // 버전이 하나도 없으면 게임을 진행할 수 없으므로 기동을 멈춘다.
                if (existing == null) throw exception;
                // 이미 실행 가능한 버전이 있으면 그 버전으로 계속 서비스하고 라이브 변경만 게시하지 않는다.
                LOG.error("라이브 콘텐츠를 게시하지 않았습니다. 기존 최신 버전을 유지합니다: {}", exception.getMessage());
                latest = jdbc.queryForObject("SELECT max(id) FROM content_versions", Long.class);
            }
            // 버전이 없던 상태에서 방금 만든 버전이 첫 버전이다. 버전 행은 FK(ON DELETE RESTRICT)로 지워지지 않는다.
            long first = existing != null ? existing : latest;
            int games = jdbc.update("UPDATE games SET content_version_id = ? WHERE content_version_id IS NULL", first);
            int weeks = jdbc.update("UPDATE weekly_challenges SET content_version_id = ? WHERE content_version_id IS NULL", first);
            return new Result(first, latest, games, weeks);
        });
    }
}
