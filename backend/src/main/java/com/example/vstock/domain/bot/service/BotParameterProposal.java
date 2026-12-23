package com.example.vstock.domain.bot.service;

/**
 * 파라미터 공급자(지금은 설정값, 나중에는 LLM)가 제안한 원본 값. 검증 전이라 잘못된 값이 들어 있을 수 있다.
 *
 * @param midPrice      P50. 주문 확률이 50%가 되는 가격
 * @param priceStep     확률이 1%p 바뀌는 데 필요한 가격 변화
 * @param ratePerMinute 분당 평균 참여 횟수
 */
public record BotParameterProposal(long midPrice, long priceStep, double ratePerMinute) {
}
