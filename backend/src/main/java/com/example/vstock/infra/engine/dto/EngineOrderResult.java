package com.example.vstock.infra.engine.dto;

import java.util.List;

/**
 * {@code ORDER_RESULT}. {@code accepted=false}면 거절이고 {@code rejectionReason}에 사유가 있다.
 * {@code trades}는 엔진이 체결한 순서 그대로다.
 */
public record EngineOrderResult(long orderId, long stockId, boolean accepted, String engineStatus,
                                String rejectionReason, long filledQuantity, long remainingQuantity,
                                List<EngineTrade> trades) implements EngineReply {

    public static final String DUPLICATE_ORDER_ID = "DUPLICATE_ORDER_ID";

    public EngineOrderResult {
        trades = List.copyOf(trades);
    }
}
