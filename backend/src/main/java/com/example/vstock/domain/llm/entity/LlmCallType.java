package com.example.vstock.domain.llm.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** LLM 호출 용도. */
@Getter
@RequiredArgsConstructor
public enum LlmCallType {
    ANNUAL_EVENT_SCHEDULE("연간 사건 일정"),
    DAILY_EVENT_REACTION("일일 사건 반응값");

    private final String description;
}
