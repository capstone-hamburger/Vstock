package com.example.vstock.domain.userstock.dto;

import java.util.List;

/** 보유 종목 목록. 수량이 0인 종목은 빼고 종목 ID 오름차순이다. */
public record FindUserStockListResponse(List<UserStockResponse> stocks) { }
