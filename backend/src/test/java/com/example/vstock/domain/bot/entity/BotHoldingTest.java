package com.example.vstock.domain.bot.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BotHoldingTest {

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);

    @Test
    void 처음에는_예약_없이_전량이_매도_가능하다() {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, 30_000);

        assertThat(holding.getQuantity()).isEqualTo(30_000);
        assertThat(holding.getReservedQuantity()).isZero();
        assertThat(holding.findAvailableQuantity()).isEqualTo(30_000);
    }

    @Test
    void 예약하면_가용_수량만_줄고_보유_수량은_그대로다() {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, 10);

        holding.reserve(4);

        assertThat(holding.getQuantity()).isEqualTo(10);
        assertThat(holding.getReservedQuantity()).isEqualTo(4);
        assertThat(holding.findAvailableQuantity()).isEqualTo(6);
    }

    @Test
    void 가용_수량까지는_예약할_수_있고_넘으면_예외다() {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, 10);
        holding.reserve(4);

        holding.reserve(6);
        assertThat(holding.findAvailableQuantity()).isZero();

        assertThatThrownBy(() -> holding.reserve(1)).isInstanceOf(IllegalStateException.class);
        assertThat(holding.getReservedQuantity()).isEqualTo(10);
    }

    @Test
    void 예약을_풀면_가용_수량이_돌아온다() {
        BotHolding holding = new BotHolding(Persona.CONSERVATIVE, stock, 10);
        holding.reserve(5);

        holding.release(5);

        assertThat(holding.getReservedQuantity()).isZero();
        assertThat(holding.findAvailableQuantity()).isEqualTo(10);
    }

    @Test
    void 예약보다_많이_풀_수_없다() {
        BotHolding holding = new BotHolding(Persona.CONSERVATIVE, stock, 10);
        holding.reserve(3);

        assertThatThrownBy(() -> holding.release(4)).isInstanceOf(IllegalStateException.class);
        assertThat(holding.getReservedQuantity()).isEqualTo(3);
    }

    @Test
    void 매도_체결은_예약과_보유를_함께_줄인다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 10);
        holding.reserve(5);

        holding.decrease(2);

        assertThat(holding.getQuantity()).isEqualTo(8);
        assertThat(holding.getReservedQuantity()).isEqualTo(3);
        assertThat(holding.findAvailableQuantity()).isEqualTo(5);
    }

    @Test
    void 전량_매도해도_수량_0으로_남는다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 3);
        holding.reserve(3);

        holding.decrease(3);

        assertThat(holding.getQuantity()).isZero();
        assertThat(holding.getReservedQuantity()).isZero();
    }

    @Test
    void 예약되지_않은_수량은_매도_체결될_수_없다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 10);
        holding.reserve(2);

        assertThatThrownBy(() -> holding.decrease(3)).isInstanceOf(IllegalStateException.class);
        assertThat(holding.getQuantity()).isEqualTo(10);
        assertThat(holding.getReservedQuantity()).isEqualTo(2);
    }

    @Test
    void 예약이_풀린_뒤_늦은_매도_체결은_보유_수량만_줄인다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 10);
        holding.reserve(3);

        holding.decreaseUnreserved(2);

        assertThat(holding.getQuantity()).isEqualTo(8);
        assertThat(holding.getReservedQuantity()).isEqualTo(3);
        assertThatThrownBy(() -> holding.decreaseUnreserved(6)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> holding.decreaseUnreserved(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 매수_체결은_보유_수량만_늘린다() {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, 0);

        holding.increase(7);

        assertThat(holding.getQuantity()).isEqualTo(7);
        assertThat(holding.getReservedQuantity()).isZero();
        assertThat(holding.findAvailableQuantity()).isEqualTo(7);
    }

    @Test
    void 보유_수량이_int_범위를_넘으면_예외다() {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, Integer.MAX_VALUE);

        assertThatThrownBy(() -> holding.increase(1)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void 수량은_0보다_커야_한다(int value) {
        BotHolding holding = new BotHolding(Persona.AGGRESSIVE, stock, 10);
        holding.reserve(5);

        assertThatThrownBy(() -> holding.reserve(value)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holding.release(value)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holding.decrease(value)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holding.increase(value)).isInstanceOf(IllegalArgumentException.class);
        assertThat(holding.getQuantity()).isEqualTo(10);
        assertThat(holding.getReservedQuantity()).isEqualTo(5);
    }

    @Test
    void 시드_수량은_음수일_수_없다() {
        assertThatThrownBy(() -> new BotHolding(Persona.AGGRESSIVE, stock, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
