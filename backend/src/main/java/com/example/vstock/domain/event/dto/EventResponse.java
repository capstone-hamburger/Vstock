package com.example.vstock.domain.event.dto;

import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.event.entity.EventStatus;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;

/** 사건 상세 (뉴스 본문 포함). status는 PUBLISHED(진행 중) 또는 EXPIRED(종료)다. */
public record EventResponse(
        Long eventId,
        DependencyType dependencyType,
        EventCategory category,
        String title,
        String body,
        Sector affectedSector,
        int intensity,
        int durationDays,
        LocalDateTime publishedAt,
        EventStatus status) {

    public static EventResponse from(Event event) {
        return new EventResponse(event.getEventId(), event.getDependencyType(), event.getCategory(), event.getTitle(),
                event.getBody(), event.getAffectedSector(), event.getIntensity(), event.getDurationDays(),
                event.getPublishedAt(), event.getStatus());
    }
}
