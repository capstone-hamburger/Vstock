package com.example.vstock.domain.event.service;

import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.stock.entity.Sector;
import java.math.BigDecimal;

/**
 * 봇이 그날 반영할 사건과 반응값.
 *
 * @param affectedSector null이면 시장 전체
 */
public record ActiveEventReaction(
        Long eventId,
        EventCategory category,
        Sector affectedSector,
        int intensity,
        BigDecimal sensitivity,
        int delayMinutes) {
}
