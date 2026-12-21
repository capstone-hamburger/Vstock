package com.example.vstock.domain.bot.event;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import java.time.Instant;

/**
 * 봇 주문이 커밋돼 엔진에 제출되기 직전에 발행된다. 같은 주문의 체결보다 항상 먼저 나온다.
 * 실시간 거래 로그와 시장 검증 로그가 받는다.
 *
 * @param orderId       주문 ID
 * @param botId         봇 ID
 * @param botName       봇 이름 (예: CONSERVATIVE_BUYER)
 * @param persona       페르소나
 * @param side          매수 봇 / 매도 봇
 * @param stockId       종목 ID
 * @param price         주문 가격
 * @param quantity      주문 수량
 * @param intendedPrice 의향가 r
 * @param probability   이론 주문 확률 p (0~1)
 * @param adjusted      주문 가격이 현재가 ± band로 잘렸는지
 * @param createdAt     주문 시각. 시장 검증 로그의 분 집계에 쓴다
 */
public record BotOrderCreatedEvent(long orderId, long botId, String botName, Persona persona, BotSide side,
                                   long stockId, long price, int quantity, double intendedPrice,
                                   double probability, boolean adjusted, Instant createdAt) {
}
