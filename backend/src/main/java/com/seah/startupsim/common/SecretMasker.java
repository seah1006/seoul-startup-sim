package com.seah.startupsim.common;

import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;

/** 오류 원인의 가독성은 유지하면서 설정된 키와 URL 인증 정보를 가려 비밀 값의 DB 저장을 막는다. */
@Component
public class SecretMasker {
    private static final Pattern AUTHORIZATION = Pattern.compile(
            "(?i)(\\b(?:Bearer|Basic)\\h+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern LABELED_SECRET = Pattern.compile(
            "(?i)(\\b(?:password(?:_hash)?|passwd|(?:access|refresh|id|guest)[_-]?token|token|"
            + "client[_-]?secret|api[_-]?key|appkey|servicekey|code|state)\\b[\"']?\\h*[:=]\\h*)"
            + "(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;&#}\\]]+)");
    private final ExternalProperties properties;
    @org.springframework.beans.factory.annotation.Value("${ADMIN_PASSWORD:}")
    private String adminPassword = "";

    @org.springframework.beans.factory.annotation.Value("${spring.datasource.password:}")
    private String databasePassword = "";
    @org.springframework.beans.factory.annotation.Value("${KAKAO_CLIENT_SECRET:}")
    private String kakaoClientSecret = "";
    @org.springframework.beans.factory.annotation.Value("${app.auth.kakao.client-secret:}")
    private String kakaoConfiguredSecret = "";
    @org.springframework.beans.factory.annotation.Value("${KAKAO_REST_API_KEY:}")
    private String kakaoRestApiKey = "";

    /** 자유 형식 예외에는 표식이 없는 비밀번호·코드도 포함될 수 있어 원문을 공개하지 않는다. */
    public String diagnosticMessage(Throwable error) {
        if (error == null) return "서버가 오류 상태를 반환했습니다.";
        return error.getMessage() == null ? "예외 메시지 없음" : "**** (예외 메시지 숨김)";
    }

    /** Throwable을 로그 프레임워크에 넘기지 않고 안전한 텍스트만 생성한다. */
    String maskedStackTrace(Throwable error) {
        StringBuilder stack = new StringBuilder();
        for (int cause = 0; error != null && cause < 5; cause++, error = error.getCause()) { // 임의 지정
            if (cause > 0) stack.append("\nCaused by: ");
            stack.append(error.getClass().getName());
            String message = error.getMessage();
            if (message != null && !message.isEmpty()) {
                // JDBC 예외가 표시하는 행·SQL에는 이름표 없는 비밀값이 들어갈 수 있다.
                boolean omit = error instanceof SQLException || error instanceof DataAccessException
                        || message.length() > 4096; // 임의 지정
                stack.append(": ").append(omit ? "**** (예외 메시지 숨김)" : redactStackMessage(message));
            }
            StackTraceElement[] frames = error.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 32); i++) { // 임의 지정
                stack.append("\n\tat ").append(frames[i]);
            }
            if (frames.length > 32) stack.append("\n\t...");
        }
        if (error != null) stack.append("\n...");
        return mask(stack.toString());
    }

    private String redactStackMessage(String message) {
        String redacted = AUTHORIZATION.matcher(message).replaceAll("$1****");
        redacted = LABELED_SECRET.matcher(redacted).replaceAll("$1****");
        return mask(redacted).replace('\r', ' ').replace('\n', ' ');
    }

    public SecretMasker(ExternalProperties properties) {
        this.properties = properties;
    }

    public String mask(String text) {
        if (text == null) {
            return "";
        }
        String result = text;
        for (String key :
                new String[] {
                    properties.getSeoul().getApiKey(), properties.getDatagokr().getServiceKey(), adminPassword, databasePassword, kakaoClientSecret, kakaoConfiguredSecret, kakaoRestApiKey
                }) {
            if (key != null && !key.isBlank()) {
                result = result.replace(key, "****");
                result = result.replace(URLEncoder.encode(key, StandardCharsets.UTF_8), "****");
            }
        }
        result = result.replaceAll("(?i)([?&](?:serviceKey|key|code|state|token|access_token|refresh_token|client_secret|password)=)[^&#\\s]+", "$1****");
        // 서울 Open API URL: /인증키/json(또는 xml)/서비스명/...
        result =
                result.replaceAll(
                        "(?i)(https?://[^/\\s]+(?::[0-9]+)?/)[^/\\s]+(/(?:json|xml)/)", "$1****$2");
        return result;
    }
}
