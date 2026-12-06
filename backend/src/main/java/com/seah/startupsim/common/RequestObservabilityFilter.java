package com.seah.startupsim.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestObservabilityFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestObservabilityFilter.class);
    private static final String HEADER = "X-Request-Id";
    private static final String MDC_KEY = "requestId";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,32}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private final RecentServerErrors errors;
    private final SecretMasker masker;

    public RequestObservabilityFilter(RecentServerErrors errors, SecretMasker masker) {
        this.errors = errors;
        this.masker = masker;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader(HEADER);
        String id = supplied != null && ID.matcher(supplied).matches() && supplied.equals(masker.mask(supplied))
                ? supplied : UUID.randomUUID().toString();
        response.setHeader(HEADER, id);
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, id);
        try {
            chain.doFilter(request, response);
            if (response.getStatus() >= 500) {
                Object failure = request.getAttribute(ServerErrorObservation.FAILURE);
                record(request, response.getStatus(), id, failure instanceof Throwable t ? t : null);
            }
        } catch (ServletException | IOException | RuntimeException exception) {
            record(request, 500, id, exception instanceof ServletException && exception.getCause() != null
                    ? exception.getCause() : exception);
            throw exception;
        } finally {
            if (previous == null) MDC.remove(MDC_KEY);
            else MDC.put(MDC_KEY, previous);
        }
    }

    private void record(HttpServletRequest request, int status, String id, Throwable exception) {
        Object matched = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String path = matched == null ? "(매핑 없음)" : masker.mask(matched.toString());
        String type = exception == null ? "HttpStatus" : exception.getClass().getSimpleName();
        String message = masker.diagnosticMessage(exception);
        errors.add(new RecentServerErrors.Entry(Instant.now(), status, path, id, type, message));
        log.atError().addKeyValue("httpStatus", status).addKeyValue("path", path)
                .addKeyValue("exceptionType", type).addKeyValue("errorMessage", message).log("요청 처리 실패");
    }
}
