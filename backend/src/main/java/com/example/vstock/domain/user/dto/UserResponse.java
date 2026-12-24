package com.example.vstock.domain.user.dto;

import com.example.vstock.domain.user.entity.User;

/** 회원 정보. 비밀번호는 포함하지 않는다. */
public record UserResponse(Long userId, String email, String name, Long balance, Long investment) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getUserId(), user.getEmail(), user.getName(), user.getBalance(),
                user.getInvestment());
    }
}
