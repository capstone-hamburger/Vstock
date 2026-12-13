package com.example.vstock.domain.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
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
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

/** 목록의 cancelable은 같은 설정에서 DELETE /orders/{id}가 성공하는지와 같아야 한다. */
class OrderServiceCancelableTest {

    private final EngineGateway gateway = mock(EngineGateway.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final TradeRepository tradeRepository = mock(TradeRepository.class);
    private final OrderService orderService = new OrderService(null, null, gateway, null,
            orderRepository, tradeRepository);

    @Test
    void 엔진을_끄면_동기화_상태가_없는_대기_주문도_취소할_수_있다() {
        assertThat(findCancelable(false, createOrder(null))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(EngineSyncStatus.class)
    void 엔진을_끄면_동기화_상태와_상관없이_잔량이_남은_대기_주문은_취소할_수_있다(EngineSyncStatus sync) {
        assertThat(findCancelable(false, createOrder(sync))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(EngineSyncStatus.class)
    void 엔진을_켜면_엔진_접수가_끝난_주문만_취소할_수_있다(EngineSyncStatus sync) {
        assertThat(findCancelable(true, createOrder(sync))).isEqualTo(sync == EngineSyncStatus.SYNCED);
    }

    @Test
    void 엔진을_켜면_동기화_상태가_없는_주문은_취소할_수_없다() {
        assertThat(findCancelable(true, createOrder(null))).isFalse();
    }

    @Test
    void 잔량이_없거나_끝난_주문은_엔진_설정과_상관없이_취소할_수_없다() {
        Order filled = createOrder(EngineSyncStatus.SYNCED);
        ReflectionTestUtils.setField(filled, "filledQuantity", 10);
        Order canceled = createOrder(EngineSyncStatus.SYNCED);
        ReflectionTestUtils.setField(canceled, "status", OrderStatus.CANCELED);

        for (boolean enabled : List.of(true, false)) {
            assertThat(findCancelable(enabled, filled)).isFalse();
            assertThat(findCancelable(enabled, canceled)).isFalse();
        }
    }

    private boolean findCancelable(boolean engineEnabled, Order order) {
        when(gateway.isEnabled()).thenReturn(engineEnabled);
        when(orderRepository.findUserOrders(any(), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(order));
        when(tradeRepository.findOrderFillTotals(anyList())).thenReturn(List.of());
        List<OrderSummaryResponse> orders = orderService.findOrders(1L, null, null, null, 20).orders();
        assertThat(orders).hasSize(1);
        return orders.getFirst().cancelable();
    }

    private static Order createOrder(EngineSyncStatus sync) {
        Stock stock = new Stock("테스트", Sector.IT, 10_000L);
        ReflectionTestUtils.setField(stock, "stockId", 1L);
        Order order = Order.ofUser(new User("회원", "cancel@test.com", "password", 100_000L, 0L),
                stock, OrderType.BUY, 10, 10_000L);
        ReflectionTestUtils.setField(order, "orderId", 1L);
        ReflectionTestUtils.setField(order, "engineSyncStatus", sync);
        return order;
    }
}
