package com.example.vstock.infra.engine.dto;

/** {@code CANCEL_RESULT}. 실패면 {@code canceledQuantity}는 0이다. */
public record EngineCancelResult(long orderId, long stockId, boolean success, long canceledQuantity,
                                 String failureReason) implements EngineReply {

    public static final String ORDER_NOT_FOUND = "ORDER_NOT_FOUND";
    public static final String ALREADY_FILLED = "ALREADY_FILLED";
    public static final String ALREADY_CANCELED = "ALREADY_CANCELED";
}
