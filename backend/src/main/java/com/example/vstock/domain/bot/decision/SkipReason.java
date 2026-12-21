package com.example.vstock.domain.bot.decision;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 봇이 이번 호출에서 주문하지 않은 이유.
 */
@Getter
@RequiredArgsConstructor
public enum SkipReason {
    NOT_TRIGGERED("의향가가 현재가 조건을 만족하지 않음"),
    OUT_OF_PRICE_LIMIT("주문 가격이 가격제한폭을 벗어남"),
    NO_HOLDING("매도 가능 수량 없음");

    private final String description;
}
