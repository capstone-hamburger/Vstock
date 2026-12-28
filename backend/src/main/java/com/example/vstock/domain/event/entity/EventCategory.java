package com.example.vstock.domain.event.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 사건 분류. */
@Getter
@RequiredArgsConstructor
public enum EventCategory {
    RATE_CHANGE("금리 변경"),
    EARNINGS("실적 발표"),
    DISASTER("자연재해"),
    POLICY("정부 정책"),
    WAR("전쟁·분쟁"),
    PANDEMIC("감염병"),
    TECHNOLOGY("기술 변화");

    private final String description;
}
