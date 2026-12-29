package com.example.vstock.global.config;

import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 봇과 장 운영 설정 ({@code vstock.bot.*}).
 *
 * <p>값이 잘못되면 생성자에서 예외를 던져 앱이 기동되지 않는다. 기본값은 노션 문서(발표 자료)의 값이고,
 * 페르소나별 값(band, 보유 비율, 고정 파라미터)은 {@code application.yml}에 둔다.
 *
 * @param market               장 시간, 호가 단위, 가격제한폭
 * @param holding              봇 보유 주식 시드(총량과 페르소나별 비율)
 * @param repeatProbabilityCap 수량을 늘리는 반복 확률 상한. {@code p' = min(p, cap)}
 * @param ordersPerSecond      전체 봇 합산 초당 주문 한도
 * @param orderPriceBands      페르소나별 주문 가격 band(원). 매수는 현재가 + band 이하, 매도는 현재가 − band 이상으로 제한한다.
 *                             모든 페르소나에 있어야 하고, 0보다 크며 호가 단위의 배수여야 한다.
 * @param parameters           페르소나 × 방향(BUYER/SELLER)별 고정 파라미터. LLM 대신 쓰는 값이다.
 * @param marketSession        자동 장 운영 설정
 * @param marketLog            시장 검증 로그(CSV) 설정
 * @param fairPrice            봇 적정가의 기준(종목 가치) 갱신 규칙
 */
@ConfigurationProperties("vstock.bot")
public record BotProperties(
        @DefaultValue Market market,
        @DefaultValue Holding holding,
        @DefaultValue("0.70") double repeatProbabilityCap,
        @DefaultValue("5") int ordersPerSecond,
        Map<Persona, Long> orderPriceBands,
        Map<Persona, Map<BotSide, FixedParameter>> parameters,
        @DefaultValue MarketSession marketSession,
        @DefaultValue MarketLog marketLog,
        @DefaultValue FairPrice fairPrice) {

    public BotProperties {
        if (!(repeatProbabilityCap > 0 && repeatProbabilityCap < 1)) {
            throw new IllegalArgumentException("vstock.bot.repeat-probability-cap은 0보다 크고 1보다 작아야 합니다.");
        }
        if (ordersPerSecond <= 0) {
            throw new IllegalArgumentException("vstock.bot.orders-per-second는 0보다 커야 합니다.");
        }
        orderPriceBands = validateBands(orderPriceBands, market.tickSize());
        parameters = validateParameters(parameters);
    }

    /** 페르소나의 주문 가격 band(원). */
    public long orderPriceBand(Persona persona) {
        return orderPriceBands.get(persona);
    }

    /** 페르소나 × 방향의 고정 파라미터. */
    public FixedParameter parameter(Persona persona, BotSide side) {
        return parameters.get(persona).get(side);
    }

    private static Map<Persona, Long> validateBands(Map<Persona, Long> bands, long tickSize) {
        if (bands == null) {
            throw new IllegalArgumentException("vstock.bot.order-price-bands가 없습니다.");
        }
        Map<Persona, Long> copy = new EnumMap<>(Persona.class);
        for (Persona persona : Persona.values()) {
            Long band = bands.get(persona);
            if (band == null) {
                throw new IllegalArgumentException("vstock.bot.order-price-bands." + persona + " 값이 없습니다.");
            }
            if (band <= 0) {
                throw new IllegalArgumentException("vstock.bot.order-price-bands." + persona + "는 0보다 커야 합니다.");
            }
            if (band % tickSize != 0) {
                throw new IllegalArgumentException(
                        "vstock.bot.order-price-bands." + persona + "는 호가 단위(" + tickSize + ")의 배수여야 합니다.");
            }
            copy.put(persona, band);
        }
        return Map.copyOf(copy);
    }

    private static Map<Persona, Map<BotSide, FixedParameter>> validateParameters(
            Map<Persona, Map<BotSide, FixedParameter>> parameters) {
        if (parameters == null) {
            throw new IllegalArgumentException("vstock.bot.parameters가 없습니다.");
        }
        Map<Persona, Map<BotSide, FixedParameter>> copy = new EnumMap<>(Persona.class);
        for (Persona persona : Persona.values()) {
            Map<BotSide, FixedParameter> sides = parameters.get(persona);
            Map<BotSide, FixedParameter> sideCopy = new EnumMap<>(BotSide.class);
            for (BotSide side : BotSide.values()) {
                FixedParameter parameter = sides == null ? null : sides.get(side);
                if (parameter == null) {
                    throw new IllegalArgumentException("vstock.bot.parameters." + persona + "." + side + " 값이 없습니다.");
                }
                sideCopy.put(side, parameter);
            }
            copy.put(persona, Map.copyOf(sideCopy));
        }
        return Map.copyOf(copy);
    }

    /**
     * 장 시간과 가격 규칙.
     *
     * @param openTime       개장 시각 (포함)
     * @param closeTime      폐장 시각 (제외)
     * @param tickSize       호가 단위(원)
     * @param priceLimitRate 가격제한폭 비율 (0.30 = 기준가 ±30%)
     */
    public record Market(
            @DefaultValue("09:00") LocalTime openTime,
            @DefaultValue("17:00") LocalTime closeTime,
            @DefaultValue("10") long tickSize,
            @DefaultValue("0.30") BigDecimal priceLimitRate) {

        public Market {
            // 규칙 객체를 만들어 보면서 같은 검증을 한다
            new MarketRules(openTime, closeTime, tickSize, priceLimitRate);
        }

        public MarketRules toRules() {
            return new MarketRules(openTime, closeTime, tickSize, priceLimitRate);
        }
    }

    /**
     * 봇 보유 주식 시드. 같은 페르소나의 매수·매도 봇이 하나의 보유 풀을 같이 쓴다.
     *
     * @param totalQuantity 봇 전체 보유 주식 수. 검증 지표로 이 합이 항상 유지돼야 한다.
     * @param ratios        페르소나별 비율(정수 %). 모든 페르소나에 있어야 하고 합이 100이어야 한다.
     */
    public record Holding(
            @DefaultValue("100000") long totalQuantity,
            Map<Persona, Integer> ratios) {

        // 설정이 없을 때의 비율 (공격형 30 / 안정형 40 / 추세추종형 30)
        private static final Map<Persona, Integer> DEFAULT_RATIOS = Map.of(
                Persona.AGGRESSIVE, 30, Persona.CONSERVATIVE, 40, Persona.MOMENTUM, 30);

        public Holding {
            if (totalQuantity <= 0) {
                throw new IllegalArgumentException("vstock.bot.holding.total-quantity는 0보다 커야 합니다.");
            }
            if (ratios == null || ratios.isEmpty()) {
                ratios = DEFAULT_RATIOS;
            }
            Map<Persona, Integer> copy = new EnumMap<>(Persona.class);
            int sum = 0;
            for (Persona persona : Persona.values()) {
                Integer ratio = ratios.get(persona);
                if (ratio == null || ratio < 0) {
                    throw new IllegalArgumentException("vstock.bot.holding.ratios." + persona + "는 0 이상이어야 합니다.");
                }
                if (totalQuantity * ratio % 100 != 0) {
                    throw new IllegalArgumentException(
                            "vstock.bot.holding.ratios." + persona + "로 나눈 수량이 정수가 아닙니다.");
                }
                copy.put(persona, ratio);
                sum += ratio;
            }
            if (sum != 100) {
                throw new IllegalArgumentException("vstock.bot.holding.ratios의 합은 100이어야 합니다. (현재 " + sum + ")");
            }
            ratios = Map.copyOf(copy);
        }

        /** 페르소나에 배분할 시드 수량. */
        public long quantityOf(Persona persona) {
            return totalQuantity * ratios.get(persona) / 100;
        }
    }

    /**
     * 봇 1개의 고정 파라미터. LLM 연동 전까지 매일 이 값을 쓴다.
     *
     * @param midPrice      P50. 주문 확률이 정확히 50%가 되는 가격
     * @param priceStep     확률이 1%p 바뀌는 데 필요한 가격 변화 (0보다 커야 함)
     * @param ratePerMinute 분당 평균 참여 횟수 N. 평균 호출 간격은 60/N초 (0보다 커야 함)
     */
    public record FixedParameter(long midPrice, long priceStep, double ratePerMinute) {

        public FixedParameter {
            if (midPrice <= 0) {
                throw new IllegalArgumentException("mid-price는 0보다 커야 합니다.");
            }
            if (priceStep <= 0) {
                throw new IllegalArgumentException("price-step은 0보다 커야 합니다.");
            }
            if (!(ratePerMinute > 0)) {
                throw new IllegalArgumentException("rate-per-minute은 0보다 커야 합니다.");
            }
        }
    }

    /**
     * @param autoRun false면 1초마다 장 시간을 확인하는 자동 운영을 끈다. 테스트는 false로 두고 직접 호출한다.
     */
    public record MarketSession(@DefaultValue("true") boolean autoRun) {
    }

    /**
     * @param enabled   시장 검증 로그(CSV)를 남길지
     * @param directory CSV를 쓸 디렉터리. 상대 경로는 실행 디렉터리 기준이다.
     */
    public record MarketLog(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("logs/market") Path directory) {
    }

    /**
     * 봇 적정가의 기준값(종목 가치, {@code stocks.fair_price}) 갱신 규칙.
     *
     * <p>적정가를 현재가에 묶으면 한 번 튄 체결가가 다음 날 봇의 정상 가격이 돼 되돌아오지 않는다. 그래서 가치를 따로 두고
     * 폐장 때 그날 거래량 가중 평균가를 조금씩만 누적 반영한다: {@code 새 가치 = (1 − smoothing) × 가치 + smoothing × 평균가}.
     * 뉴스가 있는 날에는 그날 봇 적정가의 중심을 뉴스 영향만큼 더 옮긴다(저장하지 않음).
     *
     * @param smoothing          누적 반영 비율 α (0 초과 1 이하). 0.2면 하루에 평균가와의 차이의 20%만 따라간다
     * @param maxDailyChangeRate 하루 가치 변화 한도 (0.05 = ±5%)
     * @param maxNewsImpactRate  뉴스로 그날 중심을 옮기는 한도 (0.05 = ±5%)
     */
    public record FairPrice(
            @DefaultValue("0.2") double smoothing,
            @DefaultValue("0.05") double maxDailyChangeRate,
            @DefaultValue("0.05") double maxNewsImpactRate) {

        public FairPrice {
            if (!(smoothing > 0 && smoothing <= 1)) {
                throw new IllegalArgumentException("vstock.bot.fair-price.smoothing은 0보다 크고 1 이하여야 합니다.");
            }
            if (!(maxDailyChangeRate > 0 && maxDailyChangeRate < 1)) {
                throw new IllegalArgumentException("vstock.bot.fair-price.max-daily-change-rate는 0보다 크고 1보다 작아야 합니다.");
            }
            if (!(maxNewsImpactRate >= 0 && maxNewsImpactRate < 1)) {
                throw new IllegalArgumentException("vstock.bot.fair-price.max-news-impact-rate는 0 이상 1 미만이어야 합니다.");
            }
        }

        /** 폐장 때 새 가치. 평균가 쪽으로 smoothing만큼 옮기되 하루 한도 안으로 맞춘다. */
        public long next(long fairPrice, long averagePrice) {
            double moved = (1 - smoothing) * fairPrice + smoothing * averagePrice;
            double low = fairPrice * (1 - maxDailyChangeRate);
            double high = fairPrice * (1 + maxDailyChangeRate);
            return Math.max(1, Math.round(Math.clamp(moved, low, high)));
        }

        /** 뉴스 영향(%)을 한도 안으로 맞춘다. */
        public double clampNewsImpactPercent(double percent) {
            double limit = maxNewsImpactRate * 100;
            return Math.clamp(percent, -limit, limit);
        }

        /** 그날 봇 적정가의 중심. 가치를 뉴스 영향(%)만큼 옮긴다. */
        public long anchor(long fairPrice, double newsImpactPercent) {
            return Math.max(1, Math.round(fairPrice * (1 + clampNewsImpactPercent(newsImpactPercent) / 100)));
        }
    }
}
