package com.example.vstock.domain.order.dto;

import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import java.time.LocalDateTime;

public record OrderSummaryResponse(
        Long orderId,
        Long stockId,
        String stockName,
        OrderType type,
        OrderStatus status,
        Long price,
        int quantity,
        int filledQuantity,
        int remainingQuantity,
        Long averageFilledPrice,
        boolean cancelable,
        LocalDateTime createdAt
) {
    public static OrderSummaryResponse from(Order order, Long averageFilledPrice, boolean cancelable) {
        int remainingQuantity = order.getStatus() == OrderStatus.PENDING ? order.getRemainingQuantity() : 0;
        return new OrderSummaryResponse(order.getOrderId(), order.getStock().getStockId(), order.getStock().getName(),
                order.getType(), order.getStatus(), order.getPrice(), order.getQuantity(), order.getFilledQuantity(),
                remainingQuantity, averageFilledPrice, cancelable, order.getCreatedAt());
    }
}
