package com.example.vstock.infra.engine.dto;

/** 주문 잔량 전체 취소({@code CANCEL_ORDER}). */
public record EngineCancelRequest(long stockId, long orderId, long userId) implements EngineRequest {
}
