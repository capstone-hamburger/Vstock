package com.example.vstock.infra.engine.dto;

/**
 * 신규 지정가 주문({@code BUY}/{@code SELL}). DB 주문과의 대응은 다음과 같다.
 *
 * <ul>
 *   <li>{@code orderId} = {@code orders.order_id}</li>
 *   <li>{@code stockId} = {@code stocks.stock_id} (엔진 서버를 같은 ID로 실행한다)</li>
 *   <li>{@code type} = {@code orders.type} (BUY/SELL)</li>
 *   <li>{@code userId} = {@link com.example.vstock.infra.engine.EngineTraderId} 변환값</li>
 *   <li>{@code price} = {@code orders.price}, {@code quantity} = 남은 수량(신규 주문은 원주문 수량)</li>
 * </ul>
 */
public record EngineOrderRequest(String type, long stockId, long orderId, long userId, long price, long quantity)
        implements EngineRequest {

    public EngineOrderRequest {
        if (!"BUY".equals(type) && !"SELL".equals(type)) {
            throw new IllegalArgumentException("type은 BUY 또는 SELL이어야 합니다. type=" + type);
        }
        if (price <= 0 || price > Integer.MAX_VALUE || quantity <= 0 || quantity > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("엔진 주문의 가격과 수량은 1 ~ 2,147,483,647이어야 합니다.");
        }
    }
}
