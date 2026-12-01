package com.example.vstock.infra.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.vstock.domain.order.dto.OrderResponse;
import com.example.vstock.domain.order.entity.EngineSyncStatus;
import com.example.vstock.domain.order.entity.Order;
import com.example.vstock.domain.order.entity.OrderStatus;
import com.example.vstock.domain.order.service.OrderEngineService;
import com.example.vstock.domain.order.service.OrderSettlementService;
import com.example.vstock.domain.stock.dto.CandleResponse;
import com.example.vstock.domain.stock.dto.PriceResponse;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.trade.entity.Trade;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.global.config.WebSocketConfig;
import com.example.vstock.global.websocket.WebSocketDestination;
import com.example.vstock.infra.engine.entity.EngineResult;
import com.example.vstock.support.EngineIntegrationSupport;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * 실제 C++ 매칭 엔진(stock-matching-engine)을 띄워 주문 → 엔진 → 정산 → 현재가·봉·STOMP 푸시까지 확인한다.
 * {@code VSTOCK_ENGINE_BINARY}에 {@code matching_engine_server} 경로가 있을 때만 실행한다.
 *
 * <pre>
 * cmake --preset dev &amp;&amp; cmake --build --preset dev
 * VSTOCK_ENGINE_BINARY=$PWD/build/dev/app/matching_engine_server ./gradlew test --tests '*RealEngineIntegrationTest'
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "VSTOCK_ENGINE_BINARY", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "vstock.engine.enabled=true",
        "vstock.engine.request-timeout=5s",
        "vstock.engine.reconnect-interval-millis=200",
        "vstock.websocket.allowed-origins=*"
})
@Import(EngineIntegrationSupport.RecorderConfig.class)
class RealEngineIntegrationTest extends EngineIntegrationSupport {

    private static final long STOCK_ID = 920001L;
    private static final int ENGINE_PORT = freePort();
    private static Process engineProcess;

    @LocalServerPort
    private int port;

    @Autowired
    private LatestPriceStore latestPriceStore;

    @Autowired
    private OrderEngineService engineService;

    @Autowired
    private OrderSettlementService settlementService;

    @Autowired
    private EngineResultService engineResultService;

    @DynamicPropertySource
    static void engineEndpoint(DynamicPropertyRegistry registry) {
        startEngine();
        registry.add("vstock.engine.endpoints." + STOCK_ID, () -> "ws://127.0.0.1:" + ENGINE_PORT + "/");
    }

    @AfterAll
    static void stopEngine() {
        if (engineProcess != null) {
            engineProcess.destroy();
        }
    }

    @Override
    protected long stockId() {
        return STOCK_ID;
    }

    @BeforeEach
    void setUp() {
        createStockIfAbsent();
        awaitReady();
    }

    @Test
    void 실제_엔진으로_주문_체결_정산_시세_푸시_부분체결_취소까지_이어진다() throws Exception {
        StompSession stomp = connectStomp();
        BlockingQueue<PriceResponse> prices = subscribe(stomp, WebSocketDestination.stockPrice(STOCK_ID),
                PriceResponse.class);
        BlockingQueue<CandleResponse> candles = subscribe(stomp, WebSocketDestination.stockCandle(STOCK_ID, "1m"),
                CandleResponse.class);
        Thread.sleep(300); // SUBSCRIBE가 브로커에 반영될 시간

        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(200_000L, 0, 0);
        long buyer2 = createUser(200_000L, 0, 0);

        // 명세 4.1·4.2 예시와 같은 흐름: 10,100 매도 7주 대기 → 10,200 매수 3주는 10,100에 체결
        OrderResponse sell = sell(seller, 7, 10_100L);
        assertThat(sell.getStatus()).isEqualTo(OrderStatus.PENDING);
        OrderResponse buy = buy(buyer, 3, 10_200L);
        assertThat(buy.getStatus()).isEqualTo(OrderStatus.COMPLETE);

        PriceResponse pushed = prices.poll(5, TimeUnit.SECONDS);
        assertThat(pushed).isNotNull();
        assertThat(pushed.price()).isEqualTo(10_100L);
        assertThat(pushed.quantity()).isEqualTo(3L);
        Trade first = trades().getFirst();
        assertThat(first.getExecutedAt()).isEqualTo(LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(pushed.executedAt()), MarketTime.ZONE).truncatedTo(ChronoUnit.MILLIS));
        // 엔진 시각(UTC epoch ms)이 서버 시각과 크게 다르지 않다 = 단위가 밀리초다
        assertThat(Math.abs(pushed.executedAt() - System.currentTimeMillis())).isLessThan(60_000L);
        CandleResponse candle = candles.poll(5, TimeUnit.SECONDS);
        assertThat(candle).isNotNull();
        assertThat(candle.close()).isEqualTo(10_100L);
        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_100L);

        // 남은 4주보다 많은 5주 매수 → 4주 부분체결, 매도 주문은 전량 체결
        OrderResponse partial = buy(buyer2, 5, 10_200L);
        assertThat(partial.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(partial.getFilledQuantity()).isEqualTo(4);
        assertThat(order(sell.getOrderId()).getStatus()).isEqualTo(OrderStatus.COMPLETE);

        // 잔량 1주 취소 → 체결 4주 유지, 남은 예약 해제
        OrderResponse canceled = orderService.deleteOrder(buyer2, partial.getOrderId());
        assertThat(canceled.getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(canceled.getFilledQuantity()).isEqualTo(4);
        assertThat(balance(buyer2)).isEqualTo(200_000L - 40_400L);
        assertThat(balance(buyer)).isEqualTo(200_000L - 30_300L);
        assertThat(balance(seller)).isEqualTo(70_700L);
        assertThat(holdingQuantity(seller)).isEqualTo(3);
        assertThat(holdingQuantity(buyer) + holdingQuantity(buyer2)).isEqualTo(7);

        // 같은 취소를 엔진에 다시 보내면 ALREADY_CANCELED → 상태는 그대로, 중복 해제 없음
        transactions.executeWithoutResult(status -> {
            Order order = em.find(Order.class, partial.getOrderId());
            org.springframework.test.util.ReflectionTestUtils.setField(order, "status", OrderStatus.PENDING);
            order.updateEngineSyncToCanceling();
        });
        engineService.cancelOrder(partial.getOrderId()).get(5, TimeUnit.SECONDS);
        assertThat(order(partial.getOrderId()).getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(balance(buyer2)).isEqualTo(200_000L - 40_400L);

        // 실제 엔진 응답 원문을 다시 처리해도 한 번만 반영된다
        List<EngineResult> rows = transactions.execute(status -> em.createQuery(
                "select r from EngineResult r where r.stockId = :s", EngineResult.class)
                .setParameter("s", STOCK_ID).getResultList());
        for (EngineResult row : rows) {
            settlementService.updateOrdersByEngineResult(row.getEngineResultId());
        }
        assertThat(trades()).hasSize(2);
        assertThat(prices.poll(500, TimeUnit.MILLISECONDS)).isNotNull();   // 두 번째 체결 푸시
        assertThat(prices.poll(500, TimeUnit.MILLISECONDS)).isNull();      // 중복 푸시 없음
        stomp.disconnect();
    }

    @Test
    void 실제_엔진을_재시작하면_대기_주문을_다시_접수하고_새_세션으로_체결한다() throws Exception {
        long seller = createUser(0, 10, 9_000L);
        long buyer = createUser(200_000L, 0, 0);
        long sellId = sell(seller, 10, 10_300L).getOrderId();
        buy(buyer, 4, 10_300L);
        String before = trades().getFirst().getEngineSessionId();

        engineProcess.destroy();
        engineProcess.waitFor(5, TimeUnit.SECONDS);
        await("연결 끊김 감지", () -> !gateway.isReady(STOCK_ID), Duration.ofSeconds(10));
        startEngine();
        awaitReady();

        OrderResponse after = buy(buyer, 6, 10_300L);
        assertThat(after.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        Order sellOrder = order(sellId);
        assertThat(sellOrder.getStatus()).isEqualTo(OrderStatus.COMPLETE);
        assertThat(sellOrder.getEngineSyncStatus()).isEqualTo(EngineSyncStatus.SYNCED);
        List<Trade> trades = trades();
        // 재시작한 엔진은 tradeId를 1부터 다시 쓰지만 새 세션이라 고유 제약에 걸리지 않는다.
        assertThat(trades).hasSize(2);
        assertThat(trades.get(1).getEngineTradeId()).isEqualTo(1L);
        assertThat(trades.get(1).getEngineSessionId()).isNotEqualTo(before);
        assertThat(balance(seller)).isEqualTo(103_000L);
    }

    private static synchronized void startEngine() {
        String binary = System.getenv("VSTOCK_ENGINE_BINARY");
        try {
            engineProcess = new ProcessBuilder(binary, "127.0.0.1", String.valueOf(ENGINE_PORT),
                    String.valueOf(STOCK_ID))
                    .redirectErrorStream(true)
                    .redirectOutput(new File(System.getProperty("java.io.tmpdir"), "vstock-real-engine.log"))
                    .start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                try (Socket ignored = new Socket("127.0.0.1", ENGINE_PORT)) {
                    return;
                } catch (IOException notYet) {
                    Thread.sleep(100);
                }
            }
            throw new IllegalStateException("엔진이 포트를 열지 않았습니다.");
        } catch (IOException e) {
            throw new IllegalStateException("엔진 실행 실패: " + binary, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private StompSession connectStomp() throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new JacksonJsonMessageConverter());
        return client.connectAsync("ws://localhost:" + port + WebSocketConfig.HANDSHAKE_ENDPOINT,
                new StompSessionHandlerAdapter() {
                }).get(5, TimeUnit.SECONDS);
    }

    private <T> BlockingQueue<T> subscribe(StompSession session, String destination, Class<T> type) {
        BlockingQueue<T> messages = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return type;
            }

            @Override
            @SuppressWarnings("unchecked")
            public void handleFrame(StompHeaders headers, Object payload) {
                messages.add((T) payload);
            }
        });
        return messages;
    }
}
