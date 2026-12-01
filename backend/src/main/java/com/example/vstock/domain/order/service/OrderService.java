package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineUnavailableException;
import com.example.vstock.infra.engine.EngineProperties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 주문 API의 진입점. DB 트랜잭션({@link OrderCommandService})과 엔진 호출({@link OrderEngineService})을 순서대로
 * 묶는다. 이 클래스는 트랜잭션을 열지 않는다. DB 커밋 뒤에 엔진을 호출해야 롤백된 주문이 엔진에 남지 않는다.
 *
 * <p>엔진 결과는 {@code vstock.engine.request-timeout}까지 기다려 응답에 담는다. 그 안에 오지 않으면 대기
 * 상태(PENDING)로 응답하고, 결과는 도착하는 대로(또는 재연결 복구에서) 반영된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderCommandService commandService;
    private final OrderEngineService engineService;
    private final EngineGateway gateway;
    private final EngineProperties properties;

    public OrderResponse createOrder(Long userId, CreateOrderRequest request) {
        if (!gateway.isEnabled()) {
            return commandService.createOrder(userId, request, false);
        }
        requireReady(request.getStockId());
        OrderResponse created = commandService.createOrder(userId, request, true);
        awaitEngine(engineService.submitOrder(created.getOrderId()), created.getOrderId());
        return commandService.findOrder(created.getOrderId());
    }

    public OrderResponse deleteOrder(Long userId, Long orderId) {
        if (!gateway.isEnabled()) {
            return commandService.deleteOrder(userId, orderId);
        }
        var order = commandService.updateOrderToCanceling(userId, orderId);
        awaitEngine(engineService.cancelOrder(order.getOrderId()), orderId);
        return commandService.findOrder(orderId);
    }

    private void requireReady(Long stockId) {
        if (stockId != null && !gateway.isReady(stockId)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "체결 엔진에 연결되지 않았습니다.");
        }
    }

    private void awaitEngine(CompletableFuture<Void> processed, Long orderId) {
        try {
            processed.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException e) {
            log.warn("엔진 결과 대기 시간 초과, 대기 상태로 응답한다. orderId={}", orderId);
        } catch (ExecutionException e) {
            Throwable cause = OrderEngineService.unwrap(e);
            if (cause instanceof EngineUnavailableException) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "체결 엔진에 연결되지 않았습니다.");
            }
            // 응답 유실 등: 주문은 대기 상태로 남고 재연결 복구에서 확정된다.
            log.warn("엔진 결과를 받지 못했다. 재연결 후 복구한다. orderId={}: {}", orderId, cause.getMessage());
        }
    }
}
