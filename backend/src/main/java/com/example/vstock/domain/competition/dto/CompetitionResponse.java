package com.example.vstock.domain.competition.dto;

import com.example.vstock.domain.competition.entity.CompetitionPeriod;
import java.time.LocalDate;

/**
 * 대회 하나.
 *
 * @param competitionId    {@code {주기}-{시작일}} (예: {@code MONTHLY-2026-12-01})
 * @param status           {@code ACTIVE}(진행 중) 또는 {@code ENDED}(종료)
 * @param participantCount 참가자 수(전체기간 + 중도 참가)
 */
public record CompetitionResponse(String competitionId, CompetitionPeriod period, int months, String label,
                                  String status, LocalDate startDate, LocalDate endDate, int participantCount) { }
