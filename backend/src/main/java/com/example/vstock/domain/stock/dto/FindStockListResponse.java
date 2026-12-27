package com.example.vstock.domain.stock.dto;

import java.util.List;

/** 전체 종목 목록. 종목 ID 오름차순이다. */
public record FindStockListResponse(List<StockResponse> stocks) { }
