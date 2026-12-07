package com.example.vstock.domain.order.dto;

import com.example.vstock.domain.trade.entity.Trade;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;

public record TradeResponse(
        Long tradeId,
        Long price,
        Long quantity,
        @JsonFormat(pattern = "uuuu-MM-dd'T'HH:mm:ss.SSS") LocalDateTime executedAt
) {
    public static TradeResponse from(Trade trade) {
        return new TradeResponse(trade.getTradeId(), trade.getPrice(), trade.getQuantity(), trade.getExecutedAt());
    }
}
