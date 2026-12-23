package com.example.vstock.domain.bot.decision;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.global.common.MarketRules;
import com.example.vstock.global.config.BotProperties;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

/**
 * 봇 의사결정을 값을 바꿔 가며 눈으로 확인하는 시뮬레이션. DB가 필요 없고 일반 테스트({@code ./gradlew test})에서는 빠진다.
 *
 * <pre>
 * ./gradlew botPlayground -Pprice=9800 -Pmid=10000 -Pstep=20 -Prate=3 -Pband=40 -Pseed=42
 * </pre>
 *
 * <p>가상 시간으로 진행하고(실제로 기다리지 않는다) 현재가는 고정이며 체결은 없다. 매도 주문을 내면 그 수량만큼
 * 매도 가능 수량이 줄어든다. 기준가는 현재가와 같다. 호가 단위·반복 확률 상한·band 기본값은 {@code application.yml}을 따른다.
 */
@Tag("playground")
class BotDecisionPlaygroundTest {

    private static final String PREFIX = "playground.";
    // 기본 입력값(mid=10000, step=20, rate=3)이 추세추종형 봇과 같으므로 band 기본값도 그 설정값을 쓴다
    private static final Persona DEFAULT_BAND_PERSONA = Persona.MOMENTUM;

    @Test
    void 봇_의사결정_시뮬레이션() throws IOException {
        BotProperties properties = loadProperties();
        Input input;
        try {
            input = Input.parse(properties);
        } catch (IllegalArgumentException e) {
            System.out.println();
            System.out.println("입력값이 잘못되어 시뮬레이션을 하지 않습니다.");
            System.out.println("  이유: " + e.getMessage());
            return;
        }
        input.print();
        new Simulation(input, properties.market().toRules()).run();
    }

    private static BotProperties loadProperties() throws IOException {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bind("vstock.bot", Bindable.of(BotProperties.class)).get();
    }

    private record Input(long price, long mid, long step, double rate, List<BotSide> sides, double minutes,
                         int holding, long seed, boolean seedGiven, long tick, double cap, long band,
                         boolean bandGiven) {

        static Input parse(BotProperties properties) {
            long price = readLong("price", 10_000);
            long mid = readLong("mid", 10_000);
            long step = readLong("step", 20);
            double rate = readDouble("rate", 3);
            String side = read("side", "BOTH").toUpperCase(Locale.ROOT);
            double minutes = readDouble("minutes", 10);
            long holding = readLong("holding", 1_000);
            String bandText = System.getProperty(PREFIX + "band");
            boolean bandGiven = bandText != null && !bandText.isBlank();
            long band = bandGiven ? parseLong("band", bandText) : properties.orderPriceBand(DEFAULT_BAND_PERSONA);
            String seedText = System.getProperty(PREFIX + "seed");
            boolean seedGiven = seedText != null && !seedText.isBlank();
            long seed = seedGiven ? parseLong("seed", seedText) : new Random().nextLong();
            long tick = properties.market().tickSize();

            List<String> errors = new ArrayList<>();
            if (price <= 0) {
                errors.add("price는 0보다 커야 합니다. price=" + price);
            }
            if (mid <= 0) {
                errors.add("mid는 0보다 커야 합니다. mid=" + mid);
            }
            if (step <= 0) {
                errors.add("step은 0보다 커야 합니다. step=" + step);
            }
            if (!(rate > 0) || Double.isInfinite(rate)) {
                errors.add("rate는 0보다 커야 합니다. rate=" + rate);
            }
            if (!(minutes > 0) || Double.isInfinite(minutes)) {
                errors.add("minutes는 0보다 커야 합니다. minutes=" + minutes);
            }
            if (holding < 0 || holding > Integer.MAX_VALUE) {
                errors.add("holding은 0 이상의 정수여야 합니다. holding=" + holding);
            }
            if (band <= 0) {
                errors.add("band는 0보다 커야 합니다. band=" + band);
            } else if (band % tick != 0) {
                errors.add("band는 호가 단위(" + tick + ")의 배수여야 합니다. band=" + band);
            }
            List<BotSide> sides = switch (side) {
                case "BUY" -> List.of(BotSide.BUYER);
                case "SELL" -> List.of(BotSide.SELLER);
                case "BOTH" -> List.of(BotSide.BUYER, BotSide.SELLER);
                default -> {
                    errors.add("side는 BUY, SELL, BOTH 중 하나여야 합니다. side=" + side);
                    yield List.of();
                }
            };
            if (!errors.isEmpty()) {
                throw new IllegalArgumentException(String.join(" / ", errors));
            }
            return new Input(price, mid, step, rate, sides, minutes, (int) holding, seed, seedGiven, tick,
                    properties.repeatProbabilityCap(), band, bandGiven);
        }

        void print() {
            System.out.println();
            System.out.println("=== 봇 의사결정 플레이그라운드 ===");
            System.out.printf("현재가(price)=%s  P50(mid)=%s  step=%d  N(rate)=%s/분  side=%s%n",
                    won(price), won(mid), step, number(rate), sides.size() == 2 ? "BOTH" : label(sides.getFirst()));
            System.out.printf("시간(minutes)=%s분  매도 가능 수량(holding)=%,d  seed=%d%s%n",
                    number(minutes), holding, seed, seedGiven ? "" : " (무작위, 같은 결과를 보려면 -Pseed=" + seed + ")");
            System.out.printf(Locale.ROOT, "호가 단위(tick)=%d  반복 확률 상한(cap)=%.0f%%  기준가=현재가 (가격제한폭 ±30%%)%n",
                    tick, cap * 100);
            System.out.printf("주문 가격 범위(band)=현재가 ±%,d원%s → 매수 %s~%s, 매도 %s~%s%n",
                    band, bandGiven ? "" : " (설정의 " + DEFAULT_BAND_PERSONA + " 값)",
                    won(price), won(price + band), won(price - band), won(price));
            System.out.println();
        }

        private static String read(String key, String defaultValue) {
            String value = System.getProperty(PREFIX + key);
            return value == null || value.isBlank() ? defaultValue : value.trim();
        }

        private static long readLong(String key, long defaultValue) {
            String value = System.getProperty(PREFIX + key);
            return value == null || value.isBlank() ? defaultValue : parseLong(key, value);
        }

        private static double readDouble(String key, double defaultValue) {
            String value = System.getProperty(PREFIX + key);
            if (value == null || value.isBlank()) {
                return defaultValue;
            }
            try {
                return Double.parseDouble(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + "는 숫자여야 합니다. " + key + "=" + value);
            }
        }

        private static long parseLong(String key, String value) {
            try {
                return Long.parseLong(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + "는 정수여야 합니다. " + key + "=" + value);
            }
        }
    }

    private static final class Simulation {

        private final Input input;
        private final Random random;
        private final BotDecisionMaker decisionMaker;
        private final DecisionParameter parameter;
        private final Map<BotSide, Stats> stats = new EnumMap<>(BotSide.class);
        private int remainingHolding;

        Simulation(Input input, MarketRules marketRules) {
            this.input = input;
            this.random = new Random(input.seed());
            this.decisionMaker = new BotDecisionMaker(marketRules, input.cap(), random);
            this.parameter = new DecisionParameter(input.mid(), input.step(), input.rate());
            this.remainingHolding = input.holding();
        }

        void run() {
            double endSeconds = input.minutes() * 60;
            double meanInterval = 60 / input.rate();

            // 방향별로 다음 호출 시각을 두고 더 이른 쪽부터 처리한다 (봇 러너와 같은 지수분포 간격)
            Map<BotSide, Double> nextCall = new EnumMap<>(BotSide.class);
            for (BotSide side : input.sides()) {
                stats.put(side, new Stats());
                nextCall.put(side, random.nextExponential() * meanInterval);
            }
            while (true) {
                BotSide side = nextCall.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
                double time = nextCall.get(side);
                if (time > endSeconds) {
                    break;
                }
                call(side, time);
                nextCall.put(side, time + random.nextExponential() * meanInterval);
            }
            printSummary();
        }

        private void call(BotSide side, double time) {
            BotDecision decision = decisionMaker.decide(
                    parameter, side, input.price(), input.price(), remainingHolding, input.band());
            stats.get(side).record(time, decision);

            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "[+%s] %-4s u=%4.1f 의향가=%-7s → ",
                    clock(time), label(side), decision.u(), won(Math.round(decision.intendedPrice()))));
            if (decision.isOrder()) {
                line.append(String.format(Locale.ROOT, "주문 가격=%s p=%.1f%% p'=%.1f%% 수량=%d",
                        won(decision.price()), decision.probability() * 100, decision.repeatProbability() * 100,
                        decision.quantity()));
                if (decision.adjusted()) {
                    line.append(" (의향가에서 조정)");
                }
                if (side == BotSide.SELLER) {
                    remainingHolding -= decision.quantity();
                    line.append(String.format(" (보유 %,d 남음)", remainingHolding));
                }
            } else {
                line.append("주문 안 함 (").append(skipText(side, decision)).append(")");
            }
            System.out.println(line);
        }

        private static String skipText(BotSide side, BotDecision decision) {
            return switch (decision.skipReason()) {
                case NOT_TRIGGERED -> side == BotSide.BUYER ? "의향가 < 현재가" : "의향가 > 현재가";
                case OUT_OF_PRICE_LIMIT -> "가격제한폭 밖: " + won(decision.price());
                case NO_HOLDING -> "보유 부족";
            };
        }

        private void printSummary() {
            double expectedCalls = input.rate() * input.minutes();
            for (BotSide side : input.sides()) {
                Stats s = stats.get(side);
                double theory = BotDecisionMaker.orderProbability(parameter, side, input.price());
                double cappedTheory = Math.min(theory, input.cap());
                System.out.println();
                System.out.printf("=== %s 요약 ===%n", label(side));
                System.out.printf(Locale.ROOT, "호출 횟수: %d (기대값 N × minutes = %.1f)%n", s.calls, expectedCalls);
                if (s.calls == 0) {
                    continue;
                }
                double ratio = (double) s.orders / s.calls;
                System.out.printf(Locale.ROOT, "주문 비율: %.1f%% (%d/%d, 이론 p=%.1f%%, 차이 %+.1f%%p)%n",
                        ratio * 100, s.orders, s.calls, theory * 100, (ratio - theory) * 100);
                if (s.orders > 0) {
                    System.out.printf(Locale.ROOT, "수량: 평균 %.2f, 최대 %d (상한 적용 시 이론 평균 %.2f)%n",
                            (double) s.totalQuantity / s.orders, s.maxQuantity, 1 + cappedTheory / (1 - cappedTheory));
                    System.out.println("수량 분포: " + s.quantityDistribution);
                    System.out.printf("주문 가격: 최소 %s / 평균 %s / 최대 %s%n",
                            won(s.minPrice), won(Math.round((double) s.totalPrice / s.orders)), won(s.maxPrice));
                }
                System.out.printf(Locale.ROOT, "평균 호출 간격: %.1f초 (이론 60/N = %.1f초)%n",
                        s.lastTime / s.calls, 60 / input.rate());
                System.out.printf("주문 안 함: 조건 불충족 %d, 가격제한폭 %d, 보유 부족 %d%n",
                        s.skips.getOrDefault(SkipReason.NOT_TRIGGERED, 0),
                        s.skips.getOrDefault(SkipReason.OUT_OF_PRICE_LIMIT, 0),
                        s.skips.getOrDefault(SkipReason.NO_HOLDING, 0));
            }
            System.out.println();
        }

        private static String clock(double seconds) {
            int minutes = (int) (seconds / 60);
            return String.format(Locale.ROOT, "%02d:%04.1f", minutes, seconds - minutes * 60);
        }
    }

    private static final class Stats {
        private int calls;
        private int orders;
        private long totalQuantity;
        private int maxQuantity;
        private long totalPrice;
        private long minPrice = Long.MAX_VALUE;
        private long maxPrice = Long.MIN_VALUE;
        // 마지막 호출 시각 / 호출 수 = 평균 간격 (0초부터 첫 호출까지도 간격 하나로 센다)
        private double lastTime;
        private final Map<Integer, Integer> quantityDistribution = new TreeMap<>();
        private final Map<SkipReason, Integer> skips = new EnumMap<>(SkipReason.class);

        void record(double time, BotDecision decision) {
            calls++;
            lastTime = time;
            if (!decision.isOrder()) {
                skips.merge(decision.skipReason(), 1, Integer::sum);
                return;
            }
            orders++;
            totalQuantity += decision.quantity();
            maxQuantity = Math.max(maxQuantity, decision.quantity());
            quantityDistribution.merge(decision.quantity(), 1, Integer::sum);
            totalPrice += decision.price();
            minPrice = Math.min(minPrice, decision.price());
            maxPrice = Math.max(maxPrice, decision.price());
        }
    }

    private static String label(BotSide side) {
        return side == BotSide.BUYER ? "BUY" : "SELL";
    }

    private static String won(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static String number(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
