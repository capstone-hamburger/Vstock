package com.example.vstock.global.log;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 봇 주문과 체결을 실시간 거래 로그에 남긴다.
 *
 * <p>봇 주문 이벤트는 커밋 뒤 엔진 제출 직전에 발행되므로 주문 줄이 그 주문의 체결 줄보다 먼저 나온다.
 * 체결은 정산이 커밋된 뒤에만 남긴다(롤백된 체결은 남기지 않는다).
 */
@Slf4j
@Component
public class TradeLogEventListener {

    // 로그 실패가 주문 제출을 막지 않도록 예외를 삼킨다
    @EventListener
    public void onBotOrderCreated(BotOrderCreatedEvent event) {
        try {
            TradeLog.botOrder(event.botName(), event.side() == BotSide.BUYER, event.price(), event.quantity(),
                    event.orderId(), Math.round(event.intendedPrice()), event.adjusted());
        } catch (RuntimeException e) {
            log.error("거래 로그 기록 실패 event={}", event, e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTradeSettled(TradeSettledEvent event) {
        try {
            TradeLog.fill(event.engineTradeId(), event.price(), event.quantity(), event.buyerName(),
                    event.buyOrderId(), event.sellerName(), event.sellOrderId(), event.isSelfTrade());
        } catch (RuntimeException e) {
            log.error("거래 로그 기록 실패 event={}", event, e);
        }
    }
}
