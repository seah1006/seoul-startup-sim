package com.seah.startupsim.auth;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** 회원 인증과 내 계정 HTTP 계약을 제공한다. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService service;

    private final KakaoLogin kakao;

    public AuthController(AuthService service, KakaoLogin kakao) {
        this.service = service;
        this.kakao = kakao;
    }

    public record Signup(String loginId, String password, String nickname, Boolean agreeTerms) {
    }

    public record Login(String loginId, String password) {
    }

    public record Rename(String nickname) {
    }

    public record PasswordChange(String currentPassword, String newPassword) {
    }

    public record Deletion(String password, String deletionToken) {
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthService.LoginResult signup(@RequestBody Signup request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return service.signup(request.loginId(), request.password(), request.nickname(), user, request.agreeTerms());
    }

    @PostMapping("/login")
    public AuthService.LoginResult login(@RequestBody Login request) {
        return service.login(request.loginId(), request.password());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal AuthenticatedUser user) {
        service.logout(user);
    }

    @GetMapping("/me")
    public AuthService.UserMe me(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.me(user.userId());
    }

    @PatchMapping("/me")
    public AuthService.UserMe rename(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody Rename request) {
        return service.rename(user, request.nickname());
    }

    @PutMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody PasswordChange request) {
        service.changePassword(user, request.currentPassword(), request.newPassword());
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody Deletion request) {
        kakao.delete(user, request.password(), request.deletionToken());
    }
    public record KakaoAuthorize(String mode, String currentPassword) {}
    public record KakaoUrl(String url) {}
    public record KakaoCallback(String code, String state, Boolean agreeTerms) {}

    @PostMapping("/kakao/authorize")
    public KakaoUrl authorize(@RequestBody KakaoAuthorize request, @AuthenticationPrincipal AuthenticatedUser user) {
        return new KakaoUrl(kakao.authorize(request.mode(), request.currentPassword(), user));
    }

    @PostMapping("/kakao/callback")
    public KakaoLogin.CallbackResult callback(@RequestBody KakaoCallback request, @AuthenticationPrincipal AuthenticatedUser user) {
        return kakao.callback(request.code(), request.state(), request.agreeTerms(), user);
    }

    @DeleteMapping("/me/kakao")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlink(@AuthenticationPrincipal AuthenticatedUser user) {
        service.unlinkKakao(user);
    }
}
