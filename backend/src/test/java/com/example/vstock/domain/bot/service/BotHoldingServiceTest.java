package com.example.vstock.domain.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.user.entity.User;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class BotHoldingServiceTest {

    private final BotHoldingRepository repository = mock(BotHoldingRepository.class);
    private final BotHoldingService service = new BotHoldingService(repository);

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);
    private final Bot buyer = new Bot("MOMENTUM_BUYER", Persona.MOMENTUM, BotSide.BUYER);
    private final Bot seller = new Bot("MOMENTUM_SELLER", Persona.MOMENTUM, BotSide.SELLER);
    private BotHolding holding;

    @BeforeEach
    void setUp() {
        holding = new BotHolding(Persona.MOMENTUM, stock, 100);
        when(repository.findForUpdateByPersonaAndStock(Persona.MOMENTUM, stock)).thenReturn(Optional.of(holding));
    }

    @Test
    void 매수_체결은_보유를_늘린다() {
        service.applyBuyFill(Order.ofBot(buyer, stock, OrderType.BUY, 5, 10_000L), 3);

        assertThat(holding.getQuantity()).isEqualTo(103);
    }

    @Test
    void 매도_체결은_예약과_보유를_함께_줄인다() {
        holding.reserve(5);

        service.applySellFill(Order.ofBot(seller, stock, OrderType.SELL, 5, 10_000L), 2, true);

        assertThat(holding.getQuantity()).isEqualTo(98);
        assertThat(holding.getReservedQuantity()).isEqualTo(3);
    }

    @Test
    void 취소_확정_뒤_늦은_매도_체결은_보유만_줄인다() {
        service.applySellFill(Order.ofBot(seller, stock, OrderType.SELL, 5, 10_000L), 2, false);

        assertThat(holding.getQuantity()).isEqualTo(98);
        assertThat(holding.getReservedQuantity()).isZero();
    }

    @Test
    void 매도_주문의_남은_수량_예약을_푼다() {
        holding.reserve(5);

        service.releaseReservation(Order.ofBot(seller, stock, OrderType.SELL, 5, 10_000L), 5);

        assertThat(holding.getReservedQuantity()).isZero();
        assertThat(holding.getQuantity()).isEqualTo(100);
    }

    @Test
    void 매수_주문과_수량_0은_예약을_건드리지_않는다() {
        service.releaseReservation(Order.ofBot(buyer, stock, OrderType.BUY, 5, 10_000L), 5);
        service.releaseReservation(Order.ofBot(seller, stock, OrderType.SELL, 5, 10_000L), 0);

        verifyNoInteractions(repository);
    }

    @Test
    void 회원_주문은_무시한다() {
        User user = Mockito.mock(User.class);
        Order buy = Order.ofUser(user, stock, OrderType.BUY, 5, 10_000L);
        Order sell = Order.ofUser(user, stock, OrderType.SELL, 5, 10_000L);

        service.applyBuyFill(buy, 5);
        service.applySellFill(sell, 5, true);
        service.releaseReservation(sell, 5);

        verifyNoInteractions(repository);
    }

    @Test
    void 보유_행이_없으면_예외다() {
        when(repository.findForUpdateByPersonaAndStock(Persona.MOMENTUM, stock)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.applyBuyFill(Order.ofBot(buyer, stock, OrderType.BUY, 5, 10_000L), 1))
                .isInstanceOf(IllegalStateException.class);
    }
}
