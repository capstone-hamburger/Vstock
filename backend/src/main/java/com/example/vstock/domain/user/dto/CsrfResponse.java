package com.example.vstock.domain.user.dto;

public record CsrfResponse(String token, String headerName, String parameterName, Long userId, String email) { }
