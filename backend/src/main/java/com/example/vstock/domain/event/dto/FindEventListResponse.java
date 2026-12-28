package com.example.vstock.domain.event.dto;

import java.util.List;

/** 사건 타임라인 (최근 공개 순). */
public record FindEventListResponse(
        List<EventSummaryResponse> events,
        int page,
        int size,
        long totalCount,
        boolean hasNext) {
}
