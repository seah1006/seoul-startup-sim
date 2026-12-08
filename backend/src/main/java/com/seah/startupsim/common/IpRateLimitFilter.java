package com.seah.startupsim.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 인증 구현과 독립적인 단일 JVM 슬라이딩 윈도우. 신뢰 프록시에서만 전달 IP를 사용한다. */
@Component
@Order(-101) // Spring Security(-100)의 폼 인증 필터보다 먼저 검사한다.
public class IpRateLimitFilter extends OncePerRequestFilter {
    private final Set<String> paths;
    private final int limit;
    private final long windowMillis;
    private final boolean trustProxy;
    private final int maxIps;
    private static final String ADMIN_LOGIN = "/admin/login";
    private final Map<String,ArrayDeque<Long>> requests=new HashMap<>();
    private final Map<String,ArrayDeque<Long>> adminRequests=new HashMap<>();
    public IpRateLimitFilter(
            @Value("${app.security.ip-rate-limit.paths:/api/guest,/api/auth/signup,/api/auth/login,/api/auth/kakao/authorize,/api/auth/kakao/callback}") String paths,
            @Value("${app.security.ip-rate-limit.max-requests:20}") int limit,
            @Value("${app.security.ip-rate-limit.window-seconds:600}") long seconds,
            @Value("${app.security.trust-proxy:false}") boolean trustProxy,
            @Value("${app.security.ip-rate-limit.max-ips:10000}") int maxIps) {
        this.paths=java.util.Arrays.stream(paths.split(",")).map(String::trim).filter(s->!s.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if(limit<1 || seconds<1 || seconds>86400 || maxIps<1) throw new IllegalArgumentException("IP 제한 설정 오류");
        this.limit=limit;this.windowMillis=seconds*1000;this.trustProxy=trustProxy;this.maxIps=maxIps;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = path(request);
        return !"POST".equals(request.getMethod()) || !(ADMIN_LOGIN.equals(path) || paths.contains(path));
    }
    private static String path(HttpServletRequest request) {
        return request.getServletPath().isEmpty() ? request.getRequestURI().substring(request.getContextPath().length()) : request.getServletPath();
    }
    private synchronized boolean allow(Map<String,ArrayDeque<Long>> requests,String ip,long now,int requestLimit) {
        long cutoff=now-windowMillis;
        requests.values().forEach(q->{while(!q.isEmpty() && q.peekFirst()<=cutoff)q.removeFirst();});
        requests.entrySet().removeIf(e->e.getValue().isEmpty());
        var queue=requests.get(ip);
        if(queue==null) {
            if(requests.size()>=maxIps)return false;
            queue=new ArrayDeque<>();requests.put(ip,queue);
        }
        if(queue.size()>=requestLimit)return false;
        queue.addLast(now);return true;
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        String ip=request.getRemoteAddr();
        if(trustProxy) {
            String forwarded=request.getHeader("X-Forwarded-For");
            if(forwarded!=null && !forwarded.isBlank())ip=forwarded.split(",",2)[0].trim();
        }
        boolean admin = ADMIN_LOGIN.equals(path(request));
        int requestLimit = admin ? 5 : limit; // 관리자: 임의 지정, 공개 인증과 독립 쿼터
        if(allow(admin ? adminRequests : requests,ip,System.currentTimeMillis(),requestLimit)) {
            chain.doFilter(request,response);
            return;
        }
        response.setStatus(429);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.setHeader("Retry-After",Long.toString((windowMillis+999)/1000));
        if (admin) {
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("관리자 로그인 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
            return;
        }
        response.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.\",\"timestamp\":\""+Instant.now()+"\"}");
    }
}
