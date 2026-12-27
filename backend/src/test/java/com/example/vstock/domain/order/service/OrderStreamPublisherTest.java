package com.example.vstock.domain.order.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.order.dto.OrderSummaryResponse;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.global.sse.SseHub;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class OrderStreamPublisherTest {

    private SseHub hub;
    private OrderService orderService;
    private OrderStreamPublisher publisher;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        hub = mock(SseHub.class);
        orderService = mock(OrderService.class);
        ObjectProvider<OrderService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(orderService);
        publisher = new OrderStreamPublisher(hub, provider);
    }

    @Test
    void 알림을_구독하지_않은_회원의_주문은_조회하지_않는다() {
        when(hub.hasSubscribers("orders:1")).thenReturn(false);

        publisher.markChanged(1L, 10L);
        publisher.publishChangedOrders();

        verify(orderService, never()).findOrderSummaries(anyCollection());
        verify(hub, never()).send(any(), any());
    }

    @Test
    void 바뀐_주문을_모아_한_번에_조회하고_회원별_토픽으로_보낸다() {
        when(hub.hasSubscribers("orders:1")).thenReturn(true);
        when(hub.hasSubscribers("orders:2")).thenReturn(true);
        OrderSummaryResponse first = summary(10L);
        OrderSummaryResponse second = summary(20L);
        when(orderService.findOrderSummaries(Set.of(10L, 20L))).thenReturn(List.of(first, second));

        publisher.markChanged(1L, 10L);
        publisher.markChanged(1L, 10L);
        publisher.markChanged(2L, 20L);
        publisher.publishChangedOrders();
        publisher.publishChangedOrders();

        verify(orderService).findOrderSummaries(Set.of(10L, 20L));
        verify(hub).send("orders:1", first);
        verify(hub).send("orders:2", second);
    }

    @Test
    void 조회에_실패해도_예외를_밖으로_던지지_않는다() {
        when(hub.hasSubscribers("orders:1")).thenReturn(true);
        when(orderService.findOrderSummaries(anyCollection())).thenThrow(new IllegalStateException("db"));

        publisher.markChanged(1L, 10L);
        publisher.publishChangedOrders();

        verify(hub, never()).send(eq("orders:1"), any());
    }

    private static OrderSummaryResponse summary(Long orderId) {
        return new OrderSummaryResponse(orderId, 1L, "종목", OrderType.BUY, OrderStatus.PENDING, 10_000L, 3, 1, 2,
                10_000L, true, LocalDateTime.of(2026, 12, 27, 10, 0));
    }
}
