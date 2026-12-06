package com.seah.startupsim.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicConfigController {
    private final KakaoClient kakao;
    private final String contactName;
    private final String contactEmail;

    public PublicConfigController(KakaoClient kakao, @Value("${app.legal.contact-name:}") String contactName,
            @Value("${app.legal.contact-email:}") String contactEmail) {
        this.kakao = kakao;
        this.contactName = contactName;
        this.contactEmail = contactEmail;
    }

    public record PublicConfig(boolean kakaoEnabled, String contactName, String contactEmail, String termsVersion) {}

    @GetMapping("/api/public-config")
    public PublicConfig config() {
        return new PublicConfig(kakao.enabled(), contactName, contactEmail, AuthService.TERMS_VERSION);
    }
}
