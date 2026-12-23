package com.example.vstock.domain.userstock.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import org.junit.jupiter.api.Test;

class UserStockTest {

    private final User user = new User("u", "holding@test.com", "pw", 0L, 0L);
    private final Stock stock = new Stock("holding", Sector.IT, 1L);

    @Test
    void 매수_체결은_수량_가중_평균으로_매입단가를_다시_계산한다() {
        UserStock holding = new UserStock(user, stock, 10, 9_000L);
        holding.addQuantity(5, 10_000L);
        assertThat(holding.getQuantity()).isEqualTo(15);
        assertThat(holding.getPrice()).isEqualTo(9_333L);   // (90,000 + 50,000) / 15 = 9,333.33
    }

    @Test
    void 매도_체결은_수량만_줄이고_보유량을_넘을_수_없다() {
        UserStock holding = new UserStock(user, stock, 3, 9_000L);
        holding.subtractQuantity(2);
        assertThat(holding.getQuantity()).isEqualTo(1);
        assertThat(holding.getPrice()).isEqualTo(9_000L);
        assertThatThrownBy(() -> holding.subtractQuantity(2)).isInstanceOf(IllegalStateException.class);
    }
}
