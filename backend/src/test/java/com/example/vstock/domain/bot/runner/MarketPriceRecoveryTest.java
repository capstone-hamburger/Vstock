package com.example.vstock.domain.bot.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.vstock.domain.bot.decision.BotDecision;
import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MarketPriceRecoveryTest {

    private static final int STALL_MINUTES = (int) MarketPriceRecovery.STALL_TIMEOUT.toMinutes();

    private final MarketRules rules = new MarketRules(LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30"));
    private final LatestPriceStore store = new LatestPriceStore();
    private final MarketPriceRecovery recovery = new MarketPriceRecovery(rules, store, mock(StockMessagePublisher.class));

    // application.yml의 고정 파라미터
    private final List<RunningBot> bots = List.of(
            bot(Persona.AGGRESSIVE, BotSide.BUYER, 10_000, 10, 6, 60), bot(Persona.AGGRESSIVE, BotSide.SELLER, 10_000, 10, 6, 60),
            bot(Persona.CONSERVATIVE, BotSide.BUYER, 9_900, 40, 1, 20), bot(Persona.CONSERVATIVE, BotSide.SELLER, 10_100, 40, 1, 20),
            bot(Persona.MOMENTUM, BotSide.BUYER, 10_000, 20, 3, 40), bot(Persona.MOMENTUM, BotSide.SELLER, 10_000, 20, 3, 40));

    @ParameterizedTest
    @CsvSource({"20000,13000", "16900,13000", "13000,13000", "12000,10000", "7000,10000", "3000,10000"})
    void 한쪽이_주문하지_못하는_가격이면_P50_평균으로_되돌린다(long currentPrice, long basePrice) {
        assertThat(recovery.findRecoveryPrice(bots, currentPrice, basePrice)).contains(10_000L);
    }

    @ParameterizedTest
    @ValueSource(longs = {9_600, 10_000, 10_400})
    void 양쪽이_주문할_수_있는_가격이면_되돌리지_않는다(long currentPrice) {
        assertThat(recovery.findRecoveryPrice(bots, currentPrice, 10_000)).isEmpty();
    }

    @Test
    void P50이_상한가에_붙어_있으면_band만큼_안쪽으로_되돌린다() {
        List<RunningBot> atLimit = List.of(bot(Persona.AGGRESSIVE, BotSide.BUYER, 16_900, 10, 6, 60),
                bot(Persona.AGGRESSIVE, BotSide.SELLER, 16_900, 10, 6, 60));

        assertThat(recovery.findRecoveryPrice(atLimit, 20_000, 13_000)).contains(16_840L);
        assertThat(recovery.findRecoveryPrice(atLimit, 16_840, 13_000)).isEmpty();
    }

    @Test
    void 한쪽_봇이_모두_쉬면_되돌리지_않는다() {
        assertThat(recovery.findRecoveryPrice(bots.stream().filter(bot -> bot.side() == BotSide.SELLER).toList(),
                20_000, 13_000)).isEmpty();
        assertThat(recovery.findRecoveryPrice(List.of(), 20_000, 13_000)).isEmpty();
    }

    @Test
    void 마지막_체결과_봇_시작_중_늦은_시각부터_5분을_센다() {
        Instant started = Instant.parse("2026-12-29T00:00:00Z");
        store.update(1L, 10_000, started.minusSeconds(3600));
        assertThat(recovery.isStalled(1L, started, started.plusSeconds(299))).isFalse();
        assertThat(recovery.isStalled(1L, started, started.plusSeconds(300))).isTrue();

        store.update(1L, 10_000, started.plusSeconds(200));
        assertThat(recovery.isStalled(1L, started, started.plusSeconds(300))).isFalse();
        assertThat(recovery.isStalled(1L, started, started.plusSeconds(500))).isTrue();
    }

    /** 2026-12-28 운영 상황: 현재가 20,000원, 기준가 13,000원, 회원 매수 주문 16,900원·13,000원 각 10주. */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void 운영에서_멈춘_상황도_되돌리면_다시_거래된다(long seed) {
        assertThat(simulate(seed, false).tradesInLastHour()).isZero();

        Simulation recovered = simulate(seed, true);
        assertThat(recovered.tradesInLastHour()).isGreaterThan(60);
        assertThat(recovered.price()).isBetween(9_000L, 11_000L);
    }

    private record Simulation(int tradesInLastHour, long price) {
    }

    // 분 단위로 봇을 호출하고 가격 우선으로 체결하는 간단한 시장을 3시간 돌린다
    private Simulation simulate(long seed, boolean recover) {
        long basePrice = 13_000;
        long price = 20_000;
        SplittableRandom random = new SplittableRandom(seed);
        BotDecisionMaker maker = new BotDecisionMaker(rules, 0.70, random);
        TreeMap<Long, Integer> memberBids = new TreeMap<>(java.util.Map.of(16_900L, 10, 13_000L, 10));
        TreeMap<Long, Integer> bids = new TreeMap<>();
        TreeMap<Long, Integer> asks = new TreeMap<>();
        int idleMinutes = 0;
        int tradesInLastHour = 0;
        for (int minute = 0; minute < 180; minute++) {
            boolean traded = false;
            for (int call = 0; call < 20; call++) {
                RunningBot bot = pick(random);
                BotDecision decision = maker.decide(bot.parameter(), bot.side(), price, basePrice, 1_000, bot.priceBand());
                if (!decision.isOrder()) {
                    continue;
                }
                int left = decision.quantity();
                boolean buy = bot.side() == BotSide.BUYER;
                while (left > 0) {
                    TreeMap<Long, Integer> book = buy ? asks
                            : !memberBids.isEmpty() && (bids.isEmpty() || memberBids.lastKey() >= bids.lastKey()) ? memberBids : bids;
                    if (book.isEmpty()) {
                        break;
                    }
                    long best = buy ? book.firstKey() : book.lastKey();
                    if (buy ? best > decision.price() : best < decision.price()) {
                        break;
                    }
                    int quantity = Math.min(left, book.get(best));
                    left -= quantity;
                    book.computeIfPresent(best, (key, value) -> value == quantity ? null : value - quantity);
                    price = best;
                    traded = true;
                    if (minute >= 120) {
                        tradesInLastHour++;
                    }
                }
                if (left > 0) {
                    (buy ? bids : asks).merge(decision.price(), left, Integer::sum);
                }
            }
            idleMinutes = traded ? 0 : idleMinutes + 1;
            if (recover && idleMinutes >= STALL_MINUTES) {
                Optional<Long> target = recovery.findRecoveryPrice(bots, price, basePrice);
                if (target.isPresent()) {
                    price = target.get();
                    bids.clear();
                    asks.clear();
                    idleMinutes = 0;
                }
            }
        }
        return new Simulation(tradesInLastHour, price);
    }

    // 분당 호출 횟수(6·6·1·1·3·3)에 비례해 고른다
    private RunningBot pick(SplittableRandom random) {
        double point = random.nextDouble() * 20;
        for (RunningBot bot : bots) {
            point -= bot.parameter().ratePerMinute();
            if (point < 0) {
                return bot;
            }
        }
        return bots.getLast();
    }

    private static RunningBot bot(Persona persona, BotSide side, long mid, long step, double rate, long band) {
        return new RunningBot(new Bot(persona + "_" + side, persona, side), new DecisionParameter(mid, step, rate), band);
    }
}
