package com.example.vstock.global.security;

import lombok.Getter;

/** JWT로 인증한 회원. Controller에서 {@code @AuthenticationPrincipal}로 받는다. */
@Getter
public class CustomUserDetails {

    private final Long userId;
    private final String email;

    public CustomUserDetails(Long userId, String email) {
        this.userId = userId;
        this.email = email;
    }
}
