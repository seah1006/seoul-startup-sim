package com.seah.startupsim.common;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * {@link Monitored}가 붙은 메서드를 감싸 실행 시간과 실패를 기록하는 공통 관심사(AOP)다.
 * 트랜잭션 어드바이스보다 바깥에서 돌도록 우선순위를 높여 커밋 시간까지 포함해 잰다.
 * 예외는 삼키지 않고 그대로 다시 던져 {@code @RestControllerAdvice}가 API 오류로 바꾸게 둔다.
 * 예외 메시지에는 요청 값이 섞일 수 있어 기록하지 않고 예외 종류만 남긴다.
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class MonitoredAspect {
    private static final Logger log = LoggerFactory.getLogger(MonitoredAspect.class);

    @Around("@annotation(monitored)")
    public Object around(ProceedingJoinPoint joinPoint, Monitored monitored) throws Throwable {
        long started = System.nanoTime();
        try {
            Object result = joinPoint.proceed();
            long elapsed = elapsedMillis(started);
            if (elapsed >= monitored.slowMs()) {
                log.atWarn().addKeyValue("operation", monitored.value()).addKeyValue("elapsedMs", elapsed)
                        .addKeyValue("slowMs", monitored.slowMs()).log("느린 작업");
            } else {
                log.atDebug().addKeyValue("operation", monitored.value()).addKeyValue("elapsedMs", elapsed)
                        .log("작업 완료");
            }
            return result;
        } catch (Throwable failure) {
            log.atInfo().addKeyValue("operation", monitored.value()).addKeyValue("elapsedMs", elapsedMillis(started))
                    .addKeyValue("exceptionType", failure.getClass().getSimpleName()).log("작업 실패");
            throw failure;
        }
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
