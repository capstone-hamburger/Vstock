package com.example.vstock.domain.competition.entity;

/** 순위 구분. 대회 시작 전에 가입했으면 전체기간, 대회 도중에 가입했으면 중도 참가다. 두 구분은 따로 순위를 매긴다. */
public enum CompetitionCohort {
    OFFICIAL,
    LATE
}
