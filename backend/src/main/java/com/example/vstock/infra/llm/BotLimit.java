package com.example.vstock.infra.llm;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.global.config.BotProperties.FixedParameter;

/**
 * 봇 하나의 지금 값과 LLM이 바꿀 수 있는 범위.
 *
 * <p>priceStep과 ratePerMinute은 지금 값의 0.5~2배(한 번에 바꿀 수 있는 폭)이면서, 설정값의 0.5~2배(며칠에 걸쳐
 * 조금씩 벗어나는 것을 막는 범위) 안이어야 한다.
 */
record BotLimit(Persona persona, BotSide side, long currentStep, long minStep, long maxStep,
                double currentRate, double minRate, double maxRate) {

    /** 주문 확률(%)의 범위. 0이나 100에 가까우면 한쪽 주문이 사라져 거래가 멈출 수 있다. */
    static final double MIN_PROBABILITY = 20;
    static final double MAX_PROBABILITY = 80;

    private static final double MIN_RATIO = 0.5;
    private static final double MAX_RATIO = 2.0;

    /**
     * @param fixed       설정값
     * @param currentStep 지금 값. 설정 범위를 벗어나 있으면 범위 안으로 맞춰서 쓴다
     * @param currentRate 지금 값. 위와 같다
     */
    static BotLimit of(Persona persona, BotSide side, FixedParameter fixed, long currentStep, double currentRate) {
        long lowStep = Math.max(1, Math.round(fixed.priceStep() * MIN_RATIO));
        long highStep = Math.max(lowStep, Math.round(fixed.priceStep() * MAX_RATIO));
        double lowRate = fixed.ratePerMinute() * MIN_RATIO;
        double highRate = fixed.ratePerMinute() * MAX_RATIO;
        long step = Math.clamp(currentStep, lowStep, highStep);
        double rate = Math.clamp(currentRate, lowRate, highRate);
        return new BotLimit(persona, side,
                step, Math.max(lowStep, Math.round(step * MIN_RATIO)), Math.min(highStep, Math.round(step * MAX_RATIO)),
                rate, Math.max(lowRate, rate * MIN_RATIO), Math.min(highRate, rate * MAX_RATIO));
    }

    double clampProbability(double value) {
        return Math.clamp(value, MIN_PROBABILITY, MAX_PROBABILITY);
    }

    long clampStep(double value) {
        return Math.clamp(Math.round(value), minStep, maxStep);
    }

    double clampRate(double value) {
        return Math.clamp(value, minRate, maxRate);
    }
}
