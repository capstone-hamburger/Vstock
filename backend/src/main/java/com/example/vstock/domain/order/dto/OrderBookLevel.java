package com.example.vstock.domain.order.dto;

/** 호가 한 단계: 가격과 그 가격에 걸린 남은 수량 합계. */
public record OrderBookLevel(Long price, Long quantity) { }
