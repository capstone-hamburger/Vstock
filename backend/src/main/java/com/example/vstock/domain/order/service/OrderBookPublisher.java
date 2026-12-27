package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.OrderBookResponse;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.global.sse.SseHub;
import com.example.vstock.global.sse.StreamTopic;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 구독 중인 종목의 호가창을 일정 간격으로 다시 계산해, 바뀌었을 때만 {@code orderbook:{stockId}}로 보낸다.
 *
 * <p>호가는 주문 접수·취소·체결·폐장 정리 등 여러 곳에서 바뀌므로 각 지점에 발행을 붙이지 않고 주기적으로 계산한다.
 * 구독자가 없는 종목은 계산하지 않는다. 처음 화면을 열 때는 REST({@code GET /stocks/{id}/orderbook})로 받으므로,
 * 바뀌지 않은 호가는 다시 보내지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderBookPublisher {

    private final SseHub hub;
    private final OrderBookService orderBookService;
    private final StockMessagePublisher messagePublisher;

    // 종목 ID → 마지막으로 보낸 호가. 스케줄러 스레드 하나에서만 쓰지만 테스트 호출을 위해 동시 맵을 쓴다.
    private final Map<Long, OrderBookResponse> lastSent = new ConcurrentHashMap<>();

    @Scheduled(fixedDelayString = "${vstock.stream.orderbook-flush-millis:500}")
    public void publishChangedOrderBooks() {
        Set<String> topics = hub.findSubscribedTopics(StreamTopic.ORDERBOOK_PREFIX);
        // 구독이 끊긴 종목은 잊는다. 다시 구독하면 REST로 받은 뒤 바뀐 것부터 받는다.
        lastSent.keySet().removeIf(stockId -> !topics.contains(StreamTopic.stockOrderbook(stockId)));
        for (String topic : topics) {
            try {
                long stockId = StreamTopic.parseOrderbookStockId(topic);
                OrderBookResponse book = orderBookService.calculate(stockId);
                if (!book.equals(lastSent.get(stockId))) {
                    lastSent.put(stockId, book);
                    messagePublisher.publishOrderbook(stockId, book);
                }
            } catch (RuntimeException e) {
                // 한 종목의 실패가 다른 종목 발행이나 스케줄러를 멈추지 않게 한다
                log.warn("호가 발행 실패 topic={}", topic, e);
            }
        }
    }
}
