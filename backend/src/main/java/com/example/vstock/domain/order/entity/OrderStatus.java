package com.example.vstock.domain.order.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum OrderStatus {
    PENDING("대기"),
    COMPLETE("체결"),
    CANCELED("취소"),
    // 엔진이 접수를 거절했거나 엔진에 전달하지 못한 주문. 예약을 잡지 않는다.
    REJECTED("거절");

    private final String description;
}
