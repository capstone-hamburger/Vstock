package com.example.vstock.infra.marketlog;

import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.trade.event.TradeSettledEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 체결·봇 주문 이벤트를 시장 검증 로그 기록기에 넘긴다. 기록 실패가 체결이나 주문에 영향을 주지 않도록 예외를 삼킨다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MarketLogEventListener {

    private final MarketLogRecorder marketLogRecorder;

    // 커밋된 체결만 기록한다
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTradeSettled(TradeSettledEvent event) {
        try {
            marketLogRecorder.recordFill(event);
        } catch (RuntimeException e) {
            log.error("체결 로그 기록 실패 event={}", event, e);
        }
    }

    @EventListener
    public void onBotOrderCreated(BotOrderCreatedEvent event) {
        try {
            marketLogRecorder.recordBotOrder(event);
        } catch (RuntimeException e) {
            log.error("봇 주문 로그 기록 실패 event={}", event, e);
        }
    }
}
