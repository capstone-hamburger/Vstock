package com.example.vstock.domain.event.dto;

import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;

/** 사건 타임라인의 한 줄. affectedSector가 null이면 시장 전체 사건이다. */
public record EventSummaryResponse(
        Long eventId,
        EventCategory category,
        String title,
        Sector affectedSector,
        int intensity,
        LocalDateTime publishedAt) {

    public static EventSummaryResponse from(Event event) {
        return new EventSummaryResponse(event.getEventId(), event.getCategory(), event.getTitle(),
                event.getAffectedSector(), event.getIntensity(), event.getPublishedAt());
    }
}
