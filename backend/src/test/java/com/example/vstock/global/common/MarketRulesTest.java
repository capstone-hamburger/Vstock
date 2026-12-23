package com.example.vstock.global.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class MarketRulesTest {

    private final MarketRules rules = new MarketRules(
            LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30"));

    @Test
    void 개장_시각은_장중이고_폐장_시각은_장중이_아니다() {
        assertThat(rules.isOpen(LocalTime.of(8, 59, 59, 999_999_999))).isFalse();
        assertThat(rules.isOpen(LocalTime.of(9, 0))).isTrue();
        assertThat(rules.isOpen(LocalTime.of(16, 59, 59, 999_999_999))).isTrue();
        assertThat(rules.isOpen(LocalTime.of(17, 0))).isFalse();
    }

    @Test
    void 상하한가는_기준가의_30퍼센트를_오차_없이_계산한다() {
        // double로 계산하면 10000 * 0.7 = 6999.999... 이 될 수 있는 경계
        assertThat(rules.upperLimit(10_000)).isEqualTo(13_000);
        assertThat(rules.lowerLimit(10_000)).isEqualTo(7_000);
    }

    @Test
    void 상한가는_호가_단위로_내리고_하한가는_올린다() {
        // 10,005 × 1.3 = 13,006.5 → 13,000 / 10,005 × 0.7 = 7,003.5 → 7,010
        assertThat(rules.upperLimit(10_005)).isEqualTo(13_000);
        assertThat(rules.lowerLimit(10_005)).isEqualTo(7_010);
    }

    @Test
    void 가격제한폭_경계값은_포함한다() {
        assertThat(rules.isWithinPriceLimit(13_000, 10_000)).isTrue();
        assertThat(rules.isWithinPriceLimit(13_010, 10_000)).isFalse();
        assertThat(rules.isWithinPriceLimit(7_000, 10_000)).isTrue();
        assertThat(rules.isWithinPriceLimit(6_990, 10_000)).isFalse();
    }

    @Test
    void 호가_단위를_판정하고_맞춘다() {
        assertThat(rules.isOnTick(9_920)).isTrue();
        assertThat(rules.isOnTick(9_925)).isFalse();
        assertThat(rules.roundDownToTick(9_929)).isEqualTo(9_920);
        assertThat(rules.roundUpToTick(9_921)).isEqualTo(9_930);
        assertThat(rules.roundDownToTick(9_920)).isEqualTo(9_920);
        assertThat(rules.roundUpToTick(9_920)).isEqualTo(9_920);
    }

    @Test
    void 소수_가격도_호가_단위로_맞춘다() {
        assertThat(rules.roundDownToTick(11_438.7)).isEqualTo(11_430);
        assertThat(rules.roundUpToTick(9_850.01)).isEqualTo(9_860);
        assertThat(rules.roundDownToTick(9_860.0)).isEqualTo(9_860);
        assertThat(rules.roundUpToTick(9_860.0)).isEqualTo(9_860);
    }

    @Test
    void 잘못된_규칙은_만들_수_없다() {
        assertThatThrownBy(() -> new MarketRules(LocalTime.of(17, 0), LocalTime.of(9, 0), 10, new BigDecimal("0.3")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketRules(LocalTime.of(9, 0), LocalTime.of(9, 0), 10, new BigDecimal("0.3")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketRules(LocalTime.of(9, 0), LocalTime.of(17, 0), 0, new BigDecimal("0.3")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketRules(LocalTime.of(9, 0), LocalTime.of(17, 0), 10, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketRules(LocalTime.of(9, 0), LocalTime.of(17, 0), 10, BigDecimal.ONE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
