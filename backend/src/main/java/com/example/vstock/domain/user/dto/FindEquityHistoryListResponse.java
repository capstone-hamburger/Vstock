package com.example.vstock.domain.user.dto;

import java.util.List;

/** 일별 자산 기록. 날짜 오름차순이고, 기록은 폐장한 거래일에만 있다(오늘 장중 값은 계좌 요약 API로 본다). */
public record FindEquityHistoryListResponse(List<EquityHistoryResponse> history) { }
