package com.seah.startupsim;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.seah.startupsim.catalog.store.StreamingCopyStoreBulkLoader;
import com.seah.startupsim.common.MonitoredAspect;
import com.seah.startupsim.game.AdvanceService;
import com.seah.startupsim.game.GameService;
import com.seah.startupsim.ranking.RankingBatch;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.AbstractAspectJAdvice;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** 실제 컨텍스트에서 핵심 서비스 빈이 MonitoredAspect 프록시로 감싸지는지 확인한다. */
@Testcontainers
@SpringBootTest
class MonitoredAspectIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.5").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired AdvanceService advance;
    @Autowired GameService games;
    @Autowired RankingBatch ranking;
    @Autowired StreamingCopyStoreBulkLoader loader;

    private static boolean monitored(Object bean) {
        return AopUtils.isAopProxy(bean) && Arrays.stream(((Advised) bean).getAdvisors())
                .anyMatch(advisor -> advisor.getAdvice() instanceof AbstractAspectJAdvice advice
                        && "monitoredAspect".equals(advice.getAspectName()));
    }

    @Test
    @DisplayName("결산·창업·랭킹 배치·대량 적재 빈에 MonitoredAspect가 적용된다")
    void aspectApplied() {
        assertTrue(monitored(advance));
        assertTrue(monitored(games));
        assertTrue(monitored(ranking));
        assertTrue(monitored(loader));
    }

    @Test
    @DisplayName("랭킹 배치를 실행하면 어드바이스가 작업 이름과 걸린 시간을 기록한다")
    void rankingRefreshIsRecorded() {
        Logger logger = (Logger) LoggerFactory.getLogger(MonitoredAspect.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        Level previous = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        events.start();
        logger.addAppender(events);
        try {
            ranking.refresh(Instant.now());
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previous);
        }
        assertTrue(events.list.stream().anyMatch(event -> event.getKeyValuePairs().stream()
                .anyMatch(pair -> "operation".equals(pair.key) && "ranking.refresh".equals(pair.value))));
    }
}
