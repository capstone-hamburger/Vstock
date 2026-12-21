package com.example.vstock.domain.trade.event;

import com.example.vstock.domain.bot.entity.Persona;
import java.time.Instant;

/**
 * 정산된 체결 1건과 양쪽 주문자. 체결 정산이 {@code TradeEvent}와 함께 발행하고, 커밋된 뒤 실시간 거래 로그와
 * 시장 검증 로그가 받는다. {@code TradeEvent}(현재가·봉·소켓용)와 달리 누가 누구와 거래했는지를 담는다.
 *
 * @param engineTradeId 엔진이 매긴 체결 ID. 거래 로그의 체결 순번으로 쓴다
 * @param buyerName     매수자 이름. 봇이면 봇 이름, 회원이면 {@code USER#회원ID}
 * @param buyerPersona  매수 봇의 페르소나. 회원이면 null
 * @param sellerName    매도자 이름
 * @param sellerPersona 매도 봇의 페르소나. 회원이면 null
 */
public record TradeSettledEvent(long engineTradeId, Long stockId, long price, long quantity, Instant executedAt,
                                long buyOrderId, String buyerName, Persona buyerPersona,
                                long sellOrderId, String sellerName, Persona sellerPersona) {

    /** 같은 페르소나의 봇끼리 체결됐는지 (자기체결). */
    public boolean isSelfTrade() {
        return buyerPersona != null && buyerPersona == sellerPersona;
    }
}
