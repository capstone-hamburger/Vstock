package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.infra.engine.EngineConnectedEvent;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineProperties;
import com.example.vstock.infra.engine.EngineRecoveryRequiredException;
import com.example.vstock.infra.engine.EngineResultService;
import com.example.vstock.infra.engine.EngineTraderId;
import com.example.vstock.infra.engine.dto.EngineCancelRequest;
import com.example.vstock.infra.engine.dto.EngineCurrentPrice;
import com.example.vstock.infra.engine.dto.EngineCurrentPriceRequest;
import com.example.vstock.infra.engine.dto.EngineOrderBook;
import com.example.vstock.infra.engine.dto.EngineOrderRequest;
import com.example.vstock.infra.engine.dto.EngineRequest;
import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import com.example.vstock.infra.engine.entity.EngineResult;
import jakarta.annotation.PreDestroy;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 주문을 엔진에 전달하고 응답을 DB에 반영한다.
 *
 * <p><b>처리 순서</b>: 응답을 받으면 (1) 수신함에 원문 저장(별도 트랜잭션) → (2) 정산 트랜잭션.
 * 종목마다 단일 스레드에서 응답 도착 순서대로 처리해 엔진의 처리 순서와 DB 반영 순서를 맞춘다.
 *
 * <p><b>장애 처리</b>
 * <ul>
 *   <li>연결이 없어 보내지 못함: 엔진이 받지 않았으므로 신규 주문은 REJECTED, 취소 요청은 되돌린다.</li>
 *   <li>보낸 뒤 응답 유실: 수신함을 먼저 반영하고, 결과를 확인할 수 없는 요청이 있으면 종목의 복구를 멈춘다.</li>
 *   <li>정산 트랜잭션 실패: 수신함 행이 미처리로 남아 {@link #retryEngineResults()}가 다시 반영한다.</li>
 *   <li>서버·엔진 재시작: 연결될 때마다 {@link #recover(EngineConnectedEvent)}가 실행된다.</li>
 * </ul>
 */
@Slf4j
@Service
public class OrderEngineService {

    private static final int MAX_ATTEMPTS = 20;

    private final EngineGateway gateway;
    private final EngineResultService engineResultService;
    private final OrderSettlementService settlementService;
    private final OrderCommandService commandService;
    private final OrderRepository orderRepository;
    private final EngineProperties properties;
    private final Map<Long, ExecutorService> executors = new ConcurrentHashMap<>();
    private final Map<Long, Object> dispatchLocks = new ConcurrentHashMap<>();

    public OrderEngineService(EngineGateway gateway, EngineResultService engineResultService,
                              OrderSettlementService settlementService, OrderCommandService commandService,
                              OrderRepository orderRepository, EngineProperties properties) {
        this.gateway = gateway;
        this.engineResultService = engineResultService;
        this.settlementService = settlementService;
        this.commandService = commandService;
        this.orderRepository = orderRepository;
        this.properties = properties;
    }

    /** 저장된 신규 주문(회원·봇)을 엔진에 보낸다. 완료되면 결과가 DB에 반영된 상태다. */
    public CompletableFuture<Void> submitOrder(Long orderId) {
        long stockId = commandService.findOrderById(orderId).getStock().getStockId();
        synchronized (dispatchLock(stockId)) {
            return submitOrder(orderId, EngineSyncStatus.QUEUED, false);
        }
    }

    private CompletableFuture<Void> submitOrder(Long orderId, EngineSyncStatus expected, boolean recovery) {
        Order order = commandService.updateOrderForDispatch(orderId, expected);
        if (order == null) {
            return CompletableFuture.completedFuture(null);
        }
        return dispatch(toOrderRequest(order, order.getRemainingQuantity()), orderId, EngineRequestType.ORDER, recovery);
    }

    public CompletableFuture<Void> updateOrderCancellation(Long userId, Long orderId) {
        long stockId = commandService.findOwnedOrderStockId(userId, orderId);
        synchronized (dispatchLock(stockId)) {
            Order order = commandService.deleteOrder(userId, orderId, gateway.isReady(stockId));
            if (order.getEngineSyncStatus() == null) {
                return CompletableFuture.completedFuture(null);
            }
            return dispatch(toCancelRequest(order), orderId, EngineRequestType.CANCEL, false);
        }
    }

    /** 봇 주문 취소. 회원 취소({@link #updateOrderCancellation})와 같은 순서로 DB 단계 뒤 엔진에 보낸다. */
    public CompletableFuture<Void> updateBotOrderCancellation(Long orderId) {
        long stockId = commandService.findOrderById(orderId).getStock().getStockId();
        synchronized (dispatchLock(stockId)) {
            Order order = commandService.deleteBotOrder(orderId, gateway.isReady(stockId));
            if (order.getEngineSyncStatus() == null) {
                return CompletableFuture.completedFuture(null);
            }
            return dispatch(toCancelRequest(order), orderId, EngineRequestType.CANCEL, false);
        }
    }

    private Object dispatchLock(long stockId) {
        return dispatchLocks.computeIfAbsent(stockId, ignored -> new Object());
    }

    private CompletableFuture<Void> dispatch(EngineRequest request, long orderId, EngineRequestType type,
                                             boolean recovery) {
        long stockId = request.stockId();
        CompletableFuture<EngineResponse> sent = new CompletableFuture<>();
        CompletableFuture<Void> processed = sent.thenAcceptAsync(response -> {
            if (!handleResponse(stockId, orderId, type, response) && recovery) {
                throw new IllegalStateException("복구 응답을 DB에 확정하지 못했습니다. orderId=" + orderId);
            }
        }, executor(stockId));
        if (!gateway.send(request, recovery, sent)) {
            compensateNotSent(orderId, type);
        }
        return processed;
    }

    // 엔진이 받지 않은 요청이므로 DB만 되돌린다.
    private void compensateNotSent(long orderId, EngineRequestType type) {
        if (type == EngineRequestType.ORDER) {
            commandService.updateUnsentOrder(orderId);
        } else {
            commandService.updateOrderToCancelNotSent(orderId);
        }
    }

    private boolean handleResponse(long stockId, long orderId, EngineRequestType type, EngineResponse response) {
        Long engineResultId = createEngineResultWithRetry(stockId, orderId, type, response);
        if (engineResultId == null) {
            // 원문조차 저장하지 못했다. 연결을 끊어 재연결 복구로 넘긴다.
            gateway.requestResync(stockId, "엔진 응답 저장 실패");
            return false;
        }
        return !isReconciliationRequired(stockId) && engineResultService.findFirstUnprocessed(stockId)
                .filter(first -> first.getEngineResultId().equals(engineResultId))
                .map(first -> applyEngineResult(stockId, engineResultId)).orElse(false);
    }

    private Long createEngineResultWithRetry(long stockId, long orderId, EngineRequestType type,
                                             EngineResponse response) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return engineResultService.createEngineResult(stockId, orderId, type, response);
            } catch (RuntimeException e) {
                log.error("엔진 응답 저장 실패 {}회 orderId={} payload={}", attempt, orderId, response.payload(), e);
                sleep(200L * attempt);
            }
        }
        return null;
    }

    private boolean applyEngineResult(long stockId, Long engineResultId) {
        try {
            if (settlementService.updateOrdersByEngineResult(engineResultId)) {
                gateway.requestResync(stockId, "엔진 처리 결과를 알 수 없음");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            log.error("엔진 응답 반영 실패. engineResultId={}", engineResultId, e);
            try {
                if (engineResultService.updateEngineResultFailure(engineResultId, e) >= MAX_ATTEMPTS) {
                    gateway.updateToRecovering(stockId, engineResultId);
                }
            } catch (RuntimeException recordError) {
                log.error("실패 기록도 저장하지 못했다. engineResultId={}", engineResultId, recordError);
            }
            return false;
        }
    }

    /** 반영에 실패한 응답을 다시 반영한다. 같은 응답을 여러 번 반영해도 결과는 한 번이다. */
    @Scheduled(fixedDelayString = "${vstock.engine.retry-interval-millis:5000}")
    public void retryEngineResults() {
        if (!gateway.isEnabled()) {
            return;
        }
        var retries = properties.endpoints().keySet().stream()
                .filter(gateway::isReady)
                .map(stockId -> CompletableFuture.supplyAsync(() -> drainEngineResults(stockId, false), executor(stockId)))
                .toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(retries).join();
    }

    private boolean drainEngineResults(long stockId, boolean retry) {
        if (isReconciliationRequired(stockId)) {
            return false;
        }
        EngineResult first;
        while ((first = engineResultService.findFirstUnprocessed(stockId).orElse(null)) != null) {
            if (!retry && first.getAttempts() >= MAX_ATTEMPTS) {
                gateway.updateToRecovering(stockId, first.getEngineResultId());
                return false;
            }
            if (!applyEngineResult(stockId, first.getEngineResultId())) {
                return false;
            }
        }
        return true;
    }

    private boolean isReconciliationRequired(long stockId) {
        return orderRepository.findEngineSyncStatusPresent(stockId, EngineSyncStatus.RECONCILE_REQUIRED);
    }

    /** 수신함이 비었고 전송 결과를 모두 아는 종목만 잔량을 재적재한다. */
    @EventListener
    public void recover(EngineConnectedEvent event) {
        long stockId = event.stockId();
        synchronized (dispatchLock(stockId)) {
            recoverStock(event);
        }
    }

    private void recoverStock(EngineConnectedEvent event) {
        long stockId = event.stockId();
        log.info("엔진 복구 시작 stockId={} session={}", stockId, event.engineSessionId());
        // 같은 연결의 선행 주문 응답이 모두 정산 큐에 들어온 뒤 수신함을 비운다.
        Long price = findEnginePrice(stockId);
        boolean drained = await(CompletableFuture.supplyAsync(
                () -> drainEngineResults(stockId, event.retry()), executor(stockId)));
        if (isReconciliationRequired(stockId) || (drained && commandService.updateUnconfirmedOrders(stockId))) {
            throw new EngineRecoveryRequiredException("RECONCILE_REQUIRED 주문의 체결·취소 결과 확인 필요");
        }
        if (!drained) {
            EngineResult first = engineResultService.findFirstUnprocessed(stockId).orElse(null);
            if (first != null && first.getAttempts() >= MAX_ATTEMPTS) {
                throw new EngineRecoveryRequiredException("정산 실패, 30초 후 재시도. engineResultId="
                        + first.getEngineResultId());
            }
            throw new IllegalStateException("미처리 엔진 응답이 남았습니다.");
        }

        List<Order> open = findOpenOrders(stockId, EngineSyncStatus.SYNCED);
        EngineOrderBook book = await(gateway.findOrderBook(stockId));
        boolean emptyEngine = event.initialRecovery() && price == null && book.bids().isEmpty() && book.asks().isEmpty();
        if (emptyEngine) {
            for (Order order : open) {
                await(submitOrder(order.getOrderId(), EngineSyncStatus.SYNCED, true));
            }
        } else {
            verifyEngineState(stockId, price, book, open);
        }
        List<Order> queued = findOpenOrders(stockId, EngineSyncStatus.QUEUED);
        for (Order order : queued) {
            await(submitOrder(order.getOrderId(), EngineSyncStatus.QUEUED, true));
        }
        if ((emptyEngine && !open.isEmpty()) || !queued.isEmpty()) {
            verifyEngineState(stockId, findEnginePrice(stockId), await(gateway.findOrderBook(stockId)),
                    findOpenOrders(stockId, EngineSyncStatus.SYNCED));
        }
        if (engineResultService.findFirstUnprocessed(stockId).isPresent()
                || commandService.updateUnconfirmedOrders(stockId)) {
            throw new EngineRecoveryRequiredException("복구 뒤 미처리 응답 또는 미확정 주문이 남았습니다.");
        }
        log.info("엔진 복구: 미체결 {}건, 전송 대기 {}건 확인 stockId={}", open.size(), queued.size(), stockId);
    }

    private Long findEnginePrice(long stockId) {
        EngineResponse response = await(gateway.sendForRecovery(new EngineCurrentPriceRequest(stockId)));
        if (response.reply() instanceof EngineCurrentPrice price && price.stockId() == stockId) {
            return price.price();
        }
        throw new EngineRecoveryRequiredException("현재가 응답 종목 불일치: " + response.reply());
    }

    private List<Order> findOpenOrders(long stockId, EngineSyncStatus status) {
        return orderRepository.findAllForEngineRecovery(stockId, OrderStatus.PENDING, List.of(status));
    }

    private void verifyEngineState(long stockId, Long price, EngineOrderBook book, List<Order> open) {
        if (price != null) {
            Long lastPrice = engineResultService.findLastTradePrice(stockId);
            if (!price.equals(lastPrice)) {
                throw new EngineRecoveryRequiredException("현재가 불일치 engine=" + price + " db=" + lastPrice);
            }
        }
        EngineOrderBook expected = new EngineOrderBook(levels(open, OrderType.BUY), levels(open, OrderType.SELL));
        if (!book.equals(expected)) {
            throw new EngineRecoveryRequiredException("미체결 잔량 불일치 engine=" + book + " db=" + expected);
        }
    }

    private Map<Long, Long> levels(List<Order> open, OrderType type) {
        TreeMap<Long, Long> levels = new TreeMap<>(type == OrderType.BUY
                ? Comparator.<Long>reverseOrder() : Comparator.naturalOrder());
        for (Order order : open) {
            if (order.getType() == type) {
                levels.merge(order.getPrice(), (long) order.getRemainingQuantity(), Math::addExact);
                if (levels.size() > 5) {
                    levels.pollLastEntry();
                }
            }
        }
        return levels;
    }

    private <T> T await(CompletableFuture<T> future) {
        try {
            return future.get(properties.staleTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("복구 중단", e);
        } catch (ExecutionException | TimeoutException e) {
            if (unwrap(e) instanceof EngineRecoveryRequiredException blocked) {
                throw blocked;
            }
            throw new IllegalStateException("복구 요청 실패: " + unwrap(e).getMessage(), unwrap(e));
        }
    }

    static EngineOrderRequest toOrderRequest(Order order, int quantity) {
        return new EngineOrderRequest(order.getType().name(), order.getStock().getStockId(), order.getOrderId(),
                traderId(order), order.getPrice(), quantity);
    }

    static EngineCancelRequest toCancelRequest(Order order) {
        return new EngineCancelRequest(order.getStock().getStockId(), order.getOrderId(), traderId(order));
    }

    private static long traderId(Order order) {
        return order.isUserOrder()
                ? EngineTraderId.ofUser(order.getUser().getUserId())
                : EngineTraderId.ofBot(order.getBot().getBotId());
    }

    private ExecutorService executor(long stockId) {
        return executors.computeIfAbsent(stockId, id -> Executors.newSingleThreadExecutor(
                Thread.ofPlatform().name("engine-result-" + id).daemon(true).factory()));
    }

    static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void shutdown() {
        executors.values().forEach(ExecutorService::shutdown);
    }
}
