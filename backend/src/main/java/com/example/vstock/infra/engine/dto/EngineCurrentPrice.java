package com.example.vstock.infra.engine.dto;

/** {@code CURRENT_PRICE}. 연결 직후 종목 설정을 확인하는 데 쓴다. 체결 전이면 price는 null이다. */
public record EngineCurrentPrice(long stockId, Long price) implements EngineReply {
}
