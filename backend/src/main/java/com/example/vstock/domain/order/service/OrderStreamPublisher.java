package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.OrderSummaryResponse;
import com.example.vstock.global.sse.SseHub;
import com.example.vstock.global.sse.StreamTopic;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 바뀐 회원 주문을 모았다가 일정 간격으로 {@code orders:{userId}} 토픽에 보낸다.
 *
 * <p>커밋 스레드(체결 정산 등)를 막지 않도록 표시만 받고, 조회와 전송은 스케줄러에서 한다. 같은 주문이 간격 안에
 * 여러 번 바뀌면 마지막 상태 한 번만 보낸다. 알림을 구독 중이 아닌 회원의 주문은 조회하지 않고 버린다.
 * 보내는 형태는 주문 목록({@code GET /users/me/orders})의 항목과 같다.
 */
@Slf4j
@Component
public class OrderStreamPublisher {

    private final SseHub hub;
    // OrderService → 엔진 → … 로 이어지는 빈 순환을 피하려고 조회할 때 가져온다
    private final ObjectProvider<OrderService> orderService;
    // 주문 ID → 회원 ID
    private final Map<Long, Long> changed = new ConcurrentHashMap<>();

    public OrderStreamPublisher(SseHub hub, ObjectProvider<OrderService> orderService) {
        this.hub = hub;
        this.orderService = orderService;
    }

    public void markChanged(Long userId, Long orderId) {
        if (userId != null && orderId != null && hub.hasSubscribers(StreamTopic.userOrders(userId))) {
            changed.put(orderId, userId);
        }
    }

    @Scheduled(fixedDelayString = "${vstock.stream.order-flush-millis:200}")
    public void publishChangedOrders() {
        if (changed.isEmpty()) {
            return;
        }
        Map<Long, Long> batch = new HashMap<>();
        for (Long orderId : Set.copyOf(changed.keySet())) {
            Long userId = changed.remove(orderId);
            if (userId != null) {
                batch.put(orderId, userId);
            }
        }
        try {
            List<OrderSummaryResponse> summaries = orderService.getObject().findOrderSummaries(batch.keySet());
            for (OrderSummaryResponse summary : summaries) {
                hub.send(StreamTopic.userOrders(batch.get(summary.orderId())), summary);
            }
        } catch (RuntimeException e) {
            // 놓친 변경은 클라이언트가 재연결 때 목록을 다시 받아 맞춘다
            log.warn("주문 알림 발행 실패 orders={}", batch.size(), e);
        }
    }
}
