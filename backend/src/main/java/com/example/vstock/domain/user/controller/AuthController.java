package com.example.vstock.domain.user.controller;

import com.example.vstock.domain.user.dto.CsrfResponse;
import com.example.vstock.global.security.CustomUserDetails;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {

    @GetMapping("/auth/csrf")
    public CsrfResponse findCsrfToken(CsrfToken csrfToken, @AuthenticationPrincipal CustomUserDetails user) {
        return new CsrfResponse(csrfToken.getToken(), csrfToken.getHeaderName(), csrfToken.getParameterName(),
                user == null ? null : user.getUserId(), user == null ? null : user.getUsername());
    }
}
