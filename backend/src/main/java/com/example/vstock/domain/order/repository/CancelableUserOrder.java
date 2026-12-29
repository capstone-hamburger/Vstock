package com.example.vstock.domain.order.repository;

/** 지금 취소를 보낼 수 있는 회원 미체결 주문. 폐장 정리에 쓴다. */
public record CancelableUserOrder(Long orderId, Long userId, Long price) {
}
