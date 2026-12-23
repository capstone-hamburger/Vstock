package com.example.vstock.domain.bot.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BotDecisionMakerTest {

    private static final MarketRules RULES = new MarketRules(
            LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30"));
    private static final double CAP = 0.70;
    private static final long BASE = 10_000;
    private static final long BAND = 40;
    private static final int RUNS = 100_000;

    @ParameterizedTest(name = "{0} P50={1} step={2} C={3} → p={4}")
    @CsvSource({
            "BUYER, 10000, 20, 10000, 0.50",
            "BUYER, 10000, 20, 9950, 0.525",
            "BUYER, 10000, 20, 10100, 0.45",
            "SELLER, 10000, 20, 10100, 0.55",
            "SELLER, 10100, 40, 10000, 0.475",
            "BUYER, 10000, 10, 8000, 1.0",
            "SELLER, 10000, 10, 8000, 0.0"
    })
    void 확률식은_clamp된_50_더하기_거리_나누기_step이다(BotSide side, long mid, long step, long current, double expected) {
        DecisionParameter parameter = new DecisionParameter(mid, step, 3);

        assertThat(BotDecisionMaker.orderProbability(parameter, side, current)).isCloseTo(expected, within(1e-12));
    }

    @ParameterizedTest(name = "{0} P50={1} step={2} C={3}")
    @CsvSource({
            "BUYER, 10000, 20, 10000",
            "BUYER, 10000, 20, 9950",
            "BUYER, 9900, 40, 10000",
            "SELLER, 10000, 20, 10060",
            "SELLER, 10100, 40, 10000",
            "SELLER, 10000, 10, 9980"
    })
    void 십만_번_반복하면_주문_비율이_확률식과_1퍼센트포인트_이내다(BotSide side, long mid, long step, long current) {
        DecisionParameter parameter = new DecisionParameter(mid, step, 3);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(7));

        int orders = 0;
        for (int i = 0; i < RUNS; i++) {
            if (maker.decide(parameter, side, current, BASE, Integer.MAX_VALUE, BAND).isOrder()) {
                orders++;
            }
        }

        double expected = BotDecisionMaker.orderProbability(parameter, side, current);
        assertThat((double) orders / RUNS).isCloseTo(expected, within(0.01));
    }

    @Test
    void 반복_확률이_상한에_걸리면_평균_수량은_3_33주다() {
        // P50 10,000 / step 10 / C 9,600 → p = 90%, p' = 70%, 평균 1 + 0.7/0.3 = 3.333
        DecisionParameter parameter = new DecisionParameter(10_000, 10, 6);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(11));

        long sum = 0;
        int orders = 0;
        for (int i = 0; i < RUNS; i++) {
            BotDecision decision = maker.decide(parameter, BotSide.BUYER, 9_600, BASE, 0, BAND);
            assertThat(decision.repeatProbability()).isEqualTo(CAP);
            if (decision.isOrder()) {
                sum += decision.quantity();
                orders++;
            }
        }

        assertThat((double) sum / orders).isCloseTo(1 + CAP / (1 - CAP), within(0.05));
    }

    @Test
    void 반복_확률이_상한보다_작으면_p를_그대로_쓴다() {
        // p = 52.5% → p' = 52.5%, 평균 1 + 0.525/0.475
        DecisionParameter parameter = new DecisionParameter(10_000, 20, 3);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(13));

        long sum = 0;
        int orders = 0;
        for (int i = 0; i < RUNS; i++) {
            BotDecision decision = maker.decide(parameter, BotSide.BUYER, 9_950, BASE, 0, BAND);
            if (decision.isOrder()) {
                assertThat(decision.repeatProbability()).isCloseTo(0.525, within(1e-12));
                sum += decision.quantity();
                orders++;
            }
        }

        assertThat((double) sum / orders).isCloseTo(1 + 0.525 / 0.475, within(0.05));
    }

    @Test
    void 주문_가격은_항상_호가_단위이고_현재가_band와_가격제한폭_안이다() {
        // step 37이면 의향가가 호가 단위에 거의 맞지 않는다
        DecisionParameter parameter = new DecisionParameter(10_000, 37, 3);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(17));
        long current = 9_990;

        for (int i = 0; i < RUNS; i++) {
            BotSide side = i % 2 == 0 ? BotSide.BUYER : BotSide.SELLER;
            BotDecision decision = maker.decide(parameter, side, current, BASE, Integer.MAX_VALUE, BAND);
            if (!decision.isOrder()) {
                continue;
            }
            long price = decision.price();
            assertThat(RULES.isOnTick(price)).isTrue();
            assertThat(RULES.isWithinPriceLimit(price, BASE)).isTrue();
            if (side == BotSide.BUYER) {
                assertThat(price).isBetween(current, current + BAND);
            } else {
                assertThat(price).isBetween(current - BAND, current);
            }
        }
    }

    @Test
    void 매수_의향가가_band를_넘으면_현재가_더하기_band로_자르고_조정_표시를_한다() {
        // u = 0 → r = 10,000 + 50·40 = 12,000 → min(12,000, 10,000 + 40)
        BotDecision decision = decide(BotSide.BUYER, new DecisionParameter(10_000, 40, 1), 10_000, 0.0, 0.99);

        assertThat(decision.intendedPrice()).isEqualTo(12_000);
        assertThat(decision.price()).isEqualTo(10_040);
        assertThat(decision.adjusted()).isTrue();
    }

    @Test
    void 매도_의향가가_band를_넘으면_현재가_빼기_band로_자르고_조정_표시를_한다() {
        // u = 0 → r = 10,000 − 50·40 = 8,000 → max(8,000, 10,000 − 40)
        BotDecision decision = decide(BotSide.SELLER, new DecisionParameter(10_000, 40, 1), 10_000, 0.0, 0.99);

        assertThat(decision.intendedPrice()).isEqualTo(8_000);
        assertThat(decision.price()).isEqualTo(9_960);
        assertThat(decision.adjusted()).isTrue();
    }

    @Test
    void 의향가가_band_안이면_매수는_내리고_매도는_올린_가격을_그대로_쓴다() {
        DecisionParameter parameter = new DecisionParameter(10_000, 1, 1);
        // u = 25.5 → 매수 r = 10,024.5 → 10,020 / 매도 r = 9,975.5 → 9,980
        BotDecision buy = decide(BotSide.BUYER, parameter, 10_000, 0.255, 0.99);
        BotDecision sell = decide(BotSide.SELLER, parameter, 10_000, 0.255, 0.99);

        assertThat(buy.price()).isEqualTo(10_020);
        assertThat(buy.adjusted()).isFalse();
        assertThat(sell.price()).isEqualTo(9_980);
        assertThat(sell.adjusted()).isFalse();
    }

    @Test
    void 의향가가_조건을_만족하지_않으면_u만_뽑고_주문하지_않는다() {
        // 매수: u = 0.99·100 → r = 10,000 − 49·20 = 9,020 < C 10,000
        ScriptedRandom random = new ScriptedRandom(0.99);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, random);

        BotDecision decision = maker.decide(new DecisionParameter(10_000, 20, 3), BotSide.BUYER, 10_000, BASE, 0, BAND);

        assertThat(decision.isOrder()).isFalse();
        assertThat(decision.skipReason()).isEqualTo(SkipReason.NOT_TRIGGERED);
        assertThat(decision.price()).isNull();
        assertThat(decision.quantity()).isNull();
        assertThat(random.used()).isEqualTo(1);
    }

    @Test
    void 주문_가격이_가격제한폭_밖이면_수량을_뽑지_않고_주문하지_않는다() {
        // C 12,990, band 60 → 매수 가격 min(…, 13,050) = 13,050 > 상한가 13,000
        ScriptedRandom random = new ScriptedRandom(0.0);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, random);

        BotDecision decision = maker.decide(new DecisionParameter(14_000, 10, 6), BotSide.BUYER, 12_990, BASE, 0, 60);

        assertThat(decision.skipReason()).isEqualTo(SkipReason.OUT_OF_PRICE_LIMIT);
        assertThat(decision.price()).isEqualTo(13_050);
        assertThat(decision.quantity()).isNull();
        assertThat(random.used()).isEqualTo(1);
    }

    @Test
    void 하한가_아래_매도도_주문하지_않는다() {
        BotDecision decision = new BotDecisionMaker(RULES, CAP, new ScriptedRandom(0.0))
                .decide(new DecisionParameter(6_000, 10, 6), BotSide.SELLER, 7_010, BASE, 100, 60);

        assertThat(decision.price()).isEqualTo(6_950);
        assertThat(decision.skipReason()).isEqualTo(SkipReason.OUT_OF_PRICE_LIMIT);
    }

    @Test
    void 난수는_u_다음에_수량_순서로_뽑는다() {
        // u = 0 (주문), 수량: 0.1 < p' 성공, 0.2 성공, 0.9 실패 → 3주
        ScriptedRandom random = new ScriptedRandom(0.0, 0.1, 0.2, 0.9);
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, random);

        BotDecision decision = maker.decide(new DecisionParameter(10_000, 20, 3), BotSide.BUYER, 10_000, BASE, 0, BAND);

        assertThat(decision.u()).isEqualTo(0.0);
        assertThat(decision.quantity()).isEqualTo(3);
        assertThat(random.used()).isEqualTo(4);
    }

    @Test
    void 매도_수량은_매도_가능_수량까지로_자른다() {
        // 수량 4주를 뽑지만 매도 가능 2주
        BotDecision decision = new BotDecisionMaker(RULES, CAP, new ScriptedRandom(0.0, 0.1, 0.1, 0.1, 0.9))
                .decide(new DecisionParameter(10_000, 20, 3), BotSide.SELLER, 10_000, BASE, 2, BAND);

        assertThat(decision.isOrder()).isTrue();
        assertThat(decision.quantity()).isEqualTo(2);
    }

    @Test
    void 매도_가능_수량이_0이면_수량을_뽑은_뒤_주문하지_않는다() {
        ScriptedRandom random = new ScriptedRandom(0.0, 0.9);
        BotDecision decision = new BotDecisionMaker(RULES, CAP, random)
                .decide(new DecisionParameter(10_000, 20, 3), BotSide.SELLER, 10_000, BASE, 0, BAND);

        assertThat(decision.skipReason()).isEqualTo(SkipReason.NO_HOLDING);
        assertThat(decision.quantity()).isNull();
        assertThat(random.used()).isEqualTo(2);
    }

    @Test
    void 매수는_보유_수량과_상관없이_주문한다() {
        BotDecision decision = decide(BotSide.BUYER, new DecisionParameter(10_000, 20, 3), 10_000, 0.0, 0.9);

        assertThat(decision.isOrder()).isTrue();
        assertThat(decision.quantity()).isEqualTo(1);
    }

    @Test
    void 같은_시드면_같은_결과가_나온다() {
        assertThat(run(42)).isEqualTo(run(42));
        assertThat(run(42)).isNotEqualTo(run(43));
    }

    @Test
    void band가_0_이하면_예외를_던진다() {
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(1));
        DecisionParameter parameter = new DecisionParameter(10_000, 20, 3);

        assertThatThrownBy(() -> maker.decide(parameter, BotSide.BUYER, 10_000, BASE, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> maker.decide(parameter, BotSide.SELLER, 10_000, BASE, 0, -10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 반복_확률_상한은_0과_1_사이여야_한다() {
        assertThatThrownBy(() -> new BotDecisionMaker(RULES, 0, new SplittableRandom(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BotDecisionMaker(RULES, 1, new SplittableRandom(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 파라미터의_step과_rate는_0보다_커야_한다() {
        assertThatThrownBy(() -> new DecisionParameter(10_000, 0, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecisionParameter(10_000, 20, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecisionParameter(0, 20, 3)).isInstanceOf(IllegalArgumentException.class);
    }

    private static BotDecision decide(BotSide side, DecisionParameter parameter, long current, double... draws) {
        return new BotDecisionMaker(RULES, CAP, new ScriptedRandom(draws))
                .decide(parameter, side, current, BASE, Integer.MAX_VALUE, BAND);
    }

    private static List<BotDecision> run(long seed) {
        BotDecisionMaker maker = new BotDecisionMaker(RULES, CAP, new SplittableRandom(seed));
        DecisionParameter parameter = new DecisionParameter(10_000, 20, 3);
        List<BotDecision> decisions = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            BotSide side = i % 2 == 0 ? BotSide.BUYER : BotSide.SELLER;
            decisions.add(maker.decide(parameter, side, 9_990 + (i % 3) * 10, BASE, i % 5, BAND));
        }
        return decisions;
    }

    /** 정해 둔 값을 차례로 돌려주는 난수. nextDouble만 쓴다. */
    private static final class ScriptedRandom implements RandomGenerator {

        private final double[] values;
        private int index;

        ScriptedRandom(double... values) {
            this.values = values;
        }

        @Override
        public double nextDouble() {
            if (index >= values.length) {
                throw new IllegalStateException("준비한 난수를 모두 썼습니다.");
            }
            return values[index++];
        }

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException();
        }

        int used() {
            return index;
        }
    }
}
