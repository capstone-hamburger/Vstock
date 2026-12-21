package com.example.vstock.domain.bot.decision;

/**
 * 봇 1개(페르소나 × 방향)의 그날 의사결정 파라미터.
 *
 * @param midPrice      P50. 주문 확률이 정확히 50%가 되는 가격
 * @param priceStep     확률이 1%p 바뀌는 데 필요한 가격 변화 (0보다 커야 함)
 * @param ratePerMinute 분당 평균 참여 횟수 N. 평균 호출 간격은 60/N초 (0보다 커야 함)
 */
public record DecisionParameter(long midPrice, long priceStep, double ratePerMinute) {

    public DecisionParameter {
        if (midPrice <= 0) {
            throw new IllegalArgumentException("midPrice는 0보다 커야 합니다. midPrice=" + midPrice);
        }
        if (priceStep <= 0) {
            throw new IllegalArgumentException("priceStep은 0보다 커야 합니다. priceStep=" + priceStep);
        }
        if (!(ratePerMinute > 0) || Double.isInfinite(ratePerMinute)) {
            throw new IllegalArgumentException("ratePerMinute은 0보다 커야 합니다. ratePerMinute=" + ratePerMinute);
        }
    }
}
