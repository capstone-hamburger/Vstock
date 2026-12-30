package com.example.vstock.domain.bot.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotRepository;
import com.example.vstock.domain.bot.service.BotOrderService;
import com.example.vstock.domain.order.service.UserOrderExpiryService;
import com.example.vstock.domain.bot.service.BotParameterService;
import com.example.vstock.domain.market.repository.MarketHoursSettingRepository;
import com.example.vstock.domain.market.service.MarketHoursService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.repository.StockRepository;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.domain.stock.service.StockMessagePublisher;
import com.example.vstock.global.common.MarketTime;
import com.example.vstock.global.config.BotProperties;
import com.example.vstock.infra.engine.EngineGateway;
import com.example.vstock.infra.marketlog.MarketLogRecorder;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class MarketSessionTest {

    private static final long STOCK_ID = 1L;
    private static final LocalDateTime TODAY_OPEN = LocalDateTime.of(2026, 12, 21, 9, 0);
    private static final LocalDateTime TODAY_CLOSE = LocalDateTime.of(2026, 12, 21, 17, 0);

    private final MutableClock clock = new MutableClock();
    private final BotProperties properties = properties();
    private final StockRepository stockRepository = mock(StockRepository.class);
    private final BotRepository botRepository = mock(BotRepository.class);
    private final BotParameterService botParameterService = mock(BotParameterService.class);
    private final BotOrderService botOrderService = mock(BotOrderService.class);
    private final UserOrderExpiryService userOrderExpiryService = mock(UserOrderExpiryService.class);
    private final BotRunner botRunner = mock(BotRunner.class);
    private final EngineGateway gateway = mock(EngineGateway.class);
    private final LatestPriceStore latestPriceStore = new LatestPriceStore();
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final MarketLogRecorder recorder = mock(MarketLogRecorder.class);
    private final org.springframework.context.ApplicationEventPublisher events =
            mock(org.springframework.context.ApplicationEventPublisher.class);
    private final AtomicBoolean running = new AtomicBoolean();

    private final MarketHoursService marketHoursService = new MarketHoursService(
            mock(MarketHoursSettingRepository.class), properties.market().toRules());

    private final MarketSession session = new MarketSession(clock, properties.market().toRules(), marketHoursService, properties,
            stockRepository, botRepository, botParameterService, botOrderService, userOrderExpiryService, botRunner, gateway,
            latestPriceStore, new MarketPriceRecovery(properties.market().toRules(), latestPriceStore,
                    mock(StockMessagePublisher.class)), recorder, transactionManager, events);

    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L, 10_000L);
    private final Bot buyer = bot(1L, Persona.AGGRESSIVE, BotSide.BUYER);
    private final Bot seller = bot(2L, Persona.CONSERVATIVE, BotSide.SELLER);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(stock, "stockId", STOCK_ID);
        when(stockRepository.findAll()).thenReturn(List.of(stock));
        when(stockRepository.findById(STOCK_ID)).thenReturn(Optional.of(stock));
        when(botParameterService.applyTodayParameters(any(), any(), any())).thenReturn(Map.of(
                1L, new DecisionParameter(10_000, 10, 6), 2L, new DecisionParameter(10_100, 40, 1)));
        when(botRepository.findAllById(any())).thenReturn(List.of(seller, buyer));
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(gateway.isReady(STOCK_ID)).thenReturn(true);
        // 실제 러너처럼 start/stop으로 실행 상태가 바뀐다
        when(botRunner.isRunning()).thenAnswer(invocation -> running.get());
        doAnswer(invocation -> {
            running.set(true);
            return null;
        }).when(botRunner).start(any(), anyList());
        doAnswer(invocation -> {
            running.set(false);
            return null;
        }).when(botRunner).stop();
    }

    @Test
    void 개장_전에는_아무것도_하지_않는다() {
        clock.set(TODAY_OPEN.minusNanos(1));

        session.tick();

        assertThat(session.isOpen()).isFalse();
        verify(botParameterService, never()).applyTodayParameters(any(), any(), any());
        verify(botRunner, never()).start(any(), anyList());
    }

    @Test
    void 개장하면_파라미터를_적용하고_봇_주문을_정리한_뒤_봇을_시작한다() {
        clock.set(TODAY_OPEN);

        session.tick();

        assertThat(session.isOpen()).isTrue();
        InOrder order = inOrder(botParameterService, botOrderService, userOrderExpiryService, botRunner);
        order.verify(botParameterService).prepareTodayParameters(stock);
        order.verify(botParameterService).applyTodayParameters(stock, TODAY_OPEN, TODAY_CLOSE);
        order.verify(botOrderService).cancelAllOrders(STOCK_ID);
        // 폐장 취소를 못 했을 때를 대비해 오늘 가격제한폭 밖의 회원 주문을 봇 시작 전에 정리한다
        order.verify(userOrderExpiryService).cancelOrdersOutsidePriceLimit(STOCK_ID, 10_000L);
        order.verify(botRunner).start(eq(stock), anyList());
    }

    @Test
    void 오늘_파라미터와_페르소나_band로_봇을_만든다() {
        clock.set(TODAY_OPEN);

        session.tick();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RunningBot>> captor = ArgumentCaptor.forClass(List.class);
        verify(botRunner).start(eq(stock), captor.capture());
        assertThat(captor.getValue()).containsExactly(
                new RunningBot(buyer, new DecisionParameter(10_000, 10, 6), 60),
                new RunningBot(seller, new DecisionParameter(10_100, 40, 1), 20));
    }

    @Test
    void 장중에_앱이_켜지면_첫_확인에서_개장한다() {
        clock.set(LocalDateTime.of(2026, 12, 21, 13, 30));

        session.tick();

        assertThat(session.isOpen()).isTrue();
        verify(botRunner).start(eq(stock), anyList());
    }

    @Test
    void 장중에는_다시_개장하지_않는다() {
        clock.set(TODAY_OPEN);
        session.tick();
        clock.set(TODAY_OPEN.plusSeconds(1));
        session.tick();
        clock.set(TODAY_OPEN.plusHours(3));
        session.tick();

        verify(botParameterService, times(1)).applyTodayParameters(any(), any(), any());
        verify(botRunner, times(1)).start(any(), anyList());
    }

    @Test
    void 엔진이_준비되지_않았으면_개장해도_봇을_실행하지_않는다() {
        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        clock.set(TODAY_OPEN);

        session.tick();
        session.tick();

        assertThat(session.isOpen()).isTrue();
        verify(botParameterService).applyTodayParameters(any(), any(), any());
        verify(botOrderService, never()).cancelAllOrders(any());
        verify(botRunner, never()).start(any(), anyList());
    }

    @Test
    void 엔진이_나중에_준비되면_봇_주문을_정리하고_봇을_시작한다() {
        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        clock.set(TODAY_OPEN);
        session.tick();

        when(gateway.isReady(STOCK_ID)).thenReturn(true);
        clock.set(TODAY_OPEN.plusSeconds(1));
        session.tick();

        InOrder order = inOrder(botOrderService, botRunner);
        order.verify(botOrderService).cancelAllOrders(STOCK_ID);
        order.verify(botRunner).start(eq(stock), anyList());
    }

    @Test
    void 장중에_엔진_연결이_끊기면_봇만_중지하고_주문은_취소하지_않는다() {
        clock.set(TODAY_OPEN);
        session.tick();

        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        session.tick();

        verify(botRunner).stop();
        assertThat(running.get()).isFalse();
        // 개장 때 한 번뿐
        verify(botOrderService, times(1)).cancelAllOrders(STOCK_ID);
        assertThat(session.isOpen()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void 장중에_뉴스로_파라미터를_다시_정하면_봇_주문을_정리하고_새_값으로_다시_시작한다() {
        clock.set(TODAY_OPEN);
        session.tick();
        when(botParameterService.applyTodayParameters(any(), any(), any())).thenReturn(Map.of(
                1L, new DecisionParameter(10_300, 10, 6), 2L, new DecisionParameter(10_400, 40, 1)));
        clock.set(TODAY_OPEN.plusHours(1));

        assertThat(session.refreshParameters("뉴스 공개")).isTrue();

        InOrder order = inOrder(botParameterService, botRunner, botOrderService);
        order.verify(botParameterService).prepareTodayParameters(stock);
        order.verify(botParameterService).applyTodayParameters(stock, TODAY_OPEN.plusHours(1), TODAY_CLOSE);
        order.verify(botRunner).stop();
        order.verify(botOrderService).cancelAllOrders(STOCK_ID);
        org.mockito.ArgumentCaptor<List<RunningBot>> bots = org.mockito.ArgumentCaptor.forClass(List.class);
        order.verify(botRunner).start(eq(stock), bots.capture());
        assertThat(bots.getValue()).extracting(bot -> bot.parameter().midPrice()).containsExactly(10_300L, 10_400L);
        assertThat(running.get()).isTrue();
        assertThat(session.isOpen()).isTrue();
        // 폐장 처리(회원 주문 취소·기준가·폐장 이벤트)는 하지 않는다
        verify(userOrderExpiryService, never()).cancelAllOrders(any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void 뉴스가_연달아_공개돼도_한_번만_다시_정한다() throws Exception {
        clock.set(TODAY_OPEN);
        session.tick();

        session.requestParameterRefresh("뉴스 1");
        session.requestParameterRefresh("뉴스 2");
        session.requestParameterRefresh("뉴스 3");
        Thread.sleep(MarketSession.REFRESH_GATHER_MILLIS + 1_500L);

        // 개장 1번 + 재계산 1번
        verify(botParameterService, times(2)).prepareTodayParameters(stock);
    }

    @Test
    void 장이_닫혀_있으면_파라미터를_다시_정하지_않는다() {
        clock.set(TODAY_OPEN.minusMinutes(1));

        assertThat(session.refreshParameters("뉴스 공개")).isFalse();

        verify(botParameterService, never()).prepareTodayParameters(any());
        verify(botRunner, never()).start(any(), anyList());
    }

    @Test
    void 엔진이_준비되지_않았으면_새_값만_정해_두고_준비되면_그_값으로_시작한다() {
        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        clock.set(TODAY_OPEN);
        session.tick();
        when(botParameterService.applyTodayParameters(any(), any(), any())).thenReturn(Map.of(
                1L, new DecisionParameter(10_300, 10, 6), 2L, new DecisionParameter(10_400, 40, 1)));

        session.refreshParameters("뉴스 공개");
        verify(botRunner, never()).start(any(), anyList());

        when(gateway.isReady(STOCK_ID)).thenReturn(true);
        session.tick();
        verify(botRunner).start(eq(stock), org.mockito.ArgumentMatchers.argThat(bots -> bots.get(0).parameter().midPrice() == 10_300));
    }

    @Test
    void 엔진이_다시_연결되면_봇_주문을_엔진을_거쳐_취소하고_재시작한다() {
        clock.set(TODAY_OPEN);
        session.tick();
        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        session.tick();

        when(gateway.isReady(STOCK_ID)).thenReturn(true);
        session.tick();

        verify(botOrderService, times(2)).cancelAllOrders(STOCK_ID);
        verify(botRunner, times(2)).start(eq(stock), anyList());
        assertThat(running.get()).isTrue();
    }

    @Test
    void 폐장하면_봇을_중지하고_봇과_회원의_미체결_주문을_취소한_뒤_종가를_기준가로_저장한다() {
        clock.set(TODAY_OPEN);
        session.tick();
        latestPriceStore.update(STOCK_ID, 9_480, Instant.now());

        clock.set(TODAY_CLOSE);
        session.tick();

        assertThat(session.isOpen()).isFalse();
        InOrder order = inOrder(botRunner, botOrderService, userOrderExpiryService, transactionManager);
        order.verify(botRunner).stop();
        order.verify(botOrderService).cancelAllOrders(STOCK_ID);
        order.verify(userOrderExpiryService).cancelAllOrders(STOCK_ID);
        order.verify(transactionManager).commit(any());
        assertThat(stock.getBasePrice()).isEqualTo(9_480L);
        verify(events).publishEvent(new com.example.vstock.domain.bot.event.MarketClosedEvent(
                TODAY_CLOSE.toLocalDate(), STOCK_ID, 9_480L));
    }

    @Test
    void 체결이_없었으면_DB_현재가를_종가로_쓴다() {
        Stock other = new Stock("테스트종목", Sector.IT, 10_250L, 10_000L);
        ReflectionTestUtils.setField(other, "stockId", STOCK_ID);
        when(stockRepository.findById(STOCK_ID)).thenReturn(Optional.of(other));
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_CLOSE.plusMinutes(5));
        session.tick();

        assertThat(other.getBasePrice()).isEqualTo(10_250L);
    }

    @Test
    void 종가가_가격제한폭_밖이면_다음_날_기준가는_범위_끝으로_맞추고_종가는_그대로_알린다() {
        clock.set(TODAY_OPEN);
        session.tick();
        // 기준가 10,000원의 상한가는 13,000원. 규칙을 벗어난 20,000원 체결이 마지막이었다
        latestPriceStore.update(STOCK_ID, 20_000, Instant.now());

        clock.set(TODAY_CLOSE);
        session.tick();

        assertThat(stock.getBasePrice()).isEqualTo(13_000L);
        verify(events).publishEvent(new com.example.vstock.domain.bot.event.MarketClosedEvent(
                TODAY_CLOSE.toLocalDate(), STOCK_ID, 20_000L));
    }

    @Test
    void 종가가_하한가_밑이면_다음_날_기준가는_하한가다() {
        clock.set(TODAY_OPEN);
        session.tick();
        latestPriceStore.update(STOCK_ID, 3_000, Instant.now());

        clock.set(TODAY_CLOSE);
        session.tick();

        assertThat(stock.getBasePrice()).isEqualTo(7_000L);
    }

    @Test
    void 폐장_때_엔진이_끊겨_있으면_취소는_다음_개장으로_미룬다() {
        clock.set(TODAY_OPEN);
        session.tick();
        when(gateway.isReady(STOCK_ID)).thenReturn(false);

        clock.set(TODAY_CLOSE);
        session.tick();

        assertThat(session.isOpen()).isFalse();
        verify(botOrderService, times(1)).cancelAllOrders(STOCK_ID);
        verify(userOrderExpiryService, never()).cancelAllOrders(any());
        assertThat(stock.getBasePrice()).isEqualTo(10_000L);
    }

    @Test
    void 폐장_뒤에는_다음_날_개장까지_아무것도_하지_않고_다음_날_다시_개장한다() {
        clock.set(TODAY_OPEN);
        session.tick();
        clock.set(TODAY_CLOSE);
        session.tick();
        clock.set(TODAY_CLOSE.plusHours(1));
        session.tick();

        verify(botRunner, times(1)).start(any(), anyList());

        clock.set(TODAY_OPEN.plusDays(1));
        session.tick();

        assertThat(session.isOpen()).isTrue();
        verify(botParameterService).applyTodayParameters(stock, TODAY_OPEN.plusDays(1), TODAY_CLOSE.plusDays(1));
        verify(botRunner, times(2)).start(any(), anyList());
    }

    @Test
    void 개장_장중_폐장에_맞춰_시장_검증_로그를_남긴다() {
        clock.set(TODAY_OPEN);
        session.tick();
        clock.set(TODAY_OPEN.plusMinutes(1));
        session.tick();
        latestPriceStore.update(STOCK_ID, 9_990, Instant.now());
        clock.set(TODAY_CLOSE);
        session.tick();

        InOrder order = inOrder(recorder);
        order.verify(recorder).startDay(TODAY_OPEN, 10_000L, Map.of(
                Persona.AGGRESSIVE, Map.of(BotSide.BUYER, new DecisionParameter(10_000, 10, 6)),
                Persona.CONSERVATIVE, Map.of(BotSide.SELLER, new DecisionParameter(10_100, 40, 1))));
        order.verify(recorder).onTick(TODAY_OPEN.plusMinutes(1));
        order.verify(recorder).endDay(TODAY_CLOSE, 9_990L);
    }

    @Test
    void 정규장이_끝난_뒤_연장을_켜면_바로_다시_개장하고_끄면_폐장한다() {
        clock.set(TODAY_CLOSE.plusHours(3));
        session.tick();
        assertThat(session.isOpen()).isFalse();

        marketHoursService.updateMarketHours(true);
        session.tick();

        assertThat(session.isOpen()).isTrue();
        verify(botParameterService).applyTodayParameters(stock, TODAY_OPEN.withHour(0), TODAY_CLOSE.withHour(23).withMinute(59));
        assertThat(running.get()).isTrue();

        marketHoursService.updateMarketHours(false);
        session.tick();

        assertThat(session.isOpen()).isFalse();
        assertThat(running.get()).isFalse();
    }

    @Test
    void 장중에_연장을_켜고_꺼도_장이_끊기지_않는다() {
        clock.set(TODAY_OPEN);
        session.tick();

        marketHoursService.updateMarketHours(true);
        session.tick();
        marketHoursService.updateMarketHours(false);
        session.tick();

        verify(botRunner, times(1)).start(any(), anyList());
        verify(botRunner, never()).stop();
    }

    @Test
    void 연장_운영은_23시_59분에_폐장하고_자정에_다시_개장한다() {
        marketHoursService.updateMarketHours(true);
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_CLOSE.withHour(23).withMinute(59));
        session.tick();
        assertThat(session.isOpen()).isFalse();
        verify(events).publishEvent(new com.example.vstock.domain.bot.event.MarketClosedEvent(
                TODAY_CLOSE.toLocalDate(), STOCK_ID, 10_000L));

        clock.set(TODAY_CLOSE.withHour(23).withMinute(59).withSecond(59));
        session.tick();
        assertThat(session.isOpen()).isFalse();

        clock.set(TODAY_OPEN.plusDays(1).withHour(0).withMinute(0).withSecond(0));
        session.tick();
        assertThat(session.isOpen()).isTrue();
        verify(botParameterService).applyTodayParameters(stock, TODAY_OPEN.plusDays(1).withHour(0).withMinute(0),
                TODAY_CLOSE.plusDays(1).withHour(23).withMinute(59));
    }

    @Test
    void 봇이_거래할_수_없는_가격에_5분간_묶이면_가격을_되돌리고_봇을_다시_시작한다() {
        stock.updateBasePrice(13_000);
        latestPriceStore.update(STOCK_ID, 20_000, TODAY_OPEN.minusDays(1).atZone(MarketTime.ZONE).toInstant());
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_OPEN.plusMinutes(5).minusSeconds(1));
        session.tick();
        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(20_000L);

        clock.set(TODAY_OPEN.plusMinutes(5));
        session.tick();

        // 두 봇의 P50(10,000원, 10,100원) 평균. 가격제한폭 안이라 기준가는 그대로다
        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_050L);
        assertThat(stock.getBasePrice()).isEqualTo(13_000L);
        InOrder order = inOrder(botRunner, botOrderService);
        order.verify(botRunner).stop();
        order.verify(botOrderService).cancelAllOrders(STOCK_ID);
        order.verify(botRunner).start(eq(stock), anyList());
        assertThat(running.get()).isTrue();

        clock.set(TODAY_OPEN.plusMinutes(20));
        session.tick();
        verify(botRunner, times(1)).stop();
    }

    @Test
    void 되돌릴_가격이_가격제한폭_밖이면_기준가도_함께_바꾼다() {
        stock.updateBasePrice(20_000);
        latestPriceStore.update(STOCK_ID, 20_000, TODAY_OPEN.minusDays(1).atZone(MarketTime.ZONE).toInstant());
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_OPEN.plusMinutes(5));
        session.tick();

        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_050L);
        assertThat(stock.getBasePrice()).isEqualTo(10_050L);
    }

    @Test
    void 거래할_수_있는_가격이면_체결이_뜸해도_되돌리지_않는다() {
        latestPriceStore.update(STOCK_ID, 10_100, TODAY_OPEN.atZone(MarketTime.ZONE).toInstant());
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_OPEN.plusHours(1));
        session.tick();

        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(10_100L);
        verify(botRunner, never()).stop();
    }

    @Test
    void 엔진이_끊겨_있으면_가격을_되돌리지_않는다() {
        latestPriceStore.update(STOCK_ID, 20_000, TODAY_OPEN.minusDays(1).atZone(MarketTime.ZONE).toInstant());
        when(gateway.isReady(STOCK_ID)).thenReturn(false);
        clock.set(TODAY_OPEN);
        session.tick();

        clock.set(TODAY_OPEN.plusHours(1));
        session.tick();

        assertThat(latestPriceStore.findPrice(STOCK_ID)).contains(20_000L);
    }

    @Test
    void 종목이_없으면_개장하지_않는다() {
        when(stockRepository.findAll()).thenReturn(List.of());
        clock.set(TODAY_OPEN);

        session.tick();

        assertThat(session.isOpen()).isFalse();
        verify(botRunner, never()).start(any(), anyList());
    }

    @Test
    void 전용_스레드에서_확인한다() throws InterruptedException {
        clock.set(TODAY_OPEN);

        session.requestTick();

        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!session.isOpen() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(session.isOpen()).isTrue();
        session.shutdown();
    }

    private static Bot bot(Long id, Persona persona, BotSide side) {
        Bot bot = new Bot(persona + "_" + side, persona, side);
        ReflectionTestUtils.setField(bot, "botId", id);
        return bot;
    }

    private static BotProperties properties() {
        Map<Persona, Long> bands = new EnumMap<>(Map.of(
                Persona.AGGRESSIVE, 60L, Persona.CONSERVATIVE, 20L, Persona.MOMENTUM, 40L));
        Map<Persona, Map<BotSide, BotProperties.FixedParameter>> parameters = new EnumMap<>(Persona.class);
        for (Persona persona : Persona.values()) {
            parameters.put(persona, Map.of(
                    BotSide.BUYER, new BotProperties.FixedParameter(10_000, 20, 3),
                    BotSide.SELLER, new BotProperties.FixedParameter(10_000, 20, 3)));
        }
        return new BotProperties(
                new BotProperties.Market(LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30")),
                new BotProperties.Holding(100_000, null), 0.70, 5, bands, parameters,
                new BotProperties.MarketSession(false),
                new BotProperties.MarketLog(false, java.nio.file.Path.of("build/market-log-test")),
                new BotProperties.FairPrice(0.2, 0.05, 0.05));
    }

    /** 테스트에서 시각을 옮길 수 있는 시계 (한국 시간). */
    private static final class MutableClock extends Clock {

        private Instant instant = Instant.EPOCH;

        void set(LocalDateTime time) {
            instant = time.atZone(MarketTime.ZONE).toInstant();
        }

        @Override
        public ZoneId getZone() {
            return MarketTime.ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
