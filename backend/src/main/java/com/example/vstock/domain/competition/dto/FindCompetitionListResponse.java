package com.example.vstock.domain.competition.dto;

import java.util.List;

/** 진행 중인 대회. 주기가 짧은 순서다. */
public record FindCompetitionListResponse(List<CompetitionResponse> competitions) { }
