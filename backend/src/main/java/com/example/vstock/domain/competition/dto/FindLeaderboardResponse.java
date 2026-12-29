package com.example.vstock.domain.competition.dto;

import java.util.List;

/**
 * 대회 순위표.
 *
 * @param entries 모든 참가자 중 상위 size명 (참가자 수는 competition.participantCount)
 * @param me      로그인한 회원 본인의 줄. 비로그인이거나 참가자가 아니면 null
 */
public record FindLeaderboardResponse(CompetitionResponse competition, List<LeaderboardEntryResponse> entries,
                                      LeaderboardEntryResponse me) { }
