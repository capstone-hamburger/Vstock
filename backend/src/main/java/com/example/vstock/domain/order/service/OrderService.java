package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.FindOrderListResponse;
import com.example.vstock.domain.order.dto.FindTradeListResponse;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.dto.OrderSummaryResponse;
import com.example.vstock.domain.order.dto.TradeResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.trade.repository.TradeRepository;
import com.example.vstock.global.log.TradeLog;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineProperties;
import com.example.vstock.infra.engine.EngineUnavailableException;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 주문 API의 진입점. DB 트랜잭션({@link OrderCommandService})과 엔진 호출({@link OrderEngineService})을 순서대로
 * 묶는다. 쓰기 요청은 여기서 트랜잭션을 열지 않는다. DB 커밋 뒤에 엔진을 호출해야 롤백된 주문이 엔진에 남지 않는다.
 *
 * <p>엔진 결과는 {@code vstock.engine.request-timeout}까지 기다려 응답에 담는다. 그 안에 오지 않으면 대기
 * 상태(PENDING)로 응답한다. 수신함에 저장된 결과는 도착 순서대로 반영한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderCommandService commandService;
    private final OrderEngineService engineService;
    private final EngineGateway gateway;
    private final EngineProperties properties;
    private final OrderRepository orderRepository;
    private final TradeRepository tradeRepository;
    private final Object[] attemptLocks = IntStream.range(0, 64).mapToObj(ignored -> new Object()).toArray();

    // 주문과 체결 집계는 같은 시점의 데이터로 응답한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FindOrderListResponse findOrders(Long userId, Set<OrderStatus> statuses, Long stockId,
                                             Long cursor, int size) {
        List<Order> rows = orderRepository.findUserOrders(userId, statuses, stockId, cursor, PageRequest.of(0, size + 1));
        if (rows.isEmpty()) {
            return new FindOrderListResponse(List.of(), null);
        }

        boolean hasMore = rows.size() > size;
        List<Order> page = rows.subList(0, Math.min(rows.size(), size));
        Long nextCursor = hasMore ? page.getLast().getOrderId() : null;
        return new FindOrderListResponse(summarize(page), nextCursor);
    }

    /**
     * 주문 ID들의 요약. 주문 목록과 같은 형태이고, 주문 ID 오름차순이다. 없는 ID와 봇 주문은 빠진다.
     * 주문 알림 스트림이 바뀐 주문을 보낼 때 쓴다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<OrderSummaryResponse> findOrderSummaries(Collection<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return List.of();
        }
        List<Order> orders = orderRepository.findUserOrdersByIds(orderIds);
        return summarize(orders);
    }

    private List<OrderSummaryResponse> summarize(List<Order> orders) {
        List<Long> orderIds = orders.stream().map(Order::getOrderId).toList();
        Map<Long, Long> averagePrices = new HashMap<>();
        for (var totals : tradeRepository.findOrderFillTotals(orderIds)) {
            long averagePrice = totals.amount().divide(totals.quantity(), 0, RoundingMode.HALF_UP).longValueExact();
            averagePrices.put(totals.orderId(), averagePrice);
        }
        Map<Long, Boolean> readyStocks = new HashMap<>();
        return orders.stream()
                .map(order -> OrderSummaryResponse.from(order, averagePrices.get(order.getOrderId()),
                        isCancelable(order, readyStocks)))
                .toList();
    }

    // deleteOrder와 같은 조건이다. DB 전용 주문은 엔진 설정과 상관없이 DB에서 바로 취소하고, 엔진 관리 주문은
    // 엔진 접수가 끝났고(SYNCED) 해당 종목 엔진 연결이 준비됐을 때만 취소할 수 있다. 종목 준비 여부는 종목별로 한 번만 묻는다.
    private boolean isCancelable(Order order, Map<Long, Boolean> readyStocks) {
        if (order.getStatus() != OrderStatus.PENDING || order.getRemainingQuantity() <= 0) {
            return false;
        }
        EngineSyncStatus sync = order.getEngineSyncStatus();
        if (sync == null) {
            return true;
        }
        return sync == EngineSyncStatus.SYNCED
                && readyStocks.computeIfAbsent(order.getStock().getStockId(), gateway::isReady);
    }

    @Transactional(readOnly = true)
    public FindTradeListResponse findOrderTrades(Long userId, Long orderId) {
        if (!orderRepository.findUserOrderPresent(userId, orderId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다.");
        }
        List<TradeResponse> trades = tradeRepository.findOrderTrades(orderId).stream()
                .map(TradeResponse::from)
                .toList();
        return new FindTradeListResponse(orderId, trades);
    }

    public OrderResponse createOrder(Long userId, CreateOrderRequest request) {
        if (!gateway.isEnabled()) {
            return commandService.createOrder(userId, request, false);
        }
        requireReady(request.getStockId());
        OrderResponse created = commandService.createOrder(userId, request, true);
        logUserOrder(userId, request, created.getOrderId());
        awaitEngine(engineService.submitOrder(created.getOrderId()), created.getOrderId());
        return commandService.findOrder(created.getOrderId());
    }

    public OrderResponse deleteOrder(Long userId, Long orderId) {
        awaitEngine(engineService.updateOrderCancellation(userId, orderId), orderId);
        return commandService.findOrder(orderId);
    }

    public OrderCommandService.OrderOutcome createIdempotentOrder(Long userId, CreateOrderRequest request, String key) {
        int lockIndex = Math.floorMod(Objects.hash(userId, key), attemptLocks.length);
        synchronized (attemptLocks[lockIndex]) {
            boolean enabled = gateway.isEnabled();
            var attempt = commandService.createOrderSubmission(userId, request, key, enabled,
                    request.getStockId() != null && gateway.isReady(request.getStockId()));
            ResponseStatusException failure = null;
            if (enabled && attempt.newOrderId() != null) {
                logUserOrder(userId, request, attempt.newOrderId());
                try {
                    awaitEngine(engineService.submitOrder(attempt.newOrderId()), attempt.newOrderId());
                } catch (ResponseStatusException e) {
                    failure = e;
                }
            }
            return commandService.updateOrderSubmissionResponse(attempt.submissionId(), failure);
        }
    }

    // 커밋 뒤 엔진 제출 직전에 남겨 주문 줄이 그 주문의 체결 줄보다 먼저 나오게 한다
    private static void logUserOrder(Long userId, CreateOrderRequest request, Long orderId) {
        TradeLog.userOrder(userId, request.getType() == OrderType.BUY, request.getPrice(), request.getQuantity(),
                orderId);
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
            log.warn("엔진 결과를 확정하지 못했다. orderId={}: {}", orderId, cause.getMessage());
        }
    }
}
