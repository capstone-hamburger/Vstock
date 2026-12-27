package com.example.vstock.domain.order.repository;

/** 종목별로 미체결 주문에 묶인 수량 합계. */
public record ReservedQuantity(Long stockId, Long quantity) { }
