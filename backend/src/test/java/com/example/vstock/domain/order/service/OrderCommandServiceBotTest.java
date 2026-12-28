package com.example.vstock.domain.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.service.BotHoldingService;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.repository.OrderSubmissionRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.userstock.repository.UserStockRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 봇 주문의 거절·취소가 봇 보유 예약을 반환하는지. */
class OrderCommandServiceBotTest {

    private static final long ORDER_ID = 7L;

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final BotHoldingService botHoldingService = mock(BotHoldingService.class);
    private final OrderCommandService service = new OrderCommandService(orderRepository,
            mock(OrderSubmissionRepository.class), mock(UserRepository.class), mock(StockRepository.class),
            mock(UserStockRepository.class), botHoldingService,
            new com.example.vstock.global.common.MarketRules(java.time.LocalTime.of(9, 0), java.time.LocalTime.of(17, 0), 10,
                    new java.math.BigDecimal("0.30")));

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);
    private final Bot seller = new Bot("MOMENTUM_SELLER", Persona.MOMENTUM, BotSide.SELLER);

    @Test
    void 엔진에_보내지_못한_봇_주문은_거절하고_예약을_반환한다() {
        Order order = stored(Order.ofBot(seller, stock, OrderType.SELL, 4, 10_000L));
        order.updateEngineSyncToSubmitting();

        service.updateUnsentOrder(ORDER_ID);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REJECTED);
        verify(botHoldingService).releaseReservation(order, 4);
    }

    @Test
    void 재적재_중이던_주문은_거절하지_않고_예약도_그대로다() {
        Order order = stored(Order.ofBot(seller, stock, OrderType.SELL, 4, 10_000L));
        order.updateEngineSyncToReplaying();

        service.updateUnsentOrder(ORDER_ID);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(botHoldingService, never()).releaseReservation(any(), anyInt());
    }

    @Test
    void DB_전용_봇_주문은_바로_취소하고_남은_수량의_예약을_반환한다() {
        Order order = stored(Order.ofBot(seller, stock, OrderType.SELL, 4, 10_000L));
        order.applyFill(1);

        Order canceled = service.deleteBotOrder(ORDER_ID, false);

        assertThat(canceled.getStatus()).isEqualTo(OrderStatus.CANCELED);
        verify(botHoldingService).releaseReservation(order, 3);
    }

    @Test
    void 엔진_봇_주문은_취소_요청_상태로_두고_예약은_유지한다() {
        Order order = stored(Order.ofBot(seller, stock, OrderType.SELL, 4, 10_000L));
        order.updateEngineSyncToSynced();

        service.deleteBotOrder(ORDER_ID, true);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getEngineSyncStatus()).isEqualTo(EngineSyncStatus.CANCELING);
        verify(botHoldingService, never()).releaseReservation(any(), anyInt());
    }

    @Test
    void 엔진이_준비되지_않았으면_엔진_봇_주문은_취소할_수_없다() {
        Order order = stored(Order.ofBot(seller, stock, OrderType.SELL, 4, 10_000L));
        order.updateEngineSyncToSynced();

        assertThatThrownBy(() -> service.deleteBotOrder(ORDER_ID, false)).isInstanceOf(IllegalStateException.class);
        assertThat(order.getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);
    }

    @Test
    void 회원_주문은_봇_취소_경로로_취소할_수_없다() {
        stored(Order.ofUser(mock(User.class), stock, OrderType.SELL, 4, 10_000L));

        assertThatThrownBy(() -> service.deleteBotOrder(ORDER_ID, true)).isInstanceOf(IllegalArgumentException.class);
    }

    private Order stored(Order order) {
        ReflectionTestUtils.setField(order, "orderId", ORDER_ID);
        when(orderRepository.findUserIdsByOrderIds(List.of(ORDER_ID))).thenReturn(List.of());
        when(orderRepository.findAllByOrderIdsForUpdate(List.of(ORDER_ID))).thenReturn(List.of(order));
        return order;
    }
}
