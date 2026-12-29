package com.example.vstock.domain.event.service;

import com.example.vstock.domain.event.entity.EventCategory;
import com.example.vstock.domain.stock.entity.Sector;
import java.math.BigDecimal;

/**
 * 봇이 그날 반영할 사건과 반응값.
 *
 * @param title          뉴스 제목 (봇 파라미터를 정하는 LLM이 호재·악재를 판단할 때 쓴다)
 * @param affectedSector null이면 시장 전체
 */
public record ActiveEventReaction(
        Long eventId,
        EventCategory category,
        String title,
        Sector affectedSector,
        int intensity,
        BigDecimal sensitivity,
        int delayMinutes) {
}
