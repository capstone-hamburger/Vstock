package com.example.vstock.infra.engine.dto;

/**
 * 엔진 응답 {@code trades[]}의 체결 한 건. {@code executedAt}은 UTC epoch 밀리초다.
 * {@code tradeId}는 엔진 프로세스마다 1부터 다시 시작한다.
 */
public record EngineTrade(long tradeId, long buyOrderId, long sellOrderId, long price, long quantity,
                          long executedAt) {
}
