package com.example.vstock.domain.event.llm.dto;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * 연간 사건 일정 요청.
 *
 * @param from                 일정을 시작할 수 있는 가장 이른 시각(생성 시점)
 * @param to                   일정의 끝(생성 시점 + 1년)
 * @param marketOpenTime       장 시작 시각. 사건은 그날 장 시작에 공개된다
 * @param dependencyTypes      쓸 수 있는 사건 종류
 * @param categories           쓸 수 있는 분류
 * @param sectors              쓸 수 있는 섹터. 시장 전체 사건이면 affectedSector를 비운다
 * @param minIndependentRatio  비종속 사건의 최소 비율
 */
public record AnnualEventScheduleRequest(
        LocalDateTime from,
        LocalDateTime to,
        LocalTime marketOpenTime,
        List<String> dependencyTypes,
        List<String> categories,
        List<String> sectors,
        double minIndependentRatio) {
}
