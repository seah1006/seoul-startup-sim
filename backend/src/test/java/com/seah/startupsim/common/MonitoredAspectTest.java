package com.seah.startupsim.common;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

/** 스프링 컨텍스트 없이 프록시만 만들어 어드바이스의 기록·예외 전달을 확인한다. */
class MonitoredAspectTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(MonitoredAspect.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();
    private Level previous;
    private Work work;

    static class Work {
        @Monitored(value = "work.fast", slowMs = 60_000)
        public String fast() { return "ok"; }

        @Monitored(value = "work.slow", slowMs = 0)
        public int slow() { return 7; }

        @Monitored("work.fail")
        public void fail() { throw new IllegalStateException("비밀이 섞일 수 있는 메시지"); }

        public String plain() { return "plain"; }
    }

    @BeforeEach
    void setUp() {
        previous = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        events.start();
        logger.addAppender(events);
        AspectJProxyFactory factory = new AspectJProxyFactory(new Work());
        factory.setProxyTargetClass(true);
        factory.addAspect(new MonitoredAspect());
        work = factory.getProxy();
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(events);
        logger.setLevel(previous);
    }

    private static Map<String, Object> keys(ILoggingEvent event) {
        return event.getKeyValuePairs().stream().collect(Collectors.toMap(pair -> pair.key, pair -> pair.value));
    }

    @Test
    @DisplayName("기준보다 빠르면 결과를 그대로 돌려주고 DEBUG로만 남긴다")
    void fastCall() {
        assertEquals("ok", work.fast());
        assertEquals(1, events.list.size());
        ILoggingEvent event = events.list.getFirst();
        assertEquals(Level.DEBUG, event.getLevel());
        assertEquals("work.fast", keys(event).get("operation"));
    }

    @Test
    @DisplayName("기준 시간을 넘으면 WARN으로 느린 작업을 남긴다")
    void slowCall() {
        assertEquals(7, work.slow());
        ILoggingEvent event = events.list.getFirst();
        assertEquals(Level.WARN, event.getLevel());
        assertEquals("느린 작업", event.getFormattedMessage());
        assertEquals("work.slow", keys(event).get("operation"));
    }

    @Test
    @DisplayName("예외는 같은 객체로 다시 던지고 메시지 없이 예외 종류만 남긴다")
    void failure() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, work::fail);
        assertEquals("비밀이 섞일 수 있는 메시지", thrown.getMessage());
        ILoggingEvent event = events.list.getFirst();
        assertEquals("작업 실패", event.getFormattedMessage());
        assertEquals("IllegalStateException", keys(event).get("exceptionType"));
        assertFalse(event.getKeyValuePairs().toString().contains("비밀"));
    }

    @Test
    @DisplayName("어노테이션이 없는 메서드는 가로채지 않는다")
    void notAnnotated() {
        assertEquals("plain", work.plain());
        assertTrue(events.list.isEmpty());
    }
}
