package com.example.vstock.domain.event.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 사건이 시장 상황에 종속되는지. 전체 사건의 절반 이상은 비종속(INDEPENDENT)으로 구성한다. */
@Getter
@RequiredArgsConstructor
public enum DependencyType {
    // 금리, 실적 발표 등. 주가 흐름을 보고 LLM이 판단해 만든다
    DEPENDENT("종속 작용"),
    // 자연재해, 정부 정책, 전쟁 등. LLM이 1년치 일정을 미리 만든다
    INDEPENDENT("비종속 작용");

    private final String description;
}
