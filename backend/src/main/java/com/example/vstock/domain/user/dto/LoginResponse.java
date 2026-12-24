package com.example.vstock.domain.user.dto;

/**
 * 로그인 응답. 이후 요청은 {@code Authorization: Bearer {accessToken}} 헤더로 인증한다.
 *
 * @param expiresIn 액세스 토큰 유효 시간(초)
 */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, Long userId, String email) {

    public static final String BEARER = "Bearer";
}
