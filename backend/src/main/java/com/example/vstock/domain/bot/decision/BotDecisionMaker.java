package com.example.vstock.domain.bot.decision;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.global.common.MarketRules;
import java.util.random.RandomGenerator;

/**
 * 봇의 확률 기반 주문 결정. 스프링·DB에 의존하지 않는 순수 클래스이고, 난수는 생성자로 받는다.
 *
 * <pre>
 * u ~ U(0, 100),  C = 현재가(마지막 체결가)
 * 매수: 의향가 r = P50 + (50 − u)·step,  r ≥ C 이면 매수.  확률 p = clamp(50 + (P50 − C)/step, 0, 100)%
 * 매도: 의향가 r = P50 − (50 − u)·step,  r ≤ C 이면 매도.  확률 p = clamp(50 + (C − P50)/step, 0, 100)%
 *
 * 주문 가격: 매수 = min(r을 호가 단위로 내림, C + band)
 *           매도 = max(r을 호가 단위로 올림, C − band)
 *           → 가격제한폭(기준가 ±30%) 밖이면 주문하지 않는다
 * 수량 = 1 + (확률 p' = min(p, 상한)로 성공하는 동안 반복)   기하분포, p' = 0.70이면 평균 3.33
 *        매도는 매도 가능 수량까지로 자르고, 0이면 주문하지 않는다
 * </pre>
 *
 * <p>같은 시드면 같은 결과가 나오도록 난수는 항상 u → 수량 순서로 뽑는다.
 * 수량은 가격제한폭 검사를 통과한 뒤에만 뽑고, 매도 가능 수량으로 자르기 전에 뽑는다.
 */
public class BotDecisionMaker {

    private final MarketRules marketRules;
    private final double repeatProbabilityCap;
    private final RandomGenerator random;

    public BotDecisionMaker(MarketRules marketRules, double repeatProbabilityCap, RandomGenerator random) {
        if (!(repeatProbabilityCap > 0 && repeatProbabilityCap < 1)) {
            throw new IllegalArgumentException("반복 확률 상한은 0과 1 사이여야 합니다. cap=" + repeatProbabilityCap);
        }
        this.marketRules = marketRules;
        this.repeatProbabilityCap = repeatProbabilityCap;
        this.random = random;
    }

    /**
     * @param parameter         그 봇의 오늘 파라미터
     * @param side              매수 봇 / 매도 봇
     * @param currentPrice      현재가 C
     * @param basePrice         가격제한폭의 기준가
     * @param availableQuantity 매도 가능 수량 (매수 봇은 쓰지 않는다)
     * @param priceBand         주문 가격이 현재가에서 벗어날 수 있는 최대 금액(원). 의향가가 극단적이어도
     *                          주문은 현재가 근처에 걸어서 한 번의 체결로 가격이 크게 튀지 않게 한다
     */
    public BotDecision decide(DecisionParameter parameter, BotSide side, long currentPrice, long basePrice,
                              int availableQuantity, long priceBand) {
        if (priceBand <= 0) {
            throw new IllegalArgumentException("priceBand는 0보다 커야 합니다. priceBand=" + priceBand);
        }
        boolean buy = side == BotSide.BUYER;

        // 1) u
        double u = random.nextDouble() * 100;
        double offset = (50 - u) * parameter.priceStep();
        double intendedPrice = buy ? parameter.midPrice() + offset : parameter.midPrice() - offset;
        double probability = orderProbability(parameter, side, currentPrice);
        double repeatProbability = Math.min(probability, repeatProbabilityCap);

        boolean triggered = buy ? intendedPrice >= currentPrice : intendedPrice <= currentPrice;
        if (!triggered) {
            return skip(side, u, intendedPrice, probability, repeatProbability, null, false, SkipReason.NOT_TRIGGERED);
        }

        // 2) 주문 가격: 호가 단위로 맞춘 뒤 현재가 ± band 안으로
        long tickPrice = buy ? marketRules.roundDownToTick(intendedPrice) : marketRules.roundUpToTick(intendedPrice);
        long price = buy ? Math.min(tickPrice, currentPrice + priceBand) : Math.max(tickPrice, currentPrice - priceBand);
        boolean adjusted = price != tickPrice;
        if (!marketRules.isWithinPriceLimit(price, basePrice)) {
            return skip(side, u, intendedPrice, probability, repeatProbability, price, adjusted,
                    SkipReason.OUT_OF_PRICE_LIMIT);
        }

        // 3) 수량
        int quantity = drawQuantity(repeatProbability);
        if (!buy) {
            quantity = Math.min(quantity, Math.max(availableQuantity, 0));
            if (quantity == 0) {
                return skip(side, u, intendedPrice, probability, repeatProbability, price, adjusted,
                        SkipReason.NO_HOLDING);
            }
        }
        return new BotDecision(side, u, intendedPrice, probability, repeatProbability, price, quantity, adjusted, null);
    }

    /**
     * 현재가 C에서의 이론 주문 확률 p (0~1). 매수는 C가 P50보다 낮을수록, 매도는 높을수록 커진다.
     */
    public static double orderProbability(DecisionParameter parameter, BotSide side, long currentPrice) {
        double distance = side == BotSide.BUYER
                ? parameter.midPrice() - currentPrice
                : currentPrice - parameter.midPrice();
        double percent = 50 + distance / parameter.priceStep();
        return Math.clamp(percent, 0.0, 100.0) / 100;
    }

    // 기하분포: 1에서 시작해 확률 p'로 성공할 때마다 1씩 늘리고 첫 실패에서 멈춘다 (평균 1 + p'/(1−p'))
    private int drawQuantity(double repeatProbability) {
        int quantity = 1;
        while (random.nextDouble() < repeatProbability) {
            quantity++;
        }
        return quantity;
    }

    private static BotDecision skip(BotSide side, double u, double intendedPrice, double probability,
                                    double repeatProbability, Long price, boolean adjusted, SkipReason reason) {
        return new BotDecision(side, u, intendedPrice, probability, repeatProbability, price, null, adjusted, reason);
    }
}
