package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.llm.entity.LlmValidationResult;
import java.util.List;

/**
 * LLM 응답 검증 결과.
 *
 * @param result 검증 결과. FAIL_FORMAT이면 values는 비어 있고 쓰지 않는다
 * @param values 보정을 마친 값
 * @param reason 실패나 보정 이유 (기록용)
 */
public record EventLlmValidation<T>(LlmValidationResult result, List<T> values, String reason) {

    public static <T> EventLlmValidation<T> formatFailure(String reason) {
        return new EventLlmValidation<>(LlmValidationResult.FAIL_FORMAT, List.of(), reason);
    }

    public boolean isUsable() {
        return result.isUsable();
    }
}
