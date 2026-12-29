package com.example.vstock.domain.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.order.dto.CreateOrderRequest;
import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.entity.OrderType;
import com.example.vstock.domain.stock.dto.CandleResponse;
import com.example.vstock.domain.stock.entity.CandleInterval;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.event.TradeEvent;
import com.example.vstock.domain.stock.service.CandleAggregator;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.infra.engine.EngineResultService;
import com.example.vstock.infra.engine.EngineTransport;
import com.example.vstock.infra.engine.FakeMatchingEngine;
import com.example.vstock.infra.engine.dto.EngineResponse;
import com.example.vstock.infra.engine.entity.EngineRequestType;
import com.example.vstock.infra.engine.entity.EngineResult;
import com.example.vstock.support.EngineIntegrationSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * 테스트용 엔진({@link FakeMatchingEngine})으로 주문 → 엔진 → 정산 → 시세 흐름과 장애 복구를 확인한다.
 * DB는 격리된 MySQL을 쓴다. 실제 엔진으로 같은 흐름을 확인하는 테스트는 {@code RealEngineIntegrationTest}다.
 */
@SpringBootTest(properties = {
        "vstock.engine.enabled=true",
        "vstock.engine.endpoints.910001=ws://fake-engine/",
        "vstock.engine.request-timeout=3s",
        "vstock.engine.stale-timeout=5s",
        "vstock.engine.reconnect-interval-millis=100",
        "vstock.engine.retry-interval-millis=300"
})
@Import({OrderEngineIntegrationTest.FakeEngineConfig.class, EngineIntegrationSupport.RecorderConfig.class})
class OrderEngineIntegrationTest extends EngineIntegrationSupport {

    private static final long STOCK_ID = 910001L;

    @Autowired
    private FakeMatchingEngine engine;

    @MockitoSpyBean
    private Clock clock;

    @MockitoSpyBean
    private OrderCommandService commandService;

    @Autowired
    private OrderEngineService engineService;

    @Autowired
    private UserOrderExpiryService userOrderExpiryService;

    @MockitoSpyBean
    private OrderSettlementService settlementService;

    @Autowired
    private EngineResultService engineResultService;

    @Autowired
    private LatestPriceStore latestPriceStore;

    @Autowired
    private CandleAggregator candleAggregator;

    @Autowired
    private BotRepository botRepository;

    @Override
    protected long stockId() {
        return STOCK_ID;
    }

    @BeforeEach
    void setUp() {
        createStockIfAbsent();
        engine.setAvailable(true);
        engine.loseNextResponses(0);
        engine.dropNextRequests(0);
        engine.internalErrorAfterProcessing(0);
        engine.restart();
        awaitReady();
    }

    @Test
    void 전량체결되면_체결_주문_잔고_보유주식을_함께_정산하고_시세에_반영한다() {
        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(100_000L, 0, 0);

        OrderResponse sell = sell(seller, 5, 10_000L);
        assertThat(sell.getStatus()).isEqualTo(OrderStatus.PENDING);
        OrderResponse buy = buy(buyer, 5, 10_100L);

        // 응답은 정산까지 끝난 상태다.
        assertThat(buy.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(buy.getFilledQuantity()).isEqualTo(5);
        assertThat(order(sell.getOrderId()).getStatus()).isEqualTo(OrderStatus.COMPLETE);

        List<Trade> trades = trades();
        assertThat(trades).hasSize(1);
        Trade trade = trades.getFirst();
        assertThat(trade.getPrice()).isEqualTo(10_000L);            // 대기 주문 가격으로 체결
        assertThat(trade.getQuantity()).isEqualTo(5L);
        assertThat(trade.getBuyOrderId()).isEqualTo(buy.getOrderId());
        assertThat(trade.getSellOrderId()).isEqualTo(sell.getOrderId());
        assertThat(trade.getEngineSessionId()).isNotBlank();
        assertThat(trade.getEngineTradeId()).isEqualTo(1L);

        // 매수자는 체결가로 차감되고 지정가와의 차액은 예약에서 풀린다.
        assertThat(balance(buyer)).isEqualTo(50_000L);
        assertThat(holding(buyer).getQuantity()).isEqualTo(5);
        assertThat(holding(buyer).getPrice()).isEqualTo(10_000L);
        assertThat(balance(seller)).isEqualTo(50_000L);
        assertThat(holding(seller).getQuantity()).isEqualTo(5);
        assertThat(holding(seller).getPrice()).isEqualTo(9_000L);

        // executedAt(UTC epoch ms) → 이벤트 Instant → Trade에는 Asia/Seoul 현지 시각(밀리초)
        List<TradeEvent> events = tradeEvents.forStock(STOCK_ID);
        assertThat(events).hasSize(1);
        assertThat(trade.getExecutedAt()).isEqualTo(
                LocalDateTime.ofInstant(events.getFirst().executedAt(), MarketTime.ZONE).truncatedTo(ChronoUnit.MILLIS));
        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_000L);
        CandleResponse candle = candleAggregator.findCurrentCandle(STOCK_ID, CandleInterval.ONE_MINUTE);
        assertThat(candle.close()).isEqualTo(10_000L);
        assertThat(candle.volume()).isGreaterThanOrEqualTo(5L);
    }

    @Test
    void 여러_번에_걸친_부분체결은_잔량_기준으로_반영되고_전량이_되면_완료된다() {
        long seller = createUser(0, 20, 9_000L);
        long b1 = createUser(100_000L, 0, 0);
        long b2 = createUser(100_000L, 0, 0);
        long b3 = createUser(100_000L, 0, 0);

        long sellId = sell(seller, 10, 10_000L).getOrderId();
        assertThat(buy(b1, 3, 10_000L).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        Order afterFirst = order(sellId);
        assertThat(afterFirst.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(afterFirst.getFilledQuantity()).isEqualTo(3);

        buy(b2, 4, 10_000L);
        assertThat(order(sellId).getFilledQuantity()).isEqualTo(7);

        OrderResponse third = buy(b3, 5, 10_000L);
        assertThat(third.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(third.getFilledQuantity()).isEqualTo(3);
        assertThat(order(sellId).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(order(sellId).getFilledQuantity()).isEqualTo(10);

        assertThat(balance(seller)).isEqualTo(100_000L);
        assertThat(holdingQuantity(seller)).isEqualTo(10);
        // b3: 잔고 70,000 중 남은 2주 × 10,000 = 20,000이 예약돼 50,000까지만 주문할 수 있다.
        assertThat(balance(b3)).isEqualTo(70_000L);
        assertThatThrownBy(() -> buy(b3, 6, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(buy(b3, 5, 9_000L).getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void 한_주문이_여러_대기_주문과_체결되면_trades_순서대로_정산하고_이벤트를_발행한다() {
        long s1 = createUser(0, 5, 9_000L);
        long s2 = createUser(0, 5, 9_000L);
        long buyer = createUser(200_000L, 0, 0);
        sell(s2, 3, 10_050L);
        sell(s1, 3, 10_000L);

        OrderResponse buy = buy(buyer, 6, 10_100L);

        assertThat(buy.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(trades()).extracting(Trade::getPrice).containsExactly(10_000L, 10_050L);
        assertThat(trades()).extracting(Trade::getEngineTradeId).containsExactly(1L, 2L);
        assertThat(tradeEvents.forStock(STOCK_ID)).extracting(TradeEvent::price).containsExactly(10_000L, 10_050L);
        assertThat(balance(buyer)).isEqualTo(200_000L - 30_000L - 30_150L);
        assertThat(holding(buyer).getPrice()).isEqualTo(10_025L);   // (30,000 + 30,150) / 6
        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_050L);
    }

    @Test
    void 부분체결_후_취소하면_체결_수량은_유지하고_남은_예약만_해제한다() {
        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(100_000L, 0, 0);
        long sellId = sell(seller, 10, 10_000L).getOrderId();
        buy(buyer, 4, 10_000L);

        OrderResponse canceled = orderService.deleteOrder(seller, sellId);

        assertThat(canceled.getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(canceled.getFilledQuantity()).isEqualTo(4);
        assertThat(engine.restingQuantity(sellId)).isZero();
        assertThat(holdingQuantity(seller)).isEqualTo(6);
        assertThat(sell(seller, 6, 11_000L).getStatus()).isEqualTo(OrderStatus.PENDING);

        // 매수 쪽: 8주 중 3주 체결 뒤 취소하면 잔고 70,000 전부를 다시 쓸 수 있다.
        long buyer2 = createUser(100_000L, 0, 0);
        long seller2 = createUser(0, 3, 9_000L);
        long buyId = buy(buyer2, 8, 10_500L).getOrderId();
        sell(seller2, 3, 10_500L);
        assertThat(orderService.deleteOrder(buyer2, buyId).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order(buyId).getFilledQuantity()).isEqualTo(3);
        assertThat(balance(buyer2)).isEqualTo(100_000L - 31_500L);
        assertThat(buy(buyer2, 6, 10_900L).getStatus()).isEqualTo(OrderStatus.PENDING);  // 65,400 ≤ 68,500
    }

    @Test
    void 취소와_체결이_동시에_들어와도_체결분만_정산되고_나머지는_취소된다() throws Exception {
        for (int round = 0; round < 10; round++) {
            long seller = createUser(0, 5, 9_000L);
            long buyer = createUser(100_000L, 0, 0);
            long sellId = sell(seller, 5, 10_000L).getOrderId();

            List<Object> results = runTogether(
                    () -> buy(buyer, 3, 10_000L),
                    () -> orderService.deleteOrder(seller, sellId));
            OrderResponse buy = (OrderResponse) results.get(0);

            Order sellOrder = order(sellId);
            assertThat(sellOrder.getStatus()).isEqualTo(OrderStatus.CANCELED);
            assertThat(sellOrder.getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);
            assertThat((long) sellOrder.getFilledQuantity()).isEqualTo(filledBy(sellId)).isIn(0L, 3L);
            assertThat((long) order(buy.getOrderId()).getFilledQuantity()).isEqualTo(filledBy(buy.getOrderId()));
            // 현금·주식 총량은 보존된다.
            assertThat(balance(seller) + balance(buyer)).isEqualTo(100_000L);
            assertThat(holdingQuantity(seller) + holdingQuantity(buyer)).isEqualTo(5);
            if (order(buy.getOrderId()).getStatus() == OrderStatus.PENDING) {
                orderService.deleteOrder(buyer, buy.getOrderId());
            }
        }
    }

    @Test
    void 같은_체결_응답을_다시_받아도_정산과_시세는_한_번만_반영된다() {
        long seller = createUser(0, 5, 9_000L);
        long buyer = createUser(100_000L, 0, 0);
        sell(seller, 5, 10_000L);
        long buyId = buy(buyer, 5, 10_000L).getOrderId();
        EngineResult original = transactions.execute(status -> em.createQuery(
                        "select r from EngineResult r where r.orderId = :o and r.requestType = :t", EngineResult.class)
                .setParameter("o", buyId).setParameter("t", EngineRequestType.ORDER).getSingleResult());
        int eventsBefore = tradeEvents.forStock(STOCK_ID).size();

        // 같은 세션·원문으로 다시 수신한 경우
        Long duplicate = engineResultService.createEngineResult(STOCK_ID, buyId, EngineRequestType.ORDER,
                new EngineResponse(original.getEngineSessionId(), null, original.getPayload()));
        settlementService.updateOrdersByEngineResult(duplicate);
        // 같은 수신함 행을 다시 처리한 경우
        settlementService.updateOrdersByEngineResult(original.getEngineResultId());

        assertThat(trades()).hasSize(1);
        assertThat(order(buyId).getFilledQuantity()).isEqualTo(5);
        assertThat(balance(buyer)).isEqualTo(50_000L);
        assertThat(balance(seller)).isEqualTo(50_000L);
        assertThat(holdingQuantity(buyer)).isEqualTo(5);
        assertThat(tradeEvents.forStock(STOCK_ID)).hasSize(eventsBefore);
        Boolean processed = transactions.execute(status -> em.find(EngineResult.class, duplicate).isProcessed());
        assertThat(processed).isTrue();
    }

    @Test
    void 엔진을_켠_상태에서도_동시_주문은_잔고와_보유_수량을_넘겨_예약하지_않는다() throws Exception {
        long user = createUser(100_000L, 10, 9_000L);
        List<Object> buys = runTogether(() -> buy(user, 7, 10_000L), () -> buy(user, 7, 10_000L));
        assertThat(buys).filteredOn(r -> r instanceof ResponseStatusException e
                && e.getStatusCode() == HttpStatus.CONFLICT).hasSize(1);
        List<Object> sells = runTogether(() -> sell(user, 7, 13_000L), () -> sell(user, 7, 13_000L));
        assertThat(sells).filteredOn(r -> r instanceof ResponseStatusException e
                && e.getStatusCode() == HttpStatus.CONFLICT).hasSize(1);
    }

    @Test
    void 다른_회원의_주문은_엔진_연동_중에도_취소할_수_없다() {
        long owner = createUser(100_000L, 0, 0);
        long other = createUser(100_000L, 0, 0);
        long buyId = buy(owner, 1, 10_000L).getOrderId();
        assertThatThrownBy(() -> orderService.deleteOrder(other, buyId)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(engine.restingQuantity(buyId)).isEqualTo(1);
    }

    @Test
    void 엔진을_켜도_기존_DB_주문은_엔진에_보내지_않고_취소한다() {
        long seller = createUser(0, 5, 9_000L);
        long orderId = commandService.createOrder(seller,
                new CreateOrderRequest(STOCK_ID, OrderType.SELL, 5, 10_000L), false).getOrderId();
        int messages = engine.receivedMessages().size();

        assertThat(orderService.deleteOrder(seller, orderId).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order(orderId).getEngineSyncStatus()).isNull();
        assertThat(engine.receivedMessages()).hasSize(messages);
        assertThat(sell(seller, 5, 10_000L).getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void 엔진에_연결되지_않으면_주문과_취소를_받지_않고_보내지_못한_주문은_예약을_푼다() {
        long user = createUser(100_000L, 0, 0);
        long resting = buy(user, 1, 10_000L).getOrderId();
        engine.setAvailable(false);
        await("연결 끊김", () -> !gateway.isReady(STOCK_ID), Duration.ofSeconds(5));

        assertThatThrownBy(() -> buy(user, 1, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThatThrownBy(() -> orderService.deleteOrder(user, resting)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(order(resting).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);

        // 준비 확인 뒤 전송 직전에 끊긴 경우: 엔진은 받지 않았으므로 거절로 바꿔 예약을 푼다.
        OrderResponse saved = commandService.createOrder(user,
                new CreateOrderRequest(STOCK_ID, OrderType.BUY, 9, 10_000L), true);
        assertThatThrownBy(() -> engineService.submitOrder(saved.getOrderId()).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
        assertThat(order(saved.getOrderId()).getStatus()).isEqualTo(OrderStatus.REJECTED);

        engine.setAvailable(true);
        awaitReady();
        assertThat(buy(user, 9, 10_000L).getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void 전송_뒤_엔진이_받았는지_확인할_수_없으면_재전송하지_않는다() {
        long seller = createUser(0, 5, 9_000L);
        long buyer = createUser(100_000L, 0, 0);
        sell(seller, 5, 10_000L);
        engine.dropNextRequests(1);

        OrderResponse buy = buy(buyer, 5, 10_000L);
        assertThat(buy.getStatus()).isEqualTo(OrderStatus.PENDING);
        await("수동 확인 표시", () -> order(buy.getOrderId()).getEngineSyncStatus()
                == EngineSyncStatus.RECONCILE_REQUIRED, Duration.ofSeconds(10));
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(trades()).isEmpty();
        assertThat(balance(buyer)).isEqualTo(100_000L);
        assertThat(balance(seller)).isZero();
    }

    @Test
    void 체결_응답_유실_뒤_엔진이_재시작해도_상대_주문의_체결분을_재적재하지_않는다() {
        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(100_000L, 0, 0);
        long nextBuyer = createUser(100_000L, 0, 0);
        long sellId = sell(seller, 10, 10_000L).getOrderId();
        engine.loseNextResponses(1);

        long buyId = buy(buyer, 4, 10_000L).getOrderId();
        assertThat(engine.restingQuantity(sellId)).isEqualTo(6);
        int messagesBeforeRestart = engine.receivedMessages().size();
        engine.restart();
        await("엔진 재연결", () -> engine.receivedMessages().stream().skip(messagesBeforeRestart)
                .anyMatch(message -> message.contains("GET_CURRENT_PRICE")), Duration.ofSeconds(5));
        await("수동 확인 표시", () -> order(buyId).getEngineSyncStatus()
                == EngineSyncStatus.RECONCILE_REQUIRED, Duration.ofSeconds(5));

        ReflectionTestUtils.setField(gateway, "recoveryStockId", STOCK_ID);
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(order(buyId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.RECONCILE_REQUIRED);
        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(engine.restingQuantity(sellId)).isZero();
        assertThat(engine.receivedMessages()).filteredOn(message -> message.contains("\"orderId\":" + sellId + ","))
                .hasSize(1);
        assertThat(order(sellId).getFilledQuantity()).isZero();
        assertThat(trades()).isEmpty();
        assertThatThrownBy(() -> buy(nextBuyer, 10, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThatThrownBy(() -> orderService.deleteOrder(buyer, buyId)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void 엔진_내부_오류_응답은_처리_여부를_알_수_없어_재연결_후_다시_맞춘다() {
        long user = createUser(100_000L, 0, 0);
        engine.internalErrorAfterProcessing(1);

        long buyId = buy(user, 1, 10_000L).getOrderId();

        await("재동기화", () -> order(buyId).getEngineSyncStatus() == EngineSyncStatus.RECONCILE_REQUIRED,
                Duration.ofSeconds(10));
        assertThat(engine.restingQuantity(buyId)).isEqualTo(1);
    }

    @Test
    void 취소_응답을_잃으면_잔량을_검증할_수_있을_때까지_예약을_유지한다() {
        long user = createUser(100_000L, 0, 0);
        long buyId = buy(user, 2, 10_000L).getOrderId();
        engine.loseNextResponses(1);

        OrderResponse pending = orderService.deleteOrder(user, buyId);
        assertThat(pending.getStatus()).isEqualTo(OrderStatus.PENDING);

        await("수동 확인 표시", () -> order(buyId).getEngineSyncStatus()
                == EngineSyncStatus.RECONCILE_REQUIRED, Duration.ofSeconds(10));
        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(engine.receivedMessages()).filteredOn(m -> m.contains("CANCEL_ORDER") && m.contains(":" + buyId + ","))
                .hasSize(1);
    }

    @Test
    void 엔진이_재시작되면_남은_주문을_잔량으로_다시_접수해_호가를_복구한다() {
        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(200_000L, 0, 0);
        long sellId = sell(seller, 10, 10_000L).getOrderId();
        buy(buyer, 4, 10_000L);
        String firstSession = trades().getFirst().getEngineSessionId();

        engine.restart();
        awaitReady();

        assertThat(engine.restingQuantity(sellId)).isEqualTo(6);
        OrderResponse afterRestart = buy(buyer, 6, 10_000L);
        assertThat(afterRestart.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(order(sellId).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        // 재시작 후 tradeId는 1부터 다시 시작하지만 세션이 달라 고유 제약에 걸리지 않는다.
        List<Trade> trades = trades();
        assertThat(trades).extracting(Trade::getEngineTradeId).containsExactly(1L, 1L);
        assertThat(trades.get(1).getEngineSessionId()).isNotEqualTo(firstSession);
        assertThat(balance(seller)).isEqualTo(100_000L);
    }

    @Test
    void 백엔드가_취소_확정_전_중단됐으면_엔진이_비어_있어도_예약을_유지한다() {
        long user = createUser(100_000L, 0, 0);
        long buyId = buy(user, 2, 10_000L).getOrderId();
        transactions.executeWithoutResult(status -> em.find(Order.class, buyId).updateEngineSyncToCanceling());
        engine.restart();
        await("수동 확인 표시", () -> order(buyId).getEngineSyncStatus()
                == EngineSyncStatus.RECONCILE_REQUIRED, Duration.ofSeconds(10));

        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(engine.restingQuantity(buyId)).isZero();
    }

    @Test
    void 선행_체결의_정산이_실패하면_취소가_예약을_먼저_풀지_않는다() {
        long buyer = createUser(100_000L, 0, 0);
        long firstSeller = createUser(0, 6, 9_000L);
        long secondSeller = createUser(0, 10, 9_000L);
        long buyId = buy(buyer, 10, 10_000L).getOrderId();
        doAnswer(invocation -> {
            Long resultId = invocation.getArgument(0);
            boolean firstSellerResponse = transactions.execute(status -> {
                EngineResult row = em.find(EngineResult.class, resultId);
                return row.getRequestType() == EngineRequestType.ORDER
                        && em.find(Order.class, row.getOrderId()).getUser().getUserId().equals(firstSeller);
            });
            if (firstSellerResponse) {
                throw new IllegalStateException("선행 체결만 계속 실패");
            }
            return invocation.callRealMethod();
        }).when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());

        sell(firstSeller, 6, 10_000L);
        assertThat(engine.restingQuantity(buyId)).isEqualTo(4);
        OrderResponse pending = orderService.deleteOrder(buyer, buyId);
        assertThat(engine.restingQuantity(buyId)).isZero();
        assertThat(pending.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order(buyId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.CANCELING);
        sell(secondSeller, 10, 10_000L);
        assertThatThrownBy(() -> buy(buyer, 10, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        doCallRealMethod().when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());
        await("선행 정산과 후행 취소 완료", () -> order(buyId).getStatus() == OrderStatus.CANCELED,
                Duration.ofSeconds(5));
        assertThat(order(buyId).getFilledQuantity()).isEqualTo(6);
        assertThat(balance(buyer)).isEqualTo(40_000L);
        assertThat(holdingQuantity(buyer)).isEqualTo(6);
        assertThat(trades()).hasSize(1);
    }

    @Test
    void 취소_성공_수량이_DB_잔량과_다르면_예약을_유지한다() {
        long buyer = createUser(100_000L, 0, 0);
        long buyId = buy(buyer, 10, 10_000L).getOrderId();
        commandService.deleteOrder(buyer, buyId, true);
        String payload = """
                {"event":"CANCEL_RESULT","orderId":%d,"stockId":%d,"success":true,
                 "canceledQuantity":4,"failureReason":"NONE"}
                """.formatted(buyId, STOCK_ID);
        Long resultId = engineResultService.createEngineResult(STOCK_ID, buyId, EngineRequestType.CANCEL,
                new EngineResponse("cancel-count-mismatch", null, payload));

        assertThat(settlementService.updateOrdersByEngineResult(resultId)).isTrue();
        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order(buyId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.RECONCILE_REQUIRED);
        assertThatThrownBy(() -> buy(buyer, 1, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void 재연결이_전송_대기_주문을_가져간_뒤_최초_요청이_실행돼도_한_번만_접수한다() throws Exception {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0, 10, 9_000L);
        long buyId = commandService.createOrder(buyer,
                new CreateOrderRequest(STOCK_ID, OrderType.BUY, 10, 10_000L), true).getOrderId();
        CountDownLatch selected = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch originalReadOrder = new CountDownLatch(1);
        doAnswer(invocation -> {
            selected.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("복구 전송 대기 시간 초과");
            }
            return invocation.callRealMethod();
        }).when(commandService).updateOrderForDispatch(buyId, EngineSyncStatus.QUEUED);
        doAnswer(invocation -> {
            Order order = (Order) invocation.callRealMethod();
            originalReadOrder.countDown();
            return order;
        }).when(commandService).findOrderById(buyId);

        engine.restart();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> original;
            try {
                assertThat(selected.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(gateway.isReady(STOCK_ID)).isFalse();
                original = executor.submit(() -> engineService.submitOrder(buyId).join());
                assertThat(originalReadOrder.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            original.get(5, TimeUnit.SECONDS);
        }
        awaitReady();

        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order(buyId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);
        assertThat(engine.restingQuantity(buyId)).isEqualTo(10);
        assertThat(engine.receivedMessages()).filteredOn(message -> message.contains("\"orderId\":" + buyId + ","))
                .hasSize(1);
        assertThat(sell(seller, 10, 10_000L).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.COMPLETE);
    }

    @Test
    void 같은_회원의_동시_재요청은_엔진에_한_번만_보낸다() throws Exception {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0, 10, 9_000L);
        sell(seller, 10, 10_000L);
        CreateOrderRequest request = new CreateOrderRequest(STOCK_ID, OrderType.BUY, 10, 10_000L);
        Callable<OrderResponse> placeOrder = () -> orderService.createIdempotentOrder(buyer, request, "test-order").response();

        List<Object> responses = runTogether(placeOrder, placeOrder);

        assertThat(responses).hasOnlyElementsOfType(OrderResponse.class);
        List<OrderResponse> orders = responses.stream().map(OrderResponse.class::cast).toList();
        long buyId = orders.getFirst().getOrderId();
        assertThat(orders).allSatisfy(order -> {
            assertThat(order.getOrderId()).isEqualTo(buyId);
            assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETE);
            assertThat(order.getFilledQuantity()).isEqualTo(10);
        });
        assertThat(engine.receivedMessages()).filteredOn(message -> message.contains("\"orderId\":" + buyId + ","))
                .hasSize(1);
        assertThat(trades()).hasSize(1);
        assertThat(balance(buyer)).isZero();
    }

    @Test
    void 선두_정산이_20회_실패하면_접수를_막고_백오프_뒤_자동_복구한다() {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0, 5, 9_000L);
        long sellId = sell(seller, 5, 10_000L).getOrderId();
        long buyId = createBlockedBuy(buyer);
        EngineResult first = engineResultService.findFirstUnprocessed(STOCK_ID).orElseThrow();
        assertThat(first.getAttempts()).isEqualTo(20);
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        int messages = engine.receivedMessages().size();
        assertThatThrownBy(() -> buy(buyer, 1, 10_000L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        CreateOrderRequest request = new CreateOrderRequest(STOCK_ID, OrderType.BUY, 1, 10_000L);
        assertThat(orderService.createIdempotentOrder(buyer, request, "blocked").failureStatus()).isEqualTo(503);
        assertThatThrownBy(() -> orderService.deleteOrder(seller, sellId)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(gateway.send(OrderEngineService.toCancelRequest(order(sellId)), false, new CompletableFuture<>()))
                .isFalse();
        assertThat(engine.receivedMessages()).hasSize(messages);
        assertThat(order(sellId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);

        engineService.retryEngineResults();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(engineResultService.findFirstUnprocessed(STOCK_ID).orElseThrow().getAttempts()).isEqualTo(20);
        assertThat(trades()).isEmpty();

        doReturn(clock.instant().plusSeconds(31)).when(clock).instant();
        awaitReady();
        assertThat(engineResultService.findFirstUnprocessed(STOCK_ID)).isEmpty();
        assertThat(settlementService.updateOrdersByEngineResult(first.getEngineResultId())).isFalse();
        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(engine.restingQuantity(sellId)).isEqualTo(3);
        assertThat(trades()).hasSize(1);
        assertThat(balance(buyer)).isEqualTo(80_000L);
        assertThat(holdingQuantity(seller)).isEqualTo(3);
        assertThat(buy(buyer, 3, 10_000L).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(holdingQuantity(buyer)).isEqualTo(5);
        assertThat(balance(seller)).isEqualTo(50_000L);
        assertThat(trades()).hasSize(2);
    }

    private long createBlockedBuy(long buyer) {
        doThrow(new IllegalStateException("정산 실패"))
                .when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());
        long buyId = buy(buyer, 2, 10_000L).getOrderId();
        for (int i = 1; i < 20; i++) {
            engineService.retryEngineResults();
        }
        doCallRealMethod().when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        return buyId;
    }

    @Test
    void 정산_한도_도달_후_엔진도_재시작하면_시작_옵션으로_정산한_뒤_잔량만_복원한다() {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0, 5, 9_000L);
        long sellId = sell(seller, 5, 10_000L).getOrderId();
        createBlockedBuy(buyer);
        engine.setAvailable(false);
        engine.restart();
        ReflectionTestUtils.setField(gateway, "recoveryStockId", STOCK_ID);
        engine.setAvailable(true);
        awaitReady();
        assertThat(engine.restingQuantity(sellId)).isEqualTo(3);
        assertThat(order(sellId).getFilledQuantity()).isEqualTo(2);
        assertThat(trades()).hasSize(1);
        assertThat(balance(buyer)).isEqualTo(80_000L);
        assertThat(buy(buyer, 3, 10_000L).getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(balance(seller)).isEqualTo(50_000L);
        assertThat(holdingQuantity(buyer)).isEqualTo(5);
    }

    @Test
    void 시작_옵션은_한도에_걸린_정산을_한번만_즉시_재시도하고_현재가가_다르면_열지_않는다() {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0, 5, 9_000L);
        sell(seller, 5, 10_000L);
        createBlockedBuy(buyer);
        engine.disconnectAll();
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(trades()).isEmpty();

        engine.updateLastPrice(10_100L);
        ReflectionTestUtils.setField(gateway, "recoveryStockId", STOCK_ID);
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(trades()).hasSize(1);
        assertThat(balance(buyer)).isEqualTo(80_000L);
        engine.updateLastPrice(10_000L);
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        engine.disconnectAll();
        awaitReady();
        assertThat(trades()).hasSize(1);
        assertThat(balance(seller)).isEqualTo(20_000L);
    }

    @Test
    void 빈_호가창에서_재적재_주문이_중복이면_잔량이_확인될_때까지_차단한다() {
        long buyer = createUser(100_000L, 0, 0);
        long orderId = buy(buyer, 3, 10_000L).getOrderId();
        gateway.sendForRecovery(OrderEngineService.toCancelRequest(order(orderId))).join();
        engine.disconnectAll();
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(order(orderId).getEngineSyncStatus()).isEqualTo(EngineSyncStatus.RECONCILE_REQUIRED);
        assertThat(order(orderId).getRemainingQuantity()).isEqualTo(3);
        assertThat(trades()).isEmpty();
    }

    @Test
    void 엔진의_미체결_잔량이_DB와_다르면_재접수하지_않고_차단한다() {
        long buyer = createUser(100_000L, 0, 0);
        long first = buy(buyer, 3, 10_000L).getOrderId();
        buy(buyer, 2, 10_000L);
        gateway.sendForRecovery(OrderEngineService.toCancelRequest(order(first))).join();
        engine.disconnectAll();
        gateway.connectAll();
        assertThat(gateway.isReady(STOCK_ID)).isFalse();
        assertThat(order(first).getRemainingQuantity()).isEqualTo(3);
        assertThat(engine.restingQuantity(first)).isZero();
        assertThat(trades()).isEmpty();
    }

    @Test
    void 정산_트랜잭션이_실패해도_수신함에서_다시_반영한다() {
        long seller = createUser(0, 5, 9_000L);
        long buyer = createUser(100_000L, 0, 0);
        sell(seller, 5, 10_000L);
        doThrow(new IllegalStateException("DB 커밋 실패 시뮬레이션"))
                .doCallRealMethod()
                .when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());

        long buyId = buy(buyer, 5, 10_000L).getOrderId();

        await("재처리", () -> order(buyId).getStatus() == OrderStatus.COMPLETE, Duration.ofSeconds(10));
        doCallRealMethod().when(settlementService).updateOrdersByEngineResult(org.mockito.ArgumentMatchers.any());
        assertThat(trades()).hasSize(1);
        assertThat(balance(buyer)).isEqualTo(50_000L);
        assertThat(tradeEvents.forStock(STOCK_ID)).hasSize(1);
        EngineResult row = transactions.execute(status -> em.createQuery(
                        "select r from EngineResult r where r.orderId = :o", EngineResult.class)
                .setParameter("o", buyId).getSingleResult());
        assertThat(row.getAttempts()).isGreaterThanOrEqualTo(2);
        assertThat(row.getLastError()).contains("DB 커밋 실패");
    }

    @Test
    void 봇_주문은_체결_수량만_반영하고_회원만_잔고와_보유주식을_정산한다() {
        long buyer = createUser(100_000L, 0, 0);
        Bot bot = botRepository.findAll().stream().findFirst().orElseThrow();
        // 봇 매도는 그 종목의 봇 보유 행에서 수량을 예약하고 낸다(BotRunner와 같은 순서)
        Long botOrderId = transactions.execute(status -> {
            BotHolding holding = new BotHolding(bot.getPersona(), em.getReference(Stock.class, STOCK_ID), 5);
            holding.reserve(5);
            em.persist(holding);
            Order order = Order.ofBot(em.getReference(Bot.class, bot.getBotId()), em.getReference(Stock.class, STOCK_ID),
                    OrderType.SELL, 5, 10_000L);
            order.updateEngineSyncToQueued();
            em.persist(order);
            return order.getOrderId();
        });
        engineService.submitOrder(botOrderId).join();

        OrderResponse buy = buy(buyer, 3, 10_000L);

        assertThat(buy.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(order(botOrderId).getFilledQuantity()).isEqualTo(3);
        assertThat(balance(buyer)).isEqualTo(70_000L);
        assertThat(holdingQuantity(buyer)).isEqualTo(3);
        BotHolding botHolding = transactions.execute(status -> em.createQuery(
                "select h from BotHolding h where h.persona = :persona and h.stock.stockId = :stockId", BotHolding.class)
                .setParameter("persona", bot.getPersona()).setParameter("stockId", STOCK_ID).getSingleResult());
        assertThat(botHolding.getQuantity()).isEqualTo(2);
        assertThat(botHolding.getReservedQuantity()).isEqualTo(2);
        assertThat(engine.receivedMessages()).anyMatch(m -> m.contains("\"orderId\":" + botOrderId)
                && m.contains("\"userId\":" + (1_000_000_000_000_000_000L + bot.getBotId())));
    }

    @Test
    void 폐장_때_회원_미체결_주문을_엔진을_거쳐_취소하고_예약을_돌려준다() {
        long buyer = createUser(100_000L, 0, 0);
        long seller = createUser(0L, 5, 9_000L);
        long buyId = buy(buyer, 10, 10_000L).getOrderId();
        long sellId = sell(seller, 5, 12_000L).getOrderId();
        // 예약금을 모두 묶어 더 살 수 없다
        assertThatThrownBy(() -> buy(buyer, 1, 10_000L)).isInstanceOf(ResponseStatusException.class);

        assertThat(userOrderExpiryService.cancelAllOrders(STOCK_ID)).isEqualTo(2);

        assertThat(order(buyId).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order(sellId).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(engine.receivedMessages()).filteredOn(m -> m.contains("CANCEL_ORDER")
                && (m.contains("\"orderId\":" + buyId + ",") || m.contains("\"orderId\":" + sellId + ","))).hasSize(2);
        // 예약이 풀려 같은 금액·수량으로 다시 주문할 수 있다
        assertThat(buy(buyer, 10, 10_000L).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(sell(seller, 5, 12_000L).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(balance(buyer)).isEqualTo(100_000L);
    }

    @Test
    void 봇_시작_전에는_오늘_가격제한폭_밖의_회원_주문만_취소한다() {
        long buyer = createUser(1_000_000L, 0, 0);
        long inside = buy(buyer, 1, 11_000L).getOrderId();
        long outside = buy(buyer, 1, 13_000L).getOrderId();

        // 전날 종가가 9,000원이라 오늘 범위는 6,300~11,700원. 어제 걸린 13,000원 매수는 범위 밖이다
        assertThat(userOrderExpiryService.cancelOrdersOutsidePriceLimit(STOCK_ID, 9_000L)).isEqualTo(1);

        assertThat(order(outside).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order(inside).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(userOrderExpiryService.cancelOrdersOutsidePriceLimit(STOCK_ID, 9_000L)).isZero();
    }

    @Test
    void 엔진_요청은_명세의_필드만_보낸다() {
        long user = createUser(100_000L, 0, 0);
        long buyId = buy(user, 2, 10_000L).getOrderId();
        orderService.deleteOrder(user, buyId);
        assertThat(engine.receivedMessages()).contains(
                "{\"type\":\"BUY\",\"stockId\":" + STOCK_ID + ",\"orderId\":" + buyId + ",\"userId\":" + user
                        + ",\"status\":\"PENDING\",\"price\":10000,\"quantity\":2}",
                "{\"type\":\"CANCEL_ORDER\",\"stockId\":" + STOCK_ID + ",\"orderId\":" + buyId + ",\"userId\":" + user
                        + "}");
    }

    private List<Object> runTogether(Callable<?> first, Callable<?> second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> task : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        return task.call();
                    } catch (ResponseStatusException e) {
                        return e;
                    }
                }));
            }
            ready.await();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    @TestConfiguration
    static class FakeEngineConfig {

        @Bean
        FakeMatchingEngine fakeMatchingEngine() {
            return new FakeMatchingEngine();
        }

        @Bean
        @Primary
        EngineTransport.Factory fakeTransportFactory(FakeMatchingEngine engine) {
            return engine;
        }
    }
}
