package com.example.vstock.domain.competition.dto;

import com.example.vstock.domain.competition.entity.CompetitionCohort;
import java.math.BigDecimal;

/**
 * 순위표 한 줄.
 *
 * @param rank          구분(cohort) 안의 순위. 수익률이 같으면 총자산, 그것도 같으면 가입 순서로 정한다
 * @param totalAsset    진행 중이면 실시간 현재가, 끝났으면 종료일까지의 마지막 폐장 기록 기준
 * @param baseAsset     수익률의 기준 자산. 시작 직전 거래일의 폐장 총자산, 그 기록이 없으면 투자 원금
 * @param returnRate    {@code (totalAsset - baseAsset) / baseAsset × 100} (%, 소수 둘째 자리)
 * @param tradingDays   대회 기간 안에 폐장 기록이 있는 거래일 수
 * @param me            요청한 회원 본인인지
 */
public record LeaderboardEntryResponse(int rank, String name, CompetitionCohort cohort, long totalAsset,
                                       long baseAsset, BigDecimal returnRate, int tradingDays, boolean me) { }
