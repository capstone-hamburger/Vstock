package com.example.vstock.domain.stock.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class StockTest {

    @Test
    void 기준가를_주지_않으면_현재가를_기준가로_쓴다() {
        Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);

        assertThat(stock.getBasePrice()).isEqualTo(10_000L);
    }

    @Test
    void 폐장_종가로_기준가를_갱신한다() {
        Stock stock = new Stock("테스트종목", Sector.IT, 10_000L, 10_000L);

        stock.updateBasePrice(9_480L);

        assertThat(stock.getBasePrice()).isEqualTo(9_480L);
        assertThat(stock.getCurrentPrice()).isEqualTo(10_000L);
    }

    @Test
    void 기준가는_0보다_커야_한다() {
        assertThatThrownBy(() -> new Stock("테스트종목", Sector.IT, 10_000L, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);
        assertThatThrownBy(() -> stock.updateBasePrice(0L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @org.junit.jupiter.api.Test
    void 종목_코드는_영문_대문자와_숫자_10자_이하만_받는다() {
        Stock stock = new Stock("코드종목", Sector.IT, 10_000L);
        stock.updateProfile("VSTK1", "소개");
        org.assertj.core.api.Assertions.assertThat(stock.getSymbol()).isEqualTo("VSTK1");
        stock.updateProfile(null, null);
        org.assertj.core.api.Assertions.assertThat(stock.getSymbol()).isNull();
        for (String invalid : new String[]{"vstk", "VS-TK", "", "ABCDEFGHIJK"}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> stock.updateProfile(invalid, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
