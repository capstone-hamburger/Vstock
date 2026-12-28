package com.example.vstock.domain.event.llm;

import com.example.vstock.domain.event.entity.DependencyType;
import com.example.vstock.domain.event.entity.Event;
import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.stock.entity.Sector;
import java.time.LocalDateTime;

/** 검증·보정을 마친 사건. */
public record EventDraft(
        DependencyType dependencyType,
        EventCategory category,
        String title,
        String body,
        Sector affectedSector,
        int intensity,
        int durationDays,
        LocalDateTime scheduledAt) {

    public Event toEntity() {
        return new Event(dependencyType, category, title, body, affectedSector, intensity, durationDays, scheduledAt);
    }
}
