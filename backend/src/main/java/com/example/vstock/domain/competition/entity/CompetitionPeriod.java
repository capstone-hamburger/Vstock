package com.example.vstock.domain.competition.entity;

import java.time.LocalDate;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 대회 주기. 대회는 달력으로 정해지며 따로 저장하지 않는다.
 * 1개월은 매월, 3개월은 분기(1·4·7·10월), 6개월은 반기(1·7월), 1년은 매년 1월 1일에 시작한다.
 */
@Getter
@RequiredArgsConstructor
public enum CompetitionPeriod {
    MONTHLY(1, "1개월 투자대회"),
    QUARTERLY(3, "3개월 투자대회"),
    HALF_YEARLY(6, "6개월 투자대회"),
    YEARLY(12, "1년 투자대회");

    private final int months;
    private final String label;

    /** date가 속한 대회의 시작일. */
    public LocalDate startOf(LocalDate date) {
        int startMonth = (date.getMonthValue() - 1) / months * months + 1;
        return LocalDate.of(date.getYear(), startMonth, 1);
    }

    /** 시작일이 이 주기의 대회 시작일로 맞는지. */
    public boolean isStart(LocalDate start) {
        return start.getDayOfMonth() == 1 && startOf(start).equals(start);
    }

    /** 대회 마지막 날(포함). */
    public LocalDate endOf(LocalDate start) {
        return start.plusMonths(months).minusDays(1);
    }
}
