package com.example.vstock.domain.llm.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * LLM 응답 검증 결과. FAIL_FORMAT만 응답을 버린다.
 * FAIL_RANGE·FAIL_DELTA는 값을 경계값으로 보정한 뒤 반영했다는 표시다.
 */
@Getter
@RequiredArgsConstructor
public enum LlmValidationResult {
    PASS("통과"),
    // 필수 값 누락, 타입·enum 불일치, 비종속 비율 미달, 호출 실패. 응답을 쓰지 않는다
    FAIL_FORMAT("형식 오류"),
    // 범위를 벗어난 값을 경계값으로 보정했다
    FAIL_RANGE("범위 보정"),
    // 직전 값 대비 변경 폭을 제한했다
    FAIL_DELTA("변경 폭 제한");

    private final String description;

    /** 응답을 (보정해서라도) 쓸 수 있는지. */
    public boolean isUsable() {
        return this != FAIL_FORMAT;
    }
}
