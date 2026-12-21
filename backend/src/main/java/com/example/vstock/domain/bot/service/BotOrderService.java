package com.example.vstock.domain.bot.service;

import com.example.vstock.domain.bot.decision.BotDecision;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.service.OrderEngineService;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineProperties;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 봇 주문의 저장·엔진 제출·취소.
 *
 * <p><b>순서</b>: 주문 저장(매도면 보유 예약 포함) → <b>커밋</b> → {@link BotOrderCreatedEvent} → 엔진 제출.
 * 체결 반영은 별도 스레드·트랜잭션이라 커밋 전에 제출하면 주문을 찾지 못한다. 회원 주문과 같은 규칙이다.
 *
 * <p><b>엔진 미연결</b>: 엔진이 준비되지 않은 종목에는 주문하지 않는다.
 *
 * <p><b>제출 실패</b>: 엔진에 보내지 못한 주문은 {@code OrderCommandService.updateUnsentOrder}가 거절 처리하고
 * 그때 예약도 반환된다. 여기서는 결과를 로그로만 남긴다.
 */
@Slf4j
@Service
public class BotOrderService {

    private final OrderRepository orderRepository;
    private final BotRepository botRepository;
    private final StockRepository stockRepository;
    private final BotHoldingRepository botHoldingRepository;
    private final OrderEngineService orderEngineService;
    private final EngineGateway gateway;
    private final EngineProperties engineProperties;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public BotOrderService(OrderRepository orderRepository, BotRepository botRepository,
                           StockRepository stockRepository, BotHoldingRepository botHoldingRepository,
                           OrderEngineService orderEngineService, EngineGateway gateway,
                           EngineProperties engineProperties, ApplicationEventPublisher events,
                           PlatformTransactionManager transactionManager, Clock clock) {
        this.orderRepository = orderRepository;
        this.botRepository = botRepository;
        this.stockRepository = stockRepository;
        this.botHoldingRepository = botHoldingRepository;
        this.orderEngineService = orderEngineService;
        this.gateway = gateway;
        this.engineProperties = engineProperties;
        this.events = events;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
    }

    /**
     * 의사결정 결과로 주문을 저장하고 엔진에 제출한다.
     *
     * @return 저장한 주문 ID. 엔진 미연결이거나 그사이 매도 가능 수량이 줄어 건너뛰면 empty
     */
    public Optional<Long> createOrder(Bot bot, Stock stock, BotDecision decision) {
        if (!decision.isOrder()) {
            throw new IllegalArgumentException("주문하지 않는 결정입니다. skipReason=" + decision.skipReason());
        }
        if (!gateway.isReady(stock.getStockId())) {
            return Optional.empty();
        }

        Long orderId = transactionTemplate.execute(status -> saveOrder(bot, stock, decision));
        if (orderId == null) {
            return Optional.empty();
        }

        // 커밋된 뒤, 엔진 제출 직전. 거래 로그에서 주문 줄이 그 주문의 체결 줄보다 먼저 나오게 한다.
        events.publishEvent(new BotOrderCreatedEvent(orderId, bot.getBotId(), bot.getName(), bot.getPersona(),
                bot.getSide(), stock.getStockId(), decision.price(), decision.quantity(), decision.intendedPrice(),
                decision.probability(), decision.adjusted(), clock.instant()));
        try {
            orderEngineService.submitOrder(orderId).whenComplete((ignored, error) -> {
                if (error != null) {
                    log.warn("봇 주문 엔진 반영 실패 orderId={} bot={}: {}", orderId, bot.getName(), error.toString());
                }
            });
        } catch (RuntimeException e) {
            // 주문은 QUEUED로 남고 엔진 재연결 복구 때 다시 제출된다
            log.warn("봇 주문 엔진 제출 실패 orderId={} bot={}", orderId, bot.getName(), e);
        }
        return Optional.of(orderId);
    }

    private Long saveOrder(Bot bot, Stock stock, BotDecision decision) {
        int quantity = decision.quantity();
        OrderType type = bot.getSide() == BotSide.BUYER ? OrderType.BUY : OrderType.SELL;
        if (type == OrderType.SELL) {
            // 의사결정 때 읽은 매도 가능 수량이 그사이 다른 주문으로 줄었을 수 있어 잠그고 다시 확인한다
            Optional<BotHolding> holding = botHoldingRepository.findForUpdateByPersonaAndStock(bot.getPersona(), stock);
            if (holding.isEmpty() || holding.get().findAvailableQuantity() < quantity) {
                log.debug("매도 가능 수량 부족으로 봇 주문을 건너뜀 bot={} quantity={} available={}", bot.getName(),
                        quantity, holding.map(BotHolding::findAvailableQuantity).orElse(0));
                return null;
            }
            holding.get().reserve(quantity);
        }
        Order order = Order.ofBot(botRepository.getReferenceById(bot.getBotId()),
                stockRepository.getReferenceById(stock.getStockId()), type, quantity, decision.price());
        order.updateEngineSyncToQueued();
        return orderRepository.save(order).getOrderId();
    }

    /**
     * 종목의 봇 미체결 주문을 전부 취소하고 엔진 결과를 기다린다. 엔진에 접수 중인 주문은 취소할 수 없어 남고,
     * 다음 개장 때 정리된다.
     *
     * @return 취소를 요청한 주문 수
     */
    public int cancelAllOrders(Long stockId) {
        List<Long> orderIds = orderRepository.findCancelableBotOrderIds(stockId);
        List<CompletableFuture<Void>> cancellations = new ArrayList<>();
        for (Long orderId : orderIds) {
            try {
                cancellations.add(orderEngineService.updateBotOrderCancellation(orderId));
            } catch (RuntimeException e) {
                log.warn("봇 주문 취소 요청 실패 orderId={}: {}", orderId, e.getMessage());
            }
        }
        await(CompletableFuture.allOf(cancellations.toArray(CompletableFuture[]::new)), stockId);
        log.info("봇 미체결 주문 취소 stockId={} 요청 {}건 / 대상 {}건", stockId, cancellations.size(), orderIds.size());
        return cancellations.size();
    }

    private void await(CompletableFuture<Void> all, Long stockId) {
        try {
            all.get(engineProperties.staleTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            log.warn("봇 주문 취소 결과를 모두 확인하지 못했습니다. stockId={}: {}", stockId, e.toString());
        }
    }
}
