package com.example.vstock.domain.order.service;

import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.infra.engine.EngineConnectedEvent;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineProperties;
import com.example.vstock.infra.engine.EngineResultService;
import com.example.vstock.infra.engine.EngineTraderId;
import com.example.vstock.infra.engine.EngineUnavailableException;
import com.example.vstock.infra.engine.dto.EngineCancelRequest;
import com.example.vstock.infra.engine.dto.EngineCurrentPrice;
import com.example.vstock.infra.engine.dto.EngineCurrentPriceRequest;
import com.example.vstock.infra.engine.dto.EngineOrderRequest;
import com.example.vstock.infra.engine.dto.EngineRequest;
import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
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
 *   <li>보낸 뒤 응답 유실(연결 끊김·지연): DB는 SUBMITTING/CANCELING 그대로 두고 재연결 복구에서 맞춘다.</li>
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
        Order order = commandService.findOrderById(orderId);
        return dispatch(toOrderRequest(order, order.getQuantity()), orderId, EngineRequestType.ORDER, false);
    }

    /** CANCELING으로 바꾼 주문의 취소를 엔진에 보낸다. */
    public CompletableFuture<Void> cancelOrder(Long orderId) {
        Order order = commandService.findOrderById(orderId);
        return dispatch(toCancelRequest(order), orderId, EngineRequestType.CANCEL, false);
    }

    private CompletableFuture<Void> dispatch(EngineRequest request, long orderId, EngineRequestType type,
                                             boolean recovery) {
        long stockId = request.stockId();
        CompletableFuture<EngineResponse> sent = recovery ? gateway.sendForRecovery(request) : gateway.send(request);
        return sent.handleAsync((response, error) -> {
            if (error != null) {
                Throwable cause = unwrap(error);
                if (!recovery && cause instanceof EngineUnavailableException) {
                    compensateNotSent(orderId, type);
                }
                throw new CompletionException(cause);
            }
            handleResponse(stockId, orderId, type, response);
            return null;
        }, executor(stockId));
    }

    // 엔진이 받지 않은 요청이므로 DB만 되돌린다.
    private void compensateNotSent(long orderId, EngineRequestType type) {
        if (type == EngineRequestType.ORDER) {
            commandService.updateOrderToRejected(orderId);
        } else {
            commandService.updateOrderToCancelNotSent(orderId);
        }
    }

    private void handleResponse(long stockId, long orderId, EngineRequestType type, EngineResponse response) {
        Long engineResultId = createEngineResultWithRetry(stockId, orderId, type, response);
        if (engineResultId == null) {
            // 원문조차 저장하지 못했다. 연결을 끊어 재연결 복구로 넘긴다.
            gateway.requestResync(stockId, "엔진 응답 저장 실패");
            return;
        }
        applyEngineResult(stockId, engineResultId);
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

    private void applyEngineResult(long stockId, Long engineResultId) {
        try {
            if (settlementService.updateOrdersByEngineResult(engineResultId)) {
                gateway.requestResync(stockId, "엔진 처리 결과를 알 수 없음");
            }
        } catch (RuntimeException e) {
            log.error("엔진 응답 반영 실패, 다시 시도한다. engineResultId={}", engineResultId, e);
            try {
                engineResultService.updateEngineResultFailure(engineResultId, e);
            } catch (RuntimeException recordError) {
                log.error("실패 기록도 저장하지 못했다. engineResultId={}", engineResultId, recordError);
            }
        }
    }

    /** 반영에 실패한 응답을 다시 반영한다. 같은 응답을 여러 번 반영해도 결과는 한 번이다. */
    @Scheduled(fixedDelayString = "${vstock.engine.retry-interval-millis:5000}")
    public void retryEngineResults() {
        if (!gateway.isEnabled()) {
            return;
        }
        retryEngineResults(null);
    }

    private void retryEngineResults(Long stockId) {
        for (Long id : engineResultService.findUnprocessedIds(stockId, MAX_ATTEMPTS)) {
            applyEngineResult(stockId == null ? 0 : stockId, id);
        }
    }

    /**
     * 엔진에 (재)연결되면 DB와 엔진 상태를 맞춘다. 끝나기 전에는 일반 주문을 받지 않는다.
     *
     * <ol>
     *   <li>엔진이 이 종목을 맡는지 현재가 조회로 확인한다.</li>
     *   <li>미처리 수신함을 반영한다.</li>
     *   <li>CANCELING 주문의 취소를 다시 보낸다. 엔진이 재시작돼 주문이 없으면 취소로 확정한다.</li>
     *   <li>남은 PENDING 주문(SUBMITTING·SYNCED)을 잔량으로 접수 순서대로 다시 보낸다. 엔진이 이미 갖고 있으면
     *       {@code DUPLICATE_ORDER_ID}로 거절돼 아무것도 바뀌지 않고, 재시작된 엔진이면 호가창이 다시 쌓인다.
     *       SUBMITTING인데 DUPLICATE면 첫 응답을 잃은 것이므로 RECONCILE_REQUIRED로 남긴다.</li>
     * </ol>
     */
    @EventListener
    public void recover(EngineConnectedEvent event) {
        long stockId = event.stockId();
        log.info("엔진 복구 시작 stockId={} session={}", stockId, event.engineSessionId());
        EngineResponse priceResponse = await(gateway.sendForRecovery(new EngineCurrentPriceRequest(stockId)));
        if (!(priceResponse.reply() instanceof EngineCurrentPrice)) {
            throw new IllegalStateException("엔진이 이 종목을 맡지 않습니다. stockId=" + stockId
                    + ", reply=" + priceResponse.reply());
        }

        retryEngineResults(stockId);

        List<Order> canceling = orderRepository.findAllForEngineRecovery(stockId, OrderStatus.PENDING,
                List.of(EngineSyncStatus.CANCELING));
        for (Order order : canceling) {
            await(dispatch(toCancelRequest(order), order.getOrderId(), EngineRequestType.CANCEL, true));
        }

        List<Order> open = orderRepository.findAllForEngineRecovery(stockId, OrderStatus.PENDING,
                List.of(EngineSyncStatus.SUBMITTING, EngineSyncStatus.SYNCED));
        for (Order order : open) {
            await(dispatch(toOrderRequest(order, order.getRemainingQuantity()), order.getOrderId(),
                    EngineRequestType.ORDER, true));
        }
        log.info("엔진 복구: 취소 {}건, 주문 {}건 확인 stockId={}", canceling.size(), open.size(), stockId);
    }

    private <T> T await(CompletableFuture<T> future) {
        try {
            return future.get(properties.staleTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("복구 중단", e);
        } catch (ExecutionException | TimeoutException e) {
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
