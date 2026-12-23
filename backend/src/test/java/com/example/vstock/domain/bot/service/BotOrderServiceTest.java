package com.example.vstock.domain.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.decision.BotDecision;
import com.example.vstock.domain.bot.decision.SkipReason;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.event.BotOrderCreatedEvent;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.order.repository.OrderRepository;
import com.example.vstock.domain.order.service.OrderEngineService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.engine.EngineProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BotOrderServiceTest {

    private static final long STOCK_ID = 1L;
    private static final long ORDER_ID = 100L;
    private static final Instant NOW = Instant.parse("2026-12-21T01:00:00Z");

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final BotRepository botRepository = mock(BotRepository.class);
    private final StockRepository stockRepository = mock(StockRepository.class);
    private final BotHoldingRepository botHoldingRepository = mock(BotHoldingRepository.class);
    private final OrderEngineService orderEngineService = mock(OrderEngineService.class);
    private final EngineGateway gateway = mock(EngineGateway.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final EngineProperties engineProperties = new EngineProperties(true, Map.of(),
            Duration.ofSeconds(3), Duration.ofSeconds(2), Duration.ofSeconds(1));

    private final BotOrderService service = new BotOrderService(orderRepository, botRepository, stockRepository,
            botHoldingRepository, orderEngineService, gateway, engineProperties, events, transactionManager,
            Clock.fixed(NOW, MarketTime.ZONE));

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L);
    private final Bot buyer = bot(1L, Persona.CONSERVATIVE, BotSide.BUYER);
    private final Bot seller = bot(2L, Persona.MOMENTUM, BotSide.SELLER);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(stock, "stockId", STOCK_ID);
        when(gateway.isReady(STOCK_ID)).thenReturn(true);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(botRepository.getReferenceById(1L)).thenReturn(buyer);
        when(botRepository.getReferenceById(2L)).thenReturn(seller);
        when(stockRepository.getReferenceById(STOCK_ID)).thenReturn(stock);
        when(orderRepository.save(any())).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            ReflectionTestUtils.setField(order, "orderId", ORDER_ID);
            return order;
        });
        when(orderEngineService.submitOrder(ORDER_ID)).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void 매수_주문을_엔진_대기로_저장하고_커밋한_뒤_이벤트와_엔진_제출을_한다() {
        Optional<Long> orderId = service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, true));

        assertThat(orderId).contains(ORDER_ID);
        Order saved = captureSaved();
        assertThat(saved.getType()).isEqualTo(OrderType.BUY);
        assertThat(saved.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(saved.getEngineSyncStatus()).isEqualTo(EngineSyncStatus.QUEUED);
        assertThat(saved.getPrice()).isEqualTo(9_920L);
        assertThat(saved.getQuantity()).isEqualTo(3);
        assertThat(saved.getBot()).isSameAs(buyer);

        InOrder order = inOrder(orderRepository, transactionManager, events, orderEngineService);
        order.verify(orderRepository).save(any());
        order.verify(transactionManager).commit(any());
        order.verify(events).publishEvent(any(BotOrderCreatedEvent.class));
        order.verify(orderEngineService).submitOrder(ORDER_ID);
        verifyNoInteractions(botHoldingRepository);
    }

    @Test
    void 이벤트에_주문과_판단_근거를_담는다() {
        service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, true));

        ArgumentCaptor<BotOrderCreatedEvent> captor = ArgumentCaptor.forClass(BotOrderCreatedEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new BotOrderCreatedEvent(ORDER_ID, 1L, "CONSERVATIVE_BUYER",
                Persona.CONSERVATIVE, BotSide.BUYER, STOCK_ID, 9_920, 3, 11_438.5, 0.6, true, NOW));
    }

    @Test
    void 매도_주문은_보유를_잠그고_다시_확인한_뒤_예약한다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 10);
        when(botHoldingRepository.findForUpdateByPersonaAndStock(Persona.MOMENTUM, stock)).thenReturn(Optional.of(holding));

        assertThat(service.createOrder(seller, stock, order(BotSide.SELLER, 9_860, 4, false))).contains(ORDER_ID);

        assertThat(holding.getReservedQuantity()).isEqualTo(4);
        assertThat(captureSaved().getType()).isEqualTo(OrderType.SELL);
        InOrder order = inOrder(botHoldingRepository, orderRepository, transactionManager, orderEngineService);
        order.verify(botHoldingRepository).findForUpdateByPersonaAndStock(Persona.MOMENTUM, stock);
        order.verify(orderRepository).save(any());
        order.verify(transactionManager).commit(any());
        order.verify(orderEngineService).submitOrder(ORDER_ID);
    }

    @Test
    void 그사이_매도_가능_수량이_줄었으면_주문을_건너뛴다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 10);
        holding.reserve(8);
        when(botHoldingRepository.findForUpdateByPersonaAndStock(Persona.MOMENTUM, stock)).thenReturn(Optional.of(holding));

        assertThat(service.createOrder(seller, stock, order(BotSide.SELLER, 9_860, 3, false))).isEmpty();

        assertThat(holding.getReservedQuantity()).isEqualTo(8);
        verify(orderRepository, never()).save(any());
        verify(orderEngineService, never()).submitOrder(any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void 보유_행이_없으면_매도를_건너뛴다() {
        when(botHoldingRepository.findForUpdateByPersonaAndStock(any(), any())).thenReturn(Optional.empty());

        assertThat(service.createOrder(seller, stock, order(BotSide.SELLER, 9_860, 1, false))).isEmpty();
        verify(orderEngineService, never()).submitOrder(any());
    }

    @Test
    void 엔진이_준비되지_않았으면_아무것도_하지_않는다() {
        when(gateway.isReady(STOCK_ID)).thenReturn(false);

        assertThat(service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, false))).isEmpty();

        verifyNoInteractions(transactionManager, orderRepository, orderEngineService, events);
    }

    @Test
    void 저장이_실패하면_롤백하고_엔진에_제출하지_않는다() {
        doThrow(new IllegalStateException("DB 오류")).when(orderRepository).save(any());

        assertThatThrownBy(() -> service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, false)))
                .isInstanceOf(IllegalStateException.class);

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verify(orderEngineService, never()).submitOrder(any());
    }

    @Test
    void 엔진_반영이_실패해도_예외를_던지지_않는다() {
        when(orderEngineService.submitOrder(ORDER_ID)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("거절")));

        assertThat(service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, false))).contains(ORDER_ID);
    }

    @Test
    void 엔진_제출이_바로_예외를_던져도_주문_ID를_돌려준다() {
        when(orderEngineService.submitOrder(ORDER_ID)).thenThrow(new IllegalStateException("연결 끊김"));

        assertThat(service.createOrder(buyer, stock, order(BotSide.BUYER, 9_920, 3, false))).contains(ORDER_ID);
    }

    @Test
    void 주문하지_않는_결정은_받지_않는다() {
        BotDecision skip = new BotDecision(BotSide.BUYER, 99, 9_000, 0.5, 0.5, null, null, false,
                SkipReason.NOT_TRIGGERED);

        assertThatThrownBy(() -> service.createOrder(buyer, stock, skip)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 봇_미체결_주문을_전부_취소_요청하고_기다린다() {
        when(orderRepository.findCancelableBotOrderIds(STOCK_ID)).thenReturn(List.of(10L, 11L, 12L));
        when(orderEngineService.updateBotOrderCancellation(10L)).thenReturn(CompletableFuture.completedFuture(null));
        when(orderEngineService.updateBotOrderCancellation(11L)).thenThrow(new IllegalStateException("취소 불가"));
        when(orderEngineService.updateBotOrderCancellation(12L))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("엔진 오류")));

        assertThat(service.cancelAllOrders(STOCK_ID)).isEqualTo(2);

        verify(orderEngineService).updateBotOrderCancellation(10L);
        verify(orderEngineService).updateBotOrderCancellation(11L);
        verify(orderEngineService).updateBotOrderCancellation(12L);
    }

    @Test
    void 취소_결과가_늦으면_제한_시간까지만_기다린다() {
        when(orderRepository.findCancelableBotOrderIds(STOCK_ID)).thenReturn(List.of(10L));
        when(orderEngineService.updateBotOrderCancellation(10L)).thenReturn(new CompletableFuture<>());

        long started = System.nanoTime();
        assertThat(service.cancelAllOrders(STOCK_ID)).isEqualTo(1);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
    }

    private Order captureSaved() {
        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(captor.capture());
        return captor.getValue();
    }

    private static BotDecision order(BotSide side, long price, int quantity, boolean adjusted) {
        return new BotDecision(side, 10, 11_438.5, 0.6, 0.6, price, quantity, adjusted, null);
    }

    private static Bot bot(Long id, Persona persona, BotSide side) {
        Bot bot = new Bot(persona + "_" + side, persona, side);
        ReflectionTestUtils.setField(bot, "botId", id);
        return bot;
    }
}
