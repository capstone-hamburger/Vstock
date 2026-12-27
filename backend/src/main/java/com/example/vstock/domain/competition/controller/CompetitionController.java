package com.example.vstock.domain.competition.controller;

import com.example.vstock.domain.competition.dto.FindCompetitionListResponse;
import com.example.vstock.domain.competition.dto.FindLeaderboardResponse;
import com.example.vstock.domain.competition.entity.CompetitionCohort;
import com.example.vstock.domain.competition.service.CompetitionService;
import com.example.vstock.global.security.CustomUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 투자 대회. 인증 없이 볼 수 있고, Bearer 토큰을 보내면 순위표에 본인 줄(me)이 붙는다. */
@RestController
@RequiredArgsConstructor
public class CompetitionController {

    private final CompetitionService competitionService;

    @GetMapping("/competitions")
    public FindCompetitionListResponse findCompetitions() {
        return competitionService.findCompetitions();
    }

    @GetMapping("/competitions/{competitionId}/leaderboard")
    public FindLeaderboardResponse findLeaderboard(@PathVariable String competitionId,
                                                   @RequestParam(defaultValue = "OFFICIAL") CompetitionCohort cohort,
                                                   @RequestParam(required = false) Integer size,
                                                   @AuthenticationPrincipal CustomUserDetails userDetails) {
        return competitionService.findLeaderboard(competitionId, cohort, size,
                userDetails == null ? null : userDetails.getUserId());
    }
}
