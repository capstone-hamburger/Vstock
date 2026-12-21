package com.example.vstock.global.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalTime;

/**
 * 장 운영 규칙: 장 시간, 호가 단위, 가격제한폭.
 *
 * <p>상·하한가는 {@link BigDecimal}로 계산한다. {@code 1.3}, {@code 0.7}을 double로 곱하면
 * {@code 7000.000000000001} 같은 오차가 생겨 경계값이 틀어지기 때문이다.
 *
 * @param openTime       개장 시각 (포함)
 * @param closeTime      폐장 시각 (제외). 개장 시각보다 늦어야 한다.
 * @param tickSize       호가 단위(원). 주문 가격은 이 값의 배수여야 한다.
 * @param priceLimitRate 가격제한폭 비율. 0.30이면 기준가의 ±30%.
 */
public record MarketRules(LocalTime openTime, LocalTime closeTime, long tickSize, BigDecimal priceLimitRate) {

    public MarketRules {
        if (openTime == null || closeTime == null || !openTime.isBefore(closeTime)) {
            throw new IllegalArgumentException("개장 시각은 폐장 시각보다 빨라야 합니다.");
        }
        if (tickSize <= 0) {
            throw new IllegalArgumentException("호가 단위는 0보다 커야 합니다.");
        }
        if (priceLimitRate == null || priceLimitRate.signum() <= 0 || priceLimitRate.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("가격제한폭은 0보다 크고 1보다 작아야 합니다.");
        }
    }

    /** 장중인지: 개장 시각 이상, 폐장 시각 미만. */
    public boolean isOpen(LocalTime now) {
        return !now.isBefore(openTime) && now.isBefore(closeTime);
    }

    /** 상한가: 기준가 × (1 + 비율)을 호가 단위로 내린 값. */
    public long upperLimit(long basePrice) {
        BigDecimal raw = BigDecimal.valueOf(basePrice).multiply(BigDecimal.ONE.add(priceLimitRate));
        return floorToTick(raw);
    }

    /** 하한가: 기준가 × (1 − 비율)을 호가 단위로 올린 값. */
    public long lowerLimit(long basePrice) {
        BigDecimal raw = BigDecimal.valueOf(basePrice).multiply(BigDecimal.ONE.subtract(priceLimitRate));
        return ceilToTick(raw);
    }

    /** 가격이 하한가 이상, 상한가 이하인지. */
    public boolean isWithinPriceLimit(long price, long basePrice) {
        return price >= lowerLimit(basePrice) && price <= upperLimit(basePrice);
    }

    public boolean isOnTick(long price) {
        return price % tickSize == 0;
    }

    public long roundDownToTick(long price) {
        return Math.floorDiv(price, tickSize) * tickSize;
    }

    public long roundUpToTick(long price) {
        return -Math.floorDiv(-price, tickSize) * tickSize;
    }

    /** 소수 가격(의향가 등)을 호가 단위로 내린다. */
    public long roundDownToTick(double price) {
        return floorToTick(BigDecimal.valueOf(price));
    }

    /** 소수 가격(의향가 등)을 호가 단위로 올린다. */
    public long roundUpToTick(double price) {
        return ceilToTick(BigDecimal.valueOf(price));
    }

    private long floorToTick(BigDecimal price) {
        BigDecimal tick = BigDecimal.valueOf(tickSize);
        return price.divide(tick, 0, RoundingMode.FLOOR).multiply(tick).longValueExact();
    }

    private long ceilToTick(BigDecimal price) {
        BigDecimal tick = BigDecimal.valueOf(tickSize);
        return price.divide(tick, 0, RoundingMode.CEILING).multiply(tick).longValueExact();
    }
}
