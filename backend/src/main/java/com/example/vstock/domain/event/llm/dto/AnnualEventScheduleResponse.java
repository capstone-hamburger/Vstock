package com.example.vstock.domain.event.llm.dto;

import java.util.List;

/** 연간 사건 일정 응답. 값은 LLM이 쓴 그대로라 검증 전에는 믿지 않는다. */
public record AnnualEventScheduleResponse(List<EventItem> events) {

    /**
     * @param scheduledAt ISO-8601 날짜·시각 (예: 2027-07-14T09:00:00)
     */
    public record EventItem(
            String dependencyType,
            String category,
            String title,
            String body,
            String affectedSector,
            Integer intensity,
            Integer durationDays,
            String scheduledAt) {
    }
}
