package com.example.vstock.domain.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 회원가입 요청. 비밀번호는 8자 이상, UTF-8로 72바이트 이하(BCrypt 한도)여야 한다. */
public record CreateUserRequest(
        @NotBlank @Email @Size(max = 100) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 20) String name) { }
