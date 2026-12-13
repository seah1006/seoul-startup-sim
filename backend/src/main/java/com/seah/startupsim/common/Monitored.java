package com.seah.startupsim.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 실행 시간과 실패를 기록할 핵심 작업에 붙인다. 실제 기록은 {@link MonitoredAspect}가 맡아
 * 서비스 코드에는 측정·로그 코드가 섞이지 않는다.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Monitored {
    /** 로그에 남길 작업 이름. 예: {@code game.advance} */
    String value();

    /** 이 시간(밀리초) 이상 걸리면 느린 작업으로 경고한다. */
    long slowMs() default 1000;
}
