package com.example.vstock.domain.competition.dto;

import com.example.vstock.domain.competition.entity.CompetitionCohort;
import java.util.List;

/**
 * 대회 순위표.
 *
 * @param entries      요청한 구분의 상위 size명
 * @param cohortCount  요청한 구분의 참가자 수
 * @param me           로그인한 회원 본인의 줄(구분과 상관없이). 비로그인이거나 참가자가 아니면 null
 */
public record FindLeaderboardResponse(CompetitionResponse competition, CompetitionCohort cohort, int cohortCount,
                                      List<LeaderboardEntryResponse> entries, LeaderboardEntryResponse me) { }
