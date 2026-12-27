package com.example.vstock.domain.competition.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class CompetitionPeriodTest {

    private final LocalDate may15 = LocalDate.of(2026, 5, 15);

    @Test
    void 날짜가_속한_대회의_시작일과_마지막_날을_계산한다() {
        assertThat(CompetitionPeriod.MONTHLY.startOf(may15)).isEqualTo(LocalDate.of(2026, 5, 1));
        assertThat(CompetitionPeriod.QUARTERLY.startOf(may15)).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(CompetitionPeriod.HALF_YEARLY.startOf(may15)).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(CompetitionPeriod.YEARLY.startOf(LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(CompetitionPeriod.HALF_YEARLY.startOf(LocalDate.of(2026, 7, 1))).isEqualTo(LocalDate.of(2026, 7, 1));

        assertThat(CompetitionPeriod.MONTHLY.endOf(LocalDate.of(2026, 2, 1))).isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(CompetitionPeriod.QUARTERLY.endOf(LocalDate.of(2026, 10, 1))).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(CompetitionPeriod.YEARLY.endOf(LocalDate.of(2026, 1, 1))).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void 주기에_맞는_시작일만_대회_시작일이다() {
        assertThat(CompetitionPeriod.QUARTERLY.isStart(LocalDate.of(2026, 7, 1))).isTrue();
        assertThat(CompetitionPeriod.QUARTERLY.isStart(LocalDate.of(2026, 8, 1))).isFalse();
        assertThat(CompetitionPeriod.MONTHLY.isStart(LocalDate.of(2026, 8, 2))).isFalse();
        assertThat(CompetitionPeriod.YEARLY.isStart(LocalDate.of(2026, 1, 1))).isTrue();
    }
}
