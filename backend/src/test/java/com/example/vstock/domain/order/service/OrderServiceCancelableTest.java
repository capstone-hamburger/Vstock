package com.example.vstock.domain.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.order.dto.OrderSummaryResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.trade.repository.TradeRepository;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.infra.engine.EngineGateway;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

/** 목록의 cancelable은 같은 엔진 상태에서 DELETE /orders/{id}가 취소를 접수하는지와 같아야 한다. */
class OrderServiceCancelableTest {

    private final EngineGateway gateway = mock(EngineGateway.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final TradeRepository tradeRepository = mock(TradeRepository.class);
    private final OrderService orderService = new OrderService(null, null, gateway, null,
            orderRepository, tradeRepository);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void DB_전용_주문은_엔진_설정과_상관없이_취소할_수_있다(boolean engineEnabled) {
        assertThat(findCancelable(engineEnabled, false, createOrder(null))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(EngineSyncStatus.class)
    void 종목_엔진이_준비되면_엔진_접수가_끝난_주문만_취소할_수_있다(EngineSyncStatus sync) {
        assertThat(findCancelable(true, true, createOrder(sync))).isEqualTo(sync == EngineSyncStatus.SYNCED);
    }

    @ParameterizedTest
    @EnumSource(EngineSyncStatus.class)
    void 종목_엔진이_준비되지_않으면_엔진_관리_주문은_취소할_수_없다(EngineSyncStatus sync) {
        for (boolean enabled : List.of(true, false)) {
            assertThat(findCancelable(enabled, false, createOrder(sync))).isFalse();
        }
    }

    @Test
    void 종목_엔진이_복구_중이면_접수가_끝난_주문도_취소할_수_없다() {
        // RECOVERING 종목은 EngineGateway.isReady가 false다.
        assertThat(findCancelable(true, false, createOrder(EngineSyncStatus.SYNCED))).isFalse();
    }

    @Test
    void 잔량이_없거나_끝난_주문은_엔진_상태와_상관없이_취소할_수_없다() {
        Order filled = createOrder(EngineSyncStatus.SYNCED);
        ReflectionTestUtils.setField(filled, "filledQuantity", 10);
        Order canceled = createOrder(EngineSyncStatus.SYNCED);
        ReflectionTestUtils.setField(canceled, "status", OrderStatus.CANCELED);
        Order localFilled = createOrder(null);
        ReflectionTestUtils.setField(localFilled, "filledQuantity", 10);

        for (boolean ready : List.of(true, false)) {
            assertThat(findCancelable(true, ready, filled)).isFalse();
            assertThat(findCancelable(true, ready, canceled)).isFalse();
            assertThat(findCancelable(true, ready, localFilled)).isFalse();
        }
    }

    @Test
    void 종목_엔진_준비_여부는_종목별로_한_번만_확인한다() {
        when(gateway.isReady(1L)).thenReturn(true);
        when(gateway.isReady(2L)).thenReturn(false);
        Order first = createOrder(EngineSyncStatus.SYNCED);
        Order second = createOrder(EngineSyncStatus.SYNCED);
        ReflectionTestUtils.setField(second, "orderId", 2L);
        Order otherStock = createOrder(EngineSyncStatus.SYNCED, 2L);
        ReflectionTestUtils.setField(otherStock, "orderId", 3L);

        List<OrderSummaryResponse> orders = findOrders(List.of(first, second, otherStock));

        assertThat(orders).extracting(OrderSummaryResponse::cancelable).containsExactly(true, true, false);
        verify(gateway, times(1)).isReady(1L);
        verify(gateway, times(1)).isReady(2L);
    }

    private boolean findCancelable(boolean engineEnabled, boolean stockReady, Order order) {
        when(gateway.isEnabled()).thenReturn(engineEnabled);
        when(gateway.isReady(anyLong())).thenReturn(stockReady);
        List<OrderSummaryResponse> orders = findOrders(List.of(order));
        assertThat(orders).hasSize(1);
        return orders.getFirst().cancelable();
    }

    private List<OrderSummaryResponse> findOrders(List<Order> rows) {
        when(orderRepository.findUserOrders(any(), any(), any(), any(), any(Pageable.class))).thenReturn(rows);
        when(tradeRepository.findOrderFillTotals(anyList())).thenReturn(List.of());
        return orderService.findOrders(1L, null, null, null, 20).orders();
    }

    private static Order createOrder(EngineSyncStatus sync) {
        return createOrder(sync, 1L);
    }

    private static Order createOrder(EngineSyncStatus sync, Long stockId) {
        Stock stock = new Stock("테스트", Sector.IT, 10_000L);
        ReflectionTestUtils.setField(stock, "stockId", stockId);
        Order order = Order.ofUser(new User("회원", "cancel@test.com", "password", 100_000L, 0L),
                stock, OrderType.BUY, 10, 10_000L);
        ReflectionTestUtils.setField(order, "orderId", 1L);
        ReflectionTestUtils.setField(order, "engineSyncStatus", sync);
        return order;
    }
}
