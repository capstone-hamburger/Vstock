package com.example.vstock.domain.bot.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;

import com.example.vstock.domain.bot.decision.BotDecision;
import com.example.vstock.domain.bot.decision.BotDecisionMaker;
import com.example.vstock.domain.bot.decision.DecisionParameter;
import com.example.vstock.domain.bot.entity.Bot;
import com.example.vstock.domain.bot.entity.BotHolding;
import com.example.vstock.domain.bot.entity.BotSide;
import com.example.vstock.domain.bot.entity.Persona;
import com.example.vstock.domain.bot.repository.BotHoldingRepository;
import com.example.vstock.domain.bot.service.BotOrderService;
import com.example.vstock.domain.stock.entity.Sector;
import com.example.vstock.domain.stock.entity.Stock;
import com.example.vstock.domain.stock.service.LatestPriceStore;
import com.example.vstock.global.common.MarketRules;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

class BotRunnerTest {

    private static final long STOCK_ID = 1L;
    private static final long BAND = 40;
    private static final MarketRules RULES = new MarketRules(
            LocalTime.of(9, 0), LocalTime.of(17, 0), 10, new BigDecimal("0.30"));
    // P50 20,000 / step 10: 현재가 1만 원대에서 매수 확률 100%, 매도 확률 0%
    private static final DecisionParameter ALWAYS_BUY = new DecisionParameter(20_000, 10, 6_000);
    // P50 1,000: 매도 확률 100%
    private static final DecisionParameter ALWAYS_SELL = new DecisionParameter(1_000, 10, 6_000);

    private final LatestPriceStore latestPriceStore = new LatestPriceStore();
    private final BotHoldingRepository botHoldingRepository = mock(BotHoldingRepository.class);
    private final BotOrderService botOrderService = mock(BotOrderService.class);
    private final List<BotDecision> orders = new CopyOnWriteArrayList<>();
    private final AtomicInteger failuresLeft = new AtomicInteger();
    private final Stock stock = new Stock("테스트종목", Sector.IT, 10_000L, 10_000L);
    private BotRunner runner;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(stock, "stockId", STOCK_ID);
        Mockito.when(botOrderService.createOrder(any(), eq(stock), any())).thenAnswer(invocation -> {
            orders.add(invocation.getArgument(2));
            if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("주문 저장 실패");
            }
            return Optional.of(1L);
        });
        runner = runner(new OrderRateLimiter(1_000, System::nanoTime));
    }

    @AfterEach
    void tearDown() {
        runner.stop();
    }

    @Test
    void 봇이_반복해서_깨어나_주문한다() {
        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        await(() -> orders.size() >= 10);
        assertThat(runner.isRunning()).isTrue();
    }

    @Test
    void 현재가는_메모리_저장소에서_읽는다() {
        latestPriceStore.update(STOCK_ID, 11_000, Instant.now());

        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        await(() -> !orders.isEmpty());
        // 의향가가 훨씬 높으므로 주문 가격은 현재가 + band
        assertThat(orders.getFirst().price()).isEqualTo(11_000 + BAND);
    }

    @Test
    void 메모리에_현재가가_없으면_DB_현재가를_쓴다() {
        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        await(() -> !orders.isEmpty());
        assertThat(orders.getFirst().price()).isEqualTo(10_000 + BAND);
    }

    @Test
    void 호출이_실패해도_다음_호출을_계속_예약한다() {
        failuresLeft.set(3);

        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        await(() -> orders.size() >= 6);
    }

    @Test
    void 매도_봇은_매도_가능_수량을_읽어_판단한다() {
        BotHolding holding = new BotHolding(Persona.MOMENTUM, stock, 2);
        Mockito.when(botHoldingRepository.findByPersonaAndStock(Persona.MOMENTUM, stock)).thenReturn(Optional.of(holding));

        runner.start(stock, List.of(seller(ALWAYS_SELL)));

        await(() -> orders.size() >= 5);
        assertThat(orders).allSatisfy(decision -> {
            assertThat(decision.side()).isEqualTo(BotSide.SELLER);
            assertThat(decision.quantity()).isBetween(1, 2);
        });
    }

    @Test
    void 매도_가능_수량이_없으면_주문하지_않는다() throws InterruptedException {
        Mockito.when(botHoldingRepository.findByPersonaAndStock(any(), any())).thenReturn(Optional.empty());

        runner.start(stock, List.of(seller(ALWAYS_SELL)));

        Thread.sleep(300);
        assertThat(orders).isEmpty();
        Mockito.verify(botHoldingRepository, Mockito.atLeast(3)).findByPersonaAndStock(Persona.MOMENTUM, stock);
    }

    @Test
    void 속도_제한에_걸린_주문은_건너뛴다() throws InterruptedException {
        // 시간이 흐르지 않는 가짜 시계: 처음 3건만 통과
        runner = runner(new OrderRateLimiter(3, () -> 0L));

        runner.start(stock, List.of(buyer(ALWAYS_BUY), buyer(ALWAYS_BUY)));

        Thread.sleep(300);
        assertThat(orders).hasSize(3);
    }

    @Test
    void 중지하면_더_이상_호출하지_않는다() throws InterruptedException {
        runner.start(stock, List.of(buyer(ALWAYS_BUY)));
        await(() -> orders.size() >= 3);

        runner.stop();
        int stopped = orders.size();
        Thread.sleep(200);

        assertThat(runner.isRunning()).isFalse();
        assertThat(orders).hasSize(stopped);
    }

    @Test
    void 중지한_뒤_다시_시작할_수_있다() {
        runner.start(stock, List.of(buyer(ALWAYS_BUY)));
        runner.stop();
        orders.clear();

        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        await(() -> !orders.isEmpty());
    }

    @Test
    void 실행_중에_다시_시작할_수_없다() {
        runner.start(stock, List.of(buyer(ALWAYS_BUY)));

        assertThatThrownBy(() -> runner.start(stock, List.of())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 실행_중이_아닐_때_중지해도_된다() {
        runner.stop();

        assertThat(runner.isRunning()).isFalse();
    }

    private BotRunner runner(OrderRateLimiter limiter) {
        SplittableRandom random = new SplittableRandom(1);
        return new BotRunner(latestPriceStore, botHoldingRepository, new BotDecisionMaker(RULES, 0.70, random),
                botOrderService, limiter, random);
    }

    private static RunningBot buyer(DecisionParameter parameter) {
        return new RunningBot(new Bot("AGGRESSIVE_BUYER", Persona.AGGRESSIVE, BotSide.BUYER), parameter, BAND);
    }

    private static RunningBot seller(DecisionParameter parameter) {
        return new RunningBot(new Bot("MOMENTUM_SELLER", Persona.MOMENTUM, BotSide.SELLER), parameter, BAND);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("5초 안에 조건을 만족하지 않았습니다.");
            }
            Thread.onSpinWait();
        }
    }
}
