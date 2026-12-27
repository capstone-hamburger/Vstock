package com.example.vstock.domain.order.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.order.dto.OrderBookLevel;
import com.example.vstock.domain.order.dto.OrderBookResponse;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.global.sse.SseHub;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderBookPublisherTest {

    private SseHub hub;
    private OrderBookService orderBookService;
    private StockMessagePublisher messagePublisher;
    private OrderBookPublisher publisher;

    @BeforeEach
    void setUp() {
        hub = mock(SseHub.class);
        orderBookService = mock(OrderBookService.class);
        messagePublisher = mock(StockMessagePublisher.class);
        publisher = new OrderBookPublisher(hub, orderBookService, messagePublisher);
    }

    @Test
    void 구독자가_없으면_계산하지_않는다() {
        when(hub.findSubscribedTopics("orderbook:")).thenReturn(Set.of());

        publisher.publishChangedOrderBooks();

        verify(orderBookService, never()).calculate(anyLong());
        verify(messagePublisher, never()).publishOrderbook(any(), any());
    }

    @Test
    void 호가가_바뀌었을_때만_보낸다() {
        when(hub.findSubscribedTopics("orderbook:")).thenReturn(Set.of("orderbook:1"));
        OrderBookResponse first = book(10);
        OrderBookResponse changed = book(11);
        when(orderBookService.calculate(1L)).thenReturn(first, first, changed);

        publisher.publishChangedOrderBooks();
        publisher.publishChangedOrderBooks();
        publisher.publishChangedOrderBooks();

        verify(messagePublisher).publishOrderbook(1L, first);
        verify(messagePublisher).publishOrderbook(1L, changed);
        verify(messagePublisher, times(2)).publishOrderbook(any(), any());
    }

    @Test
    void 구독이_끊겼다가_다시_생기면_같은_호가도_다시_보낸다() {
        OrderBookResponse same = book(10);
        when(orderBookService.calculate(1L)).thenReturn(same);
        when(hub.findSubscribedTopics("orderbook:"))
                .thenReturn(Set.of("orderbook:1"), Set.of(), Set.of("orderbook:1"));

        publisher.publishChangedOrderBooks();
        publisher.publishChangedOrderBooks();
        publisher.publishChangedOrderBooks();

        verify(messagePublisher, times(2)).publishOrderbook(1L, same);
    }

    @Test
    void 한_종목의_계산_실패가_다른_종목_발행을_막지_않는다() {
        when(hub.findSubscribedTopics("orderbook:")).thenReturn(Set.of("orderbook:1", "orderbook:2"));
        when(orderBookService.calculate(1L)).thenThrow(new IllegalStateException("db"));
        OrderBookResponse second = new OrderBookResponse(2L, List.of(), List.of());
        when(orderBookService.calculate(2L)).thenReturn(second);

        publisher.publishChangedOrderBooks();

        verify(messagePublisher).publishOrderbook(2L, second);
    }

    private static OrderBookResponse book(long askQuantity) {
        return new OrderBookResponse(1L, List.of(new OrderBookLevel(10_010L, askQuantity)),
                List.of(new OrderBookLevel(9_990L, 3L)));
    }
}
