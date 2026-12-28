package com.example.vstock.domain.event.llm.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 오늘의 사건 반응값 요청.
 *
 * @param date              적용할 날짜
 * @param events            오늘 진행 중인 사건
 * @param personas          반응값을 정할 봇 페르소나
 * @param previousReactions 사건 × 페르소나의 직전 반응값 (없으면 빠진다)
 */
public record DailyReactionRequest(
        LocalDate date,
        List<ActiveEvent> events,
        List<String> personas,
        List<PreviousReaction> previousReactions) {

    /**
     * @param elapsedDays 사건이 시작된 지 지난 날 수 (시작한 날이 0)
     */
    public record ActiveEvent(
            Long eventId,
            String dependencyType,
            String category,
            String title,
            String affectedSector,
            int intensity,
            int durationDays,
            int elapsedDays) {
    }

    public record PreviousReaction(Long eventId, String persona, BigDecimal sensitivity, int delayMinutes,
                                   LocalDate appliedDate) {
    }
}
